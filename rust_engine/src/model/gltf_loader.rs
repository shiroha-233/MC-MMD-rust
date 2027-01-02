//! 原生 glTF / GLB 标准 Rig 角色与场景加载器

use std::collections::{HashMap, HashSet};
use std::path::Path;
use std::time::SystemTime;

use glam::{Mat3, Mat4, Vec2, Vec3};

use super::rig_mapping::{self, RigAdapterConfig};
use super::vrm_skeleton::{self, VIRTUAL_BONE_COUNT};
use super::{vrm_loader, vrm_material, MmdModel, RuntimeVertex, SubMesh, VertexWeight};
use crate::morph::{Morph, MorphManager, MorphType, VertexMorphOffset};
use crate::skeleton::{BoneFlags, BoneLink, BoneSet};
use crate::{MmdError, Result};

const NEAR_ZERO_EPSILON: f32 = 1e-6;

#[derive(Clone, Debug)]
struct MorphTargetEntry {
    name: String,
    offsets: Vec<Vec3>,
}

struct MergedGltfMesh {
    vertices: Vec<RuntimeVertex>,
    indices: Vec<u32>,
    weights: Vec<VertexWeight>,
    submeshes: Vec<SubMesh>,
    morph_targets: Vec<MorphTargetEntry>,
}

/// 从 `.glb` 或 `.gltf` 文件加载标准 Rig 角色或静态场景，转换为 `MmdModel`
pub fn load_gltf<P: AsRef<Path>>(path: P) -> Result<MmdModel> {
    let path = path.as_ref();
    let model_dir = path.parent().unwrap_or_else(|| Path::new("."));

    let (document, buffers, images) =
        gltf::import(path).map_err(|e| MmdError::GltfParse(format!("glTF 加载失败: {}", e)))?;

    // 若携带 VRM 扩展，自动委托给 VRM 管线保留完整 VRM 运行时特性
    if is_vrm_document(&document) {
        log::info!("检测到 VRM 扩展，委托 VRM 加载器: {}", path.display());
        return vrm_loader::load_vrm(path);
    }

    let config = RigAdapterConfig::load(&document, model_dir);
    let scale = config.effective_scale();
    let yaw_rad = config.effective_facing_yaw_deg().to_radians();
    let world_to_pmx = Mat4::from_scale(Vec3::splat(scale)) * Mat4::from_rotation_y(yaw_rad);

    let (parent_map, node_world_transforms, scene_nodes) = build_scene_graph(&document);
    let (ordered_joint_nodes, node_to_joint) = collect_ordered_joints(&document, &parent_map);

    let merged = merge_gltf_meshes(
        &document,
        &buffers,
        &scene_nodes,
        &parent_map,
        &node_world_transforms,
        &node_to_joint,
        world_to_pmx,
    );

    let bone_manager = build_gltf_skeleton(
        &document,
        &ordered_joint_nodes,
        &node_to_joint,
        &parent_map,
        &node_world_transforms,
        world_to_pmx,
        &config,
    );

    let materials = vrm_material::convert_gltf_materials(&document, None);
    let texture_paths = extract_gltf_textures(path, model_dir, &images);
    let morph_manager = build_morph_manager(
        &merged.morph_targets,
        merged.vertices.len(),
        materials.len(),
    );

    let name = path
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("gltf_model")
        .to_string();

    let update_positions: Vec<Vec3> = merged.vertices.iter().map(|v| v.position).collect();
    let update_normals: Vec<Vec3> = merged.vertices.iter().map(|v| v.normal).collect();
    let update_uvs: Vec<Vec2> = merged.vertices.iter().map(|v| v.uv).collect();
    let edge_scales: Vec<f32> = merged.vertices.iter().map(|v| v.edge_scale).collect();

    let mut model = MmdModel::new();
    model.name = name;
    model.set_vrm(false);
    model.vertices = merged.vertices;
    model.indices = merged.indices;
    model.weights = merged.weights;
    model.materials = materials;
    model.submeshes = merged.submeshes;
    model.texture_paths = texture_paths;
    model.rigid_bodies = Vec::new();
    model.joints = Vec::new();
    model.update_positions = update_positions;
    model.update_normals = update_normals;
    model.update_uvs = update_uvs;
    model.edge_scales = edge_scales;
    model.bone_manager = bone_manager;
    model.morph_manager = morph_manager;

    model
        .morph_manager
        .set_material_count(model.materials.len());
    model.morph_manager.set_vertex_count(model.vertices.len());
    model.init_material_visibility();
    model.build_lod_meshes();
    model.initialize_animation();
    model.tick_animation(0.0);
    model.update();

    log::info!(
        "glTF 加载完成: {} (顶点:{}, 面:{}, 材质:{}, 骨骼:{}, Morph:{}, 纹理:{})",
        model.name,
        model.vertex_count(),
        model.index_count() / 3,
        model.material_count(),
        model.bone_manager.bone_count(),
        model.morph_manager.morph_count(),
        model.texture_paths.len(),
    );

    Ok(model)
}

fn is_vrm_document(document: &gltf::Document) -> bool {
    document
        .as_json()
        .extensions
        .as_ref()
        .is_some_and(|ext| ext.others.contains_key("VRMC_vrm") || ext.others.contains_key("VRM"))
}

fn build_scene_graph(
    document: &gltf::Document,
) -> (HashMap<usize, usize>, HashMap<usize, Mat4>, Vec<usize>) {
    let mut parent_map = HashMap::new();
    let nodes: Vec<_> = document.nodes().collect();
    for node in &nodes {
        for child in node.children() {
            parent_map.insert(child.index(), node.index());
        }
    }

    let mut world_transforms = HashMap::with_capacity(nodes.len());
    for node in &nodes {
        compute_world_transform_recursive(
            node.index(),
            &nodes,
            &parent_map,
            &mut world_transforms,
        );
    }

    let mut scene_nodes = Vec::new();
    let mut visited = HashSet::new();
    if let Some(scene) = document.default_scene().or_else(|| document.scenes().next()) {
        for root in scene.nodes() {
            collect_scene_nodes_dfs(&root, &mut visited, &mut scene_nodes);
        }
    } else {
        for node in &nodes {
            if !parent_map.contains_key(&node.index()) {
                collect_scene_nodes_dfs(node, &mut visited, &mut scene_nodes);
            }
        }
    }

    (parent_map, world_transforms, scene_nodes)
}

fn collect_scene_nodes_dfs(
    node: &gltf::Node,
    visited: &mut HashSet<usize>,
    out: &mut Vec<usize>,
) {
    if !visited.insert(node.index()) {
        return;
    }
    out.push(node.index());
    for child in node.children() {
        collect_scene_nodes_dfs(&child, visited, out);
    }
}

fn compute_world_transform_recursive(
    node_idx: usize,
    nodes: &[gltf::Node],
    parent_map: &HashMap<usize, usize>,
    cache: &mut HashMap<usize, Mat4>,
) -> Mat4 {
    if let Some(&cached) = cache.get(&node_idx) {
        return cached;
    }
    let local = Mat4::from_cols_array_2d(&nodes[node_idx].transform().matrix());
    let world = match parent_map.get(&node_idx) {
        Some(&parent_idx) => {
            let parent_world =
                compute_world_transform_recursive(parent_idx, nodes, parent_map, cache);
            parent_world * local
        }
        None => local,
    };
    cache.insert(node_idx, world);
    world
}

/// 收集文档中所有 skin 的唯一骨骼节点，并按父先于子的拓扑顺序排列
fn collect_ordered_joints(
    document: &gltf::Document,
    parent_map: &HashMap<usize, usize>,
) -> (Vec<usize>, HashMap<usize, usize>) {
    let mut raw_joints = Vec::new();
    let mut joint_set = HashSet::new();
    for skin in document.skins() {
        for joint in skin.joints() {
            if joint_set.insert(joint.index()) {
                raw_joints.push(joint.index());
            }
        }
    }

    // 计算节点在节点树中的深度，保证父骨骼始终排在子骨骼前面
    let mut depth_cache: HashMap<usize, usize> = HashMap::new();
    fn node_depth(
        idx: usize,
        parent_map: &HashMap<usize, usize>,
        cache: &mut HashMap<usize, usize>,
    ) -> usize {
        if let Some(&d) = cache.get(&idx) {
            return d;
        }
        let d = match parent_map.get(&idx) {
            Some(&p) => node_depth(p, parent_map, cache) + 1,
            None => 0,
        };
        cache.insert(idx, d);
        d
    }

    let mut keyed: Vec<(usize, usize, usize)> = raw_joints
        .iter()
        .enumerate()
        .map(|(orig_pos, &node_idx)| {
            (
                node_depth(node_idx, parent_map, &mut depth_cache),
                orig_pos,
                node_idx,
            )
        })
        .collect();
    keyed.sort_by_key(|&(depth, orig_pos, _)| (depth, orig_pos));

    let ordered: Vec<usize> = keyed.into_iter().map(|(_, _, node_idx)| node_idx).collect();
    let node_to_joint: HashMap<usize, usize> = ordered
        .iter()
        .enumerate()
        .map(|(joint_idx, &node_idx)| (node_idx, joint_idx))
        .collect();

    (ordered, node_to_joint)
}

fn find_nearest_joint_ancestor(
    node_idx: usize,
    parent_map: &HashMap<usize, usize>,
    node_to_joint: &HashMap<usize, usize>,
) -> Option<usize> {
    let mut cur = parent_map.get(&node_idx).copied();
    let mut steps = 0usize;
    while let Some(p) = cur {
        if let Some(&joint_idx) = node_to_joint.get(&p) {
            return Some(joint_idx);
        }
        steps += 1;
        if steps > 1024 {
            break;
        }
        cur = parent_map.get(&p).copied();
    }
    None
}

fn merge_gltf_meshes(
    document: &gltf::Document,
    buffers: &[gltf::buffer::Data],
    scene_nodes: &[usize],
    parent_map: &HashMap<usize, usize>,
    node_world_transforms: &HashMap<usize, Mat4>,
    node_to_joint: &HashMap<usize, usize>,
    world_to_pmx: Mat4,
) -> MergedGltfMesh {
    let nodes: Vec<_> = document.nodes().collect();
    let mut vertices = Vec::new();
    let mut indices = Vec::new();
    let mut weights = Vec::new();
    let mut submeshes = Vec::new();
    let mut morph_accum: Vec<(String, Vec<(usize, Vec<Vec3>)>)> = Vec::new();
    let mut morph_name_to_slot: HashMap<String, usize> = HashMap::new();

    let mut mesh_node_indices: Vec<usize> = scene_nodes
        .iter()
        .copied()
        .filter(|&idx| nodes[idx].mesh().is_some())
        .collect();

    let fallback_orphan_meshes = mesh_node_indices.is_empty();
    if fallback_orphan_meshes {
        mesh_node_indices = nodes
            .iter()
            .filter(|n| n.mesh().is_some())
            .map(|n| n.index())
            .collect();
    }

    if !mesh_node_indices.is_empty() {
        for node_idx in mesh_node_indices {
            let node = &nodes[node_idx];
            let Some(mesh) = node.mesh() else {
                continue;
            };
            let w_mesh = node_world_transforms
                .get(&node_idx)
                .copied()
                .unwrap_or(Mat4::IDENTITY);

            let skin_ctx = node.skin().map(|skin| {
                build_skin_context(&skin, buffers, node_world_transforms, node_to_joint)
            });

            let rigid_bone = if skin_ctx.is_none() {
                find_nearest_joint_ancestor(node_idx, parent_map, node_to_joint)
                    .map(|j| (j + VIRTUAL_BONE_COUNT) as i32)
                    .unwrap_or(0)
            } else {
                0
            };

            append_mesh_primitives(
                &mesh,
                buffers,
                w_mesh,
                world_to_pmx,
                skin_ctx.as_ref(),
                rigid_bone,
                &mut vertices,
                &mut indices,
                &mut weights,
                &mut submeshes,
                &mut morph_accum,
                &mut morph_name_to_slot,
            );
        }
    } else {
        for mesh in document.meshes() {
            append_mesh_primitives(
                &mesh,
                buffers,
                Mat4::IDENTITY,
                world_to_pmx,
                None,
                0,
                &mut vertices,
                &mut indices,
                &mut weights,
                &mut submeshes,
                &mut morph_accum,
                &mut morph_name_to_slot,
            );
        }
    }

    let total_vertices = vertices.len();
    let morph_targets = morph_accum
        .into_iter()
        .map(|(name, chunks)| {
            let mut merged_offsets = vec![Vec3::ZERO; total_vertices];
            for (vertex_offset, chunk) in chunks {
                for (i, &off) in chunk.iter().enumerate() {
                    if vertex_offset + i < total_vertices {
                        merged_offsets[vertex_offset + i] = off;
                    }
                }
            }
            MorphTargetEntry {
                name,
                offsets: merged_offsets,
            }
        })
        .collect();

    MergedGltfMesh {
        vertices,
        indices,
        weights,
        submeshes,
        morph_targets,
    }
}

struct SkinContext {
    bind_xforms: Vec<Mat4>,
    joint_to_global_bone: Vec<i32>,
}

fn build_skin_context(
    skin: &gltf::Skin,
    buffers: &[gltf::buffer::Data],
    node_world_transforms: &HashMap<usize, Mat4>,
    node_to_joint: &HashMap<usize, usize>,
) -> SkinContext {
    let reader = skin.reader(|buffer| Some(&buffers[buffer.index()]));
    let ibms: Vec<Mat4> = reader
        .read_inverse_bind_matrices()
        .map(|iter| iter.map(|m| Mat4::from_cols_array_2d(&m)).collect())
        .unwrap_or_default();

    let mut bind_xforms = Vec::new();
    let mut joint_to_global_bone = Vec::new();

    for (j_idx, joint_node) in skin.joints().enumerate() {
        let w_joint = node_world_transforms
            .get(&joint_node.index())
            .copied()
            .unwrap_or(Mat4::IDENTITY);
        let ibm = ibms.get(j_idx).copied().unwrap_or(Mat4::IDENTITY);
        bind_xforms.push(w_joint * ibm);

        let global_bone = node_to_joint
            .get(&joint_node.index())
            .map(|&idx| (idx + VIRTUAL_BONE_COUNT) as i32)
            .unwrap_or(0);
        joint_to_global_bone.push(global_bone);
    }

    SkinContext {
        bind_xforms,
        joint_to_global_bone,
    }
}

#[allow(clippy::too_many_arguments)]
fn append_mesh_primitives(
    mesh: &gltf::Mesh,
    buffers: &[gltf::buffer::Data],
    w_mesh: Mat4,
    world_to_pmx: Mat4,
    skin_ctx: Option<&SkinContext>,
    rigid_bone: i32,
    vertices: &mut Vec<RuntimeVertex>,
    indices: &mut Vec<u32>,
    weights: &mut Vec<VertexWeight>,
    submeshes: &mut Vec<SubMesh>,
    morph_accum: &mut Vec<(String, Vec<(usize, Vec<Vec3>)>)>,
    morph_name_to_slot: &mut HashMap<String, usize>,
) {
    let target_names = read_mesh_target_names(mesh);

    for primitive in mesh.primitives() {
        if primitive.mode() != gltf::mesh::Mode::Triangles {
            continue;
        }

        let reader = primitive.reader(|buffer| Some(&buffers[buffer.index()]));
        let vertex_offset = vertices.len() as u32;

        let raw_positions: Vec<[f32; 3]> = reader
            .read_positions()
            .map(|iter| iter.collect())
            .unwrap_or_default();
        let vertex_count = raw_positions.len();
        if vertex_count == 0 {
            continue;
        }

        let raw_normals: Vec<[f32; 3]> = reader
            .read_normals()
            .map(|iter| iter.collect())
            .unwrap_or_else(|| vec![[0.0, 0.0, 1.0]; vertex_count]);

        let uvs: Vec<Vec2> = reader
            .read_tex_coords(0)
            .map(|tc| {
                tc.into_f32()
                    .map(|uv| Vec2::new(uv[0], 1.0 - uv[1]))
                    .collect()
            })
            .unwrap_or_else(|| vec![Vec2::ZERO; vertex_count]);

        let mut vertex_total_xforms = Vec::with_capacity(vertex_count);
        let fallback_total = world_to_pmx * w_mesh;

        if let Some(ctx) = skin_ctx {
            let j0: Option<Vec<[u16; 4]>> =
                reader.read_joints(0).map(|j| j.into_u16().collect());
            let w0: Option<Vec<[f32; 4]>> =
                reader.read_weights(0).map(|w| w.into_f32().collect());
            let j1: Option<Vec<[u16; 4]>> =
                reader.read_joints(1).map(|j| j.into_u16().collect());
            let w1: Option<Vec<[f32; 4]>> =
                reader.read_weights(1).map(|w| w.into_f32().collect());

            for i in 0..vertex_count {
                let mut pairs: [(usize, f32); 8] = [(0, 0.0); 8];
                let mut pair_count = 0usize;

                if let (Some(joints0), Some(weights0)) = (j0.as_ref(), w0.as_ref()) {
                    for k in 0..4 {
                        let w = weights0[i][k];
                        if w > 0.0 && w.is_finite() {
                            pairs[pair_count] = (joints0[i][k] as usize, w);
                            pair_count += 1;
                        }
                    }
                }
                if let (Some(joints1), Some(weights1)) = (j1.as_ref(), w1.as_ref()) {
                    for k in 0..4 {
                        let w = weights1[i][k];
                        if w > 0.0 && w.is_finite() {
                            pairs[pair_count] = (joints1[i][k] as usize, w);
                            pair_count += 1;
                        }
                    }
                }

                // 超过 4 根骨骼时按权重降序保留 Top-4 并归一化
                pairs[..pair_count]
                    .sort_by(|a, b| b.1.partial_cmp(&a.1).unwrap_or(std::cmp::Ordering::Equal));
                let kept = pair_count.min(4);
                let weight_sum: f32 = pairs[..kept].iter().map(|p| p.1).sum();

                if weight_sum > NEAR_ZERO_EPSILON {
                    let mut out_bones = [0i32; 4];
                    let mut out_weights = [0.0f32; 4];
                    let mut m_bind = Mat4::ZERO;
                    for k in 0..kept {
                        let (local_joint, raw_w) = pairs[k];
                        let norm_w = raw_w / weight_sum;
                        let bone_idx = ctx
                            .joint_to_global_bone
                            .get(local_joint)
                            .copied()
                            .unwrap_or(0);
                        let bind_xform = ctx
                            .bind_xforms
                            .get(local_joint)
                            .copied()
                            .unwrap_or(Mat4::IDENTITY);
                        out_bones[k] = bone_idx;
                        out_weights[k] = norm_w;
                        m_bind += bind_xform * norm_w;
                    }
                    weights.push(VertexWeight::Bdef4 {
                        bones: out_bones,
                        weights: out_weights,
                    });
                    vertex_total_xforms.push(world_to_pmx * m_bind);
                } else {
                    weights.push(VertexWeight::Bdef1 { bone: 0 });
                    vertex_total_xforms.push(fallback_total);
                }
            }
        } else {
            weights.extend(std::iter::repeat_n(
                VertexWeight::Bdef1 { bone: rigid_bone },
                vertex_count,
            ));
            vertex_total_xforms.resize(vertex_count, fallback_total);
        }

        for i in 0..vertex_count {
            let m = vertex_total_xforms[i];
            let pos = m.transform_point3(Vec3::from_array(raw_positions[i]));
            let m3 = Mat3::from_mat4(m);
            let normal_mat = if m3.determinant().abs() > 1e-8 {
                m3.inverse().transpose()
            } else {
                m3
            };
            let norm = (normal_mat * Vec3::from_array(raw_normals[i])).normalize_or_zero();
            let norm = if norm.length_squared() > 0.0 {
                norm
            } else {
                Vec3::Z
            };

            vertices.push(RuntimeVertex {
                position: pos,
                normal: norm,
                uv: uvs[i],
                edge_scale: 1.0,
            });
        }

        let index_begin = indices.len() as u32;
        let raw_indices: Vec<u32> = match reader.read_indices() {
            Some(idx) => idx.into_u32().collect(),
            None => (0..vertex_count as u32).collect(),
        };

        let mut index_count = 0u32;
        for tri in raw_indices.chunks_exact(3) {
            let (i0, i1, i2) = (tri[0] as usize, tri[1] as usize, tri[2] as usize);
            if i0 >= vertex_count || i1 >= vertex_count || i2 >= vertex_count {
                continue;
            }
            // 若顶点复合变换含奇数次镜像（负行列式），反转绕序保证面朝向一致
            let det = vertex_total_xforms[i0].determinant();
            if det < 0.0 {
                indices.push(tri[0] + vertex_offset);
                indices.push(tri[2] + vertex_offset);
                indices.push(tri[1] + vertex_offset);
            } else {
                indices.push(tri[0] + vertex_offset);
                indices.push(tri[1] + vertex_offset);
                indices.push(tri[2] + vertex_offset);
            }
            index_count += 3;
        }

        let material_id = primitive.material().index().unwrap_or(0);
        submeshes.push(SubMesh::new(index_begin, index_count, material_id as i32));

        // 收集 Morph Targets 并合并到按名字对齐的全局槽位
        for (target_idx, (positions_opt, _, _)) in reader.read_morph_targets().enumerate() {
            let Some(pos_iter) = positions_opt else {
                continue;
            };
            let chunk: Vec<Vec3> = pos_iter
                .enumerate()
                .map(|(i, p)| {
                    if i < vertex_count {
                        vertex_total_xforms[i].transform_vector3(Vec3::from_array(p))
                    } else {
                        Vec3::ZERO
                    }
                })
                .collect();

            let target_name = target_names
                .get(target_idx)
                .filter(|s| !s.is_empty())
                .cloned()
                .unwrap_or_else(|| format!("morph_{}", target_idx));

            let slot = match morph_name_to_slot.get(&target_name).copied() {
                Some(existing) => existing,
                None => {
                    let new_slot = morph_accum.len();
                    morph_name_to_slot.insert(target_name.clone(), new_slot);
                    morph_accum.push((target_name, Vec::new()));
                    new_slot
                }
            };
            morph_accum[slot]
                .1
                .push((vertex_offset as usize, chunk));
        }
    }
}

fn read_mesh_target_names(mesh: &gltf::Mesh) -> Vec<String> {
    let Some(raw_extras) = mesh.extras().as_ref() else {
        return Vec::new();
    };
    let Ok(serde_json::Value::Object(map)) =
        serde_json::from_str::<serde_json::Value>(raw_extras.get())
    else {
        return Vec::new();
    };
    map.get("targetNames")
        .and_then(serde_json::Value::as_array)
        .map(|arr| {
            arr.iter()
                .map(|v| v.as_str().unwrap_or("").to_string())
                .collect()
        })
        .unwrap_or_default()
}

fn build_gltf_skeleton(
    document: &gltf::Document,
    ordered_joint_nodes: &[usize],
    node_to_joint: &HashMap<usize, usize>,
    parent_map: &HashMap<usize, usize>,
    node_world_transforms: &HashMap<usize, Mat4>,
    world_to_pmx: Mat4,
    config: &RigAdapterConfig,
) -> BoneSet {
    let mut bone_set = BoneSet::new();

    if ordered_joint_nodes.is_empty() {
        let mut root = BoneLink::new("全ての親".to_string());
        root.initial_position = Vec3::ZERO;
        root.parent_index = -1;
        root.flags = BoneFlags::ROTATABLE | BoneFlags::MOVABLE;
        bone_set.add_bone(root);
        bone_set.build_hierarchy();
        return bone_set;
    }

    let nodes: Vec<_> = document.nodes().collect();
    let ordered_pairs: Vec<(usize, String)> = ordered_joint_nodes
        .iter()
        .map(|&node_idx| {
            let raw_name = nodes
                .get(node_idx)
                .and_then(|n| n.name())
                .unwrap_or("unknown")
                .to_string();
            (node_idx, raw_name)
        })
        .collect();

    let resolved = rig_mapping::resolve_rig_bone_names(&ordered_pairs, parent_map, config);

    let hips_node = resolved.hips_node.unwrap_or(ordered_joint_nodes[0]);
    let hips_pos = node_world_transforms
        .get(&hips_node)
        .map(|w| world_to_pmx.transform_point3(w.col(3).truncate()))
        .unwrap_or(Vec3::ZERO);

    vrm_skeleton::inject_virtual_bones(&mut bone_set, hips_pos);

    for &node_idx in ordered_joint_nodes {
        let name = resolved
            .names
            .get(&node_idx)
            .cloned()
            .unwrap_or_else(|| format!("bone_{}", node_idx));
        let mut bone = BoneLink::new(name);

        let w_joint = node_world_transforms
            .get(&node_idx)
            .copied()
            .unwrap_or(Mat4::IDENTITY);
        bone.initial_position = world_to_pmx.transform_point3(w_joint.col(3).truncate());

        if Some(node_idx) == resolved.hips_node {
            bone.parent_index = 2; // グルーブ
        } else {
            bone.parent_index = find_nearest_joint_ancestor(node_idx, parent_map, node_to_joint)
                .map(|idx| (idx + VIRTUAL_BONE_COUNT) as i32)
                .unwrap_or(2); // 未挂在骨链下的独立骨骼默认跟随 グルーブ
        }

        bone.flags = BoneFlags::ROTATABLE | BoneFlags::MOVABLE;
        bone_set.add_bone(bone);
    }

    vrm_skeleton::inject_ik_bones(&mut bone_set);
    bone_set.build_hierarchy();
    vrm_skeleton::apply_arm_rest_rotations(&mut bone_set);

    bone_set
}

fn build_morph_manager(
    morph_targets: &[MorphTargetEntry],
    vertex_count: usize,
    material_count: usize,
) -> MorphManager {
    let mut manager = MorphManager::new();
    manager.set_vertex_count(vertex_count);
    manager.set_material_count(material_count);

    for entry in morph_targets {
        let offsets: Vec<VertexMorphOffset> = entry
            .offsets
            .iter()
            .enumerate()
            .filter(|(_, off)| off.length_squared() > NEAR_ZERO_EPSILON * NEAR_ZERO_EPSILON)
            .map(|(i, &offset)| VertexMorphOffset {
                vertex_index: i as u32,
                offset,
            })
            .collect();

        if offsets.is_empty() {
            continue;
        }

        if manager.find_morph_by_name(&entry.name).is_none() {
            let mut morph = Morph::new(entry.name.clone(), MorphType::Vertex);
            morph.vertex_offsets = offsets.clone();
            manager.add_morph(morph);
        }

        if let Some(mmd_alias) = rig_mapping::map_gltf_morph_to_mmd(&entry.name) {
            if manager.find_morph_by_name(mmd_alias).is_none() {
                let mut alias_morph = Morph::new(mmd_alias.to_string(), MorphType::Vertex);
                alias_morph.vertex_offsets = offsets;
                manager.add_morph(alias_morph);
            }
        }
    }

    manager
}

fn fnv1a_64_hex(bytes: &[u8]) -> String {
    let mut hash: u64 = 0xcbf29ce484222325;
    for &b in bytes {
        hash ^= b as u64;
        hash = hash.wrapping_mul(0x100000001b3);
    }
    format!("{:016x}", hash)
}

fn extract_gltf_textures(
    source_path: &Path,
    model_dir: &Path,
    images: &[gltf::image::Data],
) -> Vec<String> {
    let stem = source_path
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("gltf");
    let stem_hash = fnv1a_64_hex(stem.as_bytes());
    let source_mtime = std::fs::metadata(source_path)
        .and_then(|m| m.modified())
        .unwrap_or(SystemTime::UNIX_EPOCH);

    let mut paths = Vec::with_capacity(images.len());
    for (i, img_data) in images.iter().enumerate() {
        let filename = format!(".gltf_tex_{}_{}.png", stem_hash, i);
        let full_path = model_dir.join(&filename);

        if let Ok(meta) = std::fs::metadata(&full_path) {
            if meta.len() > 0 {
                if let Ok(tex_mtime) = meta.modified() {
                    if tex_mtime >= source_mtime {
                        paths.push(full_path.to_string_lossy().replace('\\', "/"));
                        continue;
                    }
                }
            }
        }

        let write_res = save_gltf_image_png(&full_path, img_data);
        match write_res {
            Ok(()) => {
                paths.push(full_path.to_string_lossy().replace('\\', "/"));
            }
            Err(e) => {
                log::warn!("glTF 纹理写入失败 {}: {}", filename, e);
                paths.push(String::new());
            }
        }
    }

    paths
}

fn save_gltf_image_png(
    full_path: &Path,
    img_data: &gltf::image::Data,
) -> std::result::Result<(), Box<dyn std::error::Error>> {
    match img_data.format {
        gltf::image::Format::R8G8B8 => {
            image::save_buffer(
                full_path,
                &img_data.pixels,
                img_data.width,
                img_data.height,
                image::ColorType::Rgb8,
            )?;
        }
        gltf::image::Format::R8G8B8A8 => {
            image::save_buffer(
                full_path,
                &img_data.pixels,
                img_data.width,
                img_data.height,
                image::ColorType::Rgba8,
            )?;
        }
        gltf::image::Format::R8 => {
            image::save_buffer(
                full_path,
                &img_data.pixels,
                img_data.width,
                img_data.height,
                image::ColorType::L8,
            )?;
        }
        gltf::image::Format::R8G8 => {
            image::save_buffer(
                full_path,
                &img_data.pixels,
                img_data.width,
                img_data.height,
                image::ColorType::La8,
            )?;
        }
        gltf::image::Format::R16
        | gltf::image::Format::R16G16
        | gltf::image::Format::R16G16B16
        | gltf::image::Format::R16G16B16A16 => {
            let color_type = match img_data.format {
                gltf::image::Format::R16 => image::ColorType::L8,
                gltf::image::Format::R16G16 => image::ColorType::La8,
                gltf::image::Format::R16G16B16 => image::ColorType::Rgb8,
                _ => image::ColorType::Rgba8,
            };
            let pixels_8bit: Vec<u8> = img_data
                .pixels
                .chunks_exact(2)
                .map(|c| c[1])
                .collect();
            image::save_buffer(
                full_path,
                &pixels_8bit,
                img_data.width,
                img_data.height,
                color_type,
            )?;
        }
        gltf::image::Format::R32G32B32FLOAT | gltf::image::Format::R32G32B32A32FLOAT => {
            let color_type = match img_data.format {
                gltf::image::Format::R32G32B32FLOAT => image::ColorType::Rgb8,
                _ => image::ColorType::Rgba8,
            };
            let pixels_8bit: Vec<u8> = img_data
                .pixels
                .chunks_exact(4)
                .map(|c| {
                    let v = f32::from_le_bytes([c[0], c[1], c[2], c[3]]).clamp(0.0, 1.0);
                    (v * 255.0).round() as u8
                })
                .collect();
            image::save_buffer(
                full_path,
                &pixels_8bit,
                img_data.width,
                img_data.height,
                color_type,
            )?;
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;
    use std::time::{SystemTime, UNIX_EPOCH};

    struct TempDirGuard {
        path: std::path::PathBuf,
    }

    impl TempDirGuard {
        fn new(prefix: &str) -> Self {
            let nanos = SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .unwrap()
                .as_nanos();
            let path = std::env::temp_dir().join(format!("{}_{}_{}", prefix, std::process::id(), nanos));
            fs::create_dir_all(&path).unwrap();
            Self { path }
        }
    }

    impl Drop for TempDirGuard {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.path);
        }
    }

    /// 构造合法二进制 `.glb`（magic + version 2 + JSON chunk + BIN chunk）
    fn build_glb_bytes(json_value: serde_json::Value, mut bin_data: Vec<u8>) -> Vec<u8> {
        let mut json_bytes = serde_json::to_vec(&json_value).unwrap();
        while json_bytes.len() % 4 != 0 {
            json_bytes.push(b' ');
        }
        while bin_data.len() % 4 != 0 {
            bin_data.push(0);
        }

        let total_len = 12 + 8 + json_bytes.len() + 8 + bin_data.len();
        let mut out = Vec::with_capacity(total_len);
        out.extend_from_slice(&0x46546C67u32.to_le_bytes()); // "glTF"
        out.extend_from_slice(&2u32.to_le_bytes()); // version 2
        out.extend_from_slice(&(total_len as u32).to_le_bytes());

        // JSON chunk
        out.extend_from_slice(&(json_bytes.len() as u32).to_le_bytes());
        out.extend_from_slice(&0x4E4F534Au32.to_le_bytes());
        out.extend_from_slice(&json_bytes);

        // BIN chunk
        out.extend_from_slice(&(bin_data.len() as u32).to_le_bytes());
        out.extend_from_slice(&0x004E4942u32.to_le_bytes());
        out.extend_from_slice(&bin_data);
        out
    }

    fn push_vec3(buf: &mut Vec<u8>, v: [f32; 3]) {
        for f in v {
            buf.extend_from_slice(&f.to_le_bytes());
        }
    }

    fn push_vec2(buf: &mut Vec<u8>, v: [f32; 2]) {
        for f in v {
            buf.extend_from_slice(&f.to_le_bytes());
        }
    }

    fn push_mat4(buf: &mut Vec<u8>, m: Mat4) {
        for f in m.to_cols_array() {
            buf.extend_from_slice(&f.to_le_bytes());
        }
    }

    fn pad4(buf: &mut Vec<u8>) {
        while buf.len() % 4 != 0 {
            buf.push(0);
        }
    }

    #[test]
    fn loads_rigify_character_glb_with_armature_scale_roll_twist_accessory_morphs_and_texture() {
        let dir = TempDirGuard::new("gltf_rigify_test");

        // 构造一个带 0.01 缩放和绕 X 轴 90° 旋转的 Armature 根节点
        // 以及带非单位 Bone Roll 旋转的骨骼节点
        let arm_rot = glam::Quat::from_rotation_x(std::f32::consts::FRAC_PI_2);
        let roll_rot = glam::Quat::from_rotation_y(0.6);

        let mut bin = Vec::new();

        // 0: body positions (3 vertices)
        let pos_off = bin.len();
        push_vec3(&mut bin, [0.0, 0.0, 0.0]);
        push_vec3(&mut bin, [100.0, 0.0, 0.0]);
        push_vec3(&mut bin, [0.0, 0.0, 100.0]); // 经 Armature X+90° 后 Y=+1.0m

        // 1: body normals (3 vertices)
        let norm_off = bin.len();
        push_vec3(&mut bin, [0.0, 1.0, 0.0]);
        push_vec3(&mut bin, [0.0, 1.0, 0.0]);
        push_vec3(&mut bin, [0.0, 1.0, 0.0]);

        // 2: body uvs (3 vertices)
        let uv_off = bin.len();
        push_vec2(&mut bin, [0.0, 0.0]);
        push_vec2(&mut bin, [1.0, 0.0]);
        push_vec2(&mut bin, [0.0, 1.0]);

        // 3: body joints_0 (u16 x 4)
        let joints_off = bin.len();
        for j in [[0u16, 0, 0, 0], [5, 0, 0, 0], [6, 0, 0, 0]] {
            for idx in j {
                bin.extend_from_slice(&idx.to_le_bytes());
            }
        }

        // 4: body weights_0 (f32 x 4)
        let weights_off = bin.len();
        for _ in 0..3 {
            for w in [1.0f32, 0.0, 0.0, 0.0] {
                bin.extend_from_slice(&w.to_le_bytes());
            }
        }

        // 5: body indices (u16 x 3)
        let idx_off = bin.len();
        for i in [0u16, 1, 2] {
            bin.extend_from_slice(&i.to_le_bytes());
        }
        pad4(&mut bin);

        // 6..8: 3 个 morph targets (blink, aa, custom_smile)
        let morph0_off = bin.len();
        push_vec3(&mut bin, [0.0, 10.0, 0.0]);
        push_vec3(&mut bin, [0.0, 0.0, 0.0]);
        push_vec3(&mut bin, [0.0, 0.0, 0.0]);

        let morph1_off = bin.len();
        push_vec3(&mut bin, [0.0, 0.0, 0.0]);
        push_vec3(&mut bin, [5.0, 0.0, 0.0]);
        push_vec3(&mut bin, [0.0, 0.0, 0.0]);

        let morph2_off = bin.len();
        push_vec3(&mut bin, [0.0, 0.0, 0.0]);
        push_vec3(&mut bin, [0.0, 0.0, 0.0]);
        push_vec3(&mut bin, [0.0, 0.0, 3.0]);

        // 9: 8 joints IBMs = inverse(world_transform of each joint)
        // joint node indices: 1=DEF-spine, 2=DEF-spine.006, 3=DEF-upper_arm.L,
        // 4=DEF-upper_arm.L.001, 5=DEF-forearm.L, 6=DEF-thigh.L, 7=DEF-shin.L, 8=DEF-foot.L
        let w_arm = Mat4::from_scale_rotation_translation(
            Vec3::splat(0.01),
            arm_rot,
            Vec3::ZERO,
        );
        let joint_locals = [
            Mat4::from_rotation_translation(roll_rot, Vec3::new(0.0, 0.0, 90.0)), // DEF-spine
            Mat4::from_translation(Vec3::new(0.0, 0.0, 60.0)),                   // DEF-spine.006
            Mat4::from_rotation_translation(roll_rot, Vec3::new(20.0, 0.0, 45.0)), // DEF-upper_arm.L
            Mat4::from_translation(Vec3::new(10.0, 0.0, 0.0)),                   // DEF-upper_arm.L.001
            Mat4::from_translation(Vec3::new(25.0, 0.0, 0.0)),                   // DEF-forearm.L
            Mat4::from_translation(Vec3::new(10.0, 0.0, -5.0)),                  // DEF-thigh.L
            Mat4::from_translation(Vec3::new(0.0, 0.0, -40.0)),                  // DEF-shin.L
            Mat4::from_translation(Vec3::new(0.0, 0.0, -40.0)),                  // DEF-foot.L
        ];
        // 计算各关节真实世界变换
        let w1 = w_arm * joint_locals[0];
        let w2 = w1 * joint_locals[1];
        let w3 = w1 * joint_locals[2];
        let w4 = w3 * joint_locals[3];
        let w5 = w3 * joint_locals[4];
        let w6 = w1 * joint_locals[5];
        let w7 = w6 * joint_locals[6];
        let w8 = w7 * joint_locals[7];
        let joint_worlds = [w1, w2, w3, w4, w5, w6, w7, w8];

        let ibm_off = bin.len();
        for w in &joint_worlds {
            // glTF 规范: IBM = inverse(joint_world) * mesh_world，因此 joint_world * IBM = mesh_world
            push_mat4(&mut bin, w.inverse() * w_arm);
        }

        // 10: rigid accessory positions (1 triangle)
        let acc_pos_off = bin.len();
        push_vec3(&mut bin, [0.0, 0.0, 0.0]);
        push_vec3(&mut bin, [5.0, 0.0, 0.0]);
        push_vec3(&mut bin, [0.0, 5.0, 0.0]);

        // 11: 2x2 PNG image embedded in bufferView
        let mut png_bytes = Vec::new();
        {
            let img = image::RgbaImage::from_pixel(2, 2, image::Rgba([255, 128, 64, 255]));
            let mut cursor = std::io::Cursor::new(&mut png_bytes);
            img.write_to(&mut cursor, image::ImageFormat::Png).unwrap();
        }
        let img_off = bin.len();
        let img_len = png_bytes.len();
        bin.extend_from_slice(&png_bytes);
        pad4(&mut bin);

        let gltf_json = serde_json::json!({
            "asset": { "version": "2.0" },
            "scene": 0,
            "scenes": [{ "nodes": [0] }],
            "nodes": [
                {
                    "name": "Armature",
                    "scale": [0.01, 0.01, 0.01],
                    "rotation": [arm_rot.x, arm_rot.y, arm_rot.z, arm_rot.w],
                    "children": [1, 9]
                },
                {
                    "name": "DEF-spine",
                    "translation": [0.0, 0.0, 90.0],
                    "rotation": [roll_rot.x, roll_rot.y, roll_rot.z, roll_rot.w],
                    "children": [2, 3, 6]
                },
                {
                    "name": "DEF-spine.006",
                    "translation": [0.0, 0.0, 60.0],
                    "children": [10]
                },
                {
                    "name": "DEF-upper_arm.L",
                    "translation": [20.0, 0.0, 45.0],
                    "rotation": [roll_rot.x, roll_rot.y, roll_rot.z, roll_rot.w],
                    "children": [4, 5]
                },
                {
                    "name": "DEF-upper_arm.L.001",
                    "translation": [10.0, 0.0, 0.0]
                },
                {
                    "name": "DEF-forearm.L",
                    "translation": [25.0, 0.0, 0.0]
                },
                {
                    "name": "DEF-thigh.L",
                    "translation": [10.0, 0.0, -5.0],
                    "children": [7]
                },
                {
                    "name": "DEF-shin.L",
                    "translation": [0.0, 0.0, -40.0],
                    "children": [8]
                },
                {
                    "name": "DEF-foot.L",
                    "translation": [0.0, 0.0, -40.0]
                },
                {
                    "name": "BodyMesh",
                    "mesh": 0,
                    "skin": 0
                },
                {
                    "name": "HeadAccessory",
                    "mesh": 1
                }
            ],
            "skins": [{
                "inverseBindMatrices": 9,
                "joints": [1, 2, 3, 4, 5, 6, 7, 8]
            }],
            "meshes": [
                {
                    "name": "Body",
                    "extras": { "targetNames": ["blink", "aa", "custom_smile"] },
                    "primitives": [{
                        "attributes": {
                            "POSITION": 0,
                            "NORMAL": 1,
                            "TEXCOORD_0": 2,
                            "JOINTS_0": 3,
                            "WEIGHTS_0": 4
                        },
                        "indices": 5,
                        "material": 0,
                        "targets": [
                            { "POSITION": 6 },
                            { "POSITION": 7 },
                            { "POSITION": 8 }
                        ]
                    }]
                },
                {
                    "name": "Hat",
                    "primitives": [{
                        "attributes": { "POSITION": 10 },
                        "material": 0
                    }]
                }
            ],
            "materials": [{
                "name": "SkinMat",
                "pbrMetallicRoughness": {
                    "baseColorTexture": { "index": 0 }
                }
            }],
            "textures": [{ "source": 0 }],
            "images": [{
                "bufferView": 11,
                "mimeType": "image/png"
            }],
            "buffers": [{ "byteLength": bin.len() }],
            "bufferViews": [
                { "buffer": 0, "byteOffset": pos_off, "byteLength": 36 },
                { "buffer": 0, "byteOffset": norm_off, "byteLength": 36 },
                { "buffer": 0, "byteOffset": uv_off, "byteLength": 24 },
                { "buffer": 0, "byteOffset": joints_off, "byteLength": 24 },
                { "buffer": 0, "byteOffset": weights_off, "byteLength": 48 },
                { "buffer": 0, "byteOffset": idx_off, "byteLength": 8 },
                { "buffer": 0, "byteOffset": morph0_off, "byteLength": 36 },
                { "buffer": 0, "byteOffset": morph1_off, "byteLength": 36 },
                { "buffer": 0, "byteOffset": morph2_off, "byteLength": 36 },
                { "buffer": 0, "byteOffset": ibm_off, "byteLength": 8 * 64 },
                { "buffer": 0, "byteOffset": acc_pos_off, "byteLength": 36 },
                { "buffer": 0, "byteOffset": img_off, "byteLength": img_len }
            ],
            "accessors": [
                { "bufferView": 0, "componentType": 5126, "count": 3, "type": "VEC3", "min": [0.0, 0.0, 0.0], "max": [100.0, 0.0, 100.0] },
                { "bufferView": 1, "componentType": 5126, "count": 3, "type": "VEC3" },
                { "bufferView": 2, "componentType": 5126, "count": 3, "type": "VEC2" },
                { "bufferView": 3, "componentType": 5123, "count": 3, "type": "VEC4" },
                { "bufferView": 4, "componentType": 5126, "count": 3, "type": "VEC4" },
                { "bufferView": 5, "componentType": 5123, "count": 3, "type": "SCALAR" },
                { "bufferView": 6, "componentType": 5126, "count": 3, "type": "VEC3" },
                { "bufferView": 7, "componentType": 5126, "count": 3, "type": "VEC3" },
                { "bufferView": 8, "componentType": 5126, "count": 3, "type": "VEC3" },
                { "bufferView": 9, "componentType": 5126, "count": 8, "type": "MAT4" },
                { "bufferView": 10, "componentType": 5126, "count": 3, "type": "VEC3", "min": [0.0, 0.0, 0.0], "max": [5.0, 5.0, 0.0] }
            ]
        });

        let glb_path = dir.path.join("rigify_char.glb");
        fs::write(&glb_path, build_glb_bytes(gltf_json, bin)).unwrap();

        let model = load_gltf(&glb_path).expect("Rigify GLB 应成功加载");
        assert!(!model.is_vrm());
        assert_eq!(model.vertex_count(), 6);
        assert_eq!(model.index_count(), 6);

        // 校验骨骼：3 虚拟骨 + 8 glTF 骨 + 1 足部 IK（左足ＩＫ，因为只放了左腿）= 12
        assert!(model.bone_manager.find_bone_by_name("全ての親").is_some());
        assert!(model.bone_manager.find_bone_by_name("センター").is_some());
        assert!(model.bone_manager.find_bone_by_name("グルーブ").is_some());
        assert!(model.bone_manager.find_bone_by_name("下半身").is_some());
        assert!(model.bone_manager.find_bone_by_name("頭").is_some());
        assert!(model.bone_manager.find_bone_by_name("左腕").is_some());
        assert!(model.bone_manager.find_bone_by_name("DEF-upper_arm.L.001").is_some());
        assert!(model.bone_manager.find_bone_by_name("左ひじ").is_some());
        assert!(model.bone_manager.find_bone_by_name("左足ＩＫ").is_some());

        // 验证非单位 Armature 缩放(0.01) + 旋转(90°) 烘焙后顶点位置落在 PMX 空间预期值
        // Scene DFS 先访问 HeadAccessory (0..3)，再访问 BodyMesh (3..6)
        assert!(
            (model.vertices[5].position.y + 12.5).abs() < 1e-3,
            "unexpected BodyMesh vertex[2] position: {:?}",
            model.vertices[5].position
        );

        // 验证非 IK/非手臂顶点在静息态 CPU 蒙皮下与初始烘焙顶点一致（说明 Bone Roll 已正确归零）
        for i in [0usize, 1, 2, 3] {
            let diff = (model.update_positions[i] - model.vertices[i].position).length();
            assert!(
                diff < 1e-3,
                "vertex {} rest skinning drift: {}",
                i,
                diff
            );
        }

        // 验证 T-pose -> A-pose 修正已触发
        let left_arm_idx = model.bone_manager.find_bone_by_name("左腕").unwrap();
        let left_arm = model.bone_manager.get_bone(left_arm_idx).unwrap();
        assert_ne!(left_arm.rest_rotation, glam::Quat::IDENTITY);

        // 验证刚体挂件(0..3)顶点绑定到 頭 骨骼
        let head_idx = model.bone_manager.find_bone_by_name("頭").unwrap() as i32;
        match &model.weights[0] {
            VertexWeight::Bdef1 { bone } => assert_eq!(*bone, head_idx),
            other => panic!("刚体挂件应绑定 Bdef1 到 頭, 实际: {:?}", other),
        }

        // 验证 Morph 原名与 MMD 别名均注册
        assert!(model.morph_manager.find_morph_by_name("blink").is_some());
        assert!(model.morph_manager.find_morph_by_name("まばたき").is_some());
        assert!(model.morph_manager.find_morph_by_name("あ").is_some());
        assert!(model.morph_manager.find_morph_by_name("custom_smile").is_some());

        // 验证提取的 PNG 纹理存在且可读
        assert_eq!(model.texture_paths.len(), 1);
        let tex_path = std::path::Path::new(&model.texture_paths[0]);
        assert!(tex_path.is_file());
        assert!(image::open(tex_path).is_ok());
    }

    #[test]
    fn loads_static_unrigged_glb_and_sidecar_rig_override() {
        let dir = TempDirGuard::new("gltf_static_override_test");

        let mut bin = Vec::new();
        push_vec3(&mut bin, [0.0, 0.0, 0.0]);
        push_vec3(&mut bin, [1.0, 0.0, 0.0]);
        push_vec3(&mut bin, [0.0, 1.0, 0.0]);

        let static_json = serde_json::json!({
            "asset": { "version": "2.0" },
            "scene": 0,
            "scenes": [{ "nodes": [0] }],
            "nodes": [{ "name": "Prop", "mesh": 0 }],
            "meshes": [{
                "primitives": [{
                    "attributes": { "POSITION": 0 }
                }]
            }],
            "buffers": [{ "byteLength": bin.len() }],
            "bufferViews": [{ "buffer": 0, "byteOffset": 0, "byteLength": 36 }],
            "accessors": [{
                "bufferView": 0,
                "componentType": 5126,
                "count": 3,
                "type": "VEC3",
                "min": [0.0, 0.0, 0.0],
                "max": [1.0, 1.0, 0.0]
            }]
        });

        let static_glb = dir.path.join("prop.glb");
        fs::write(&static_glb, build_glb_bytes(static_json, bin)).unwrap();
        fs::write(
            dir.path.join("rig_map.json"),
            r#"{"scale": 2.0, "bones": {"CustomRoot": "hips"}}"#,
        )
        .unwrap();

        let model = load_gltf(&static_glb).expect("静态无蒙皮无材质 GLB 应成功加载");
        assert_eq!(model.vertex_count(), 3);
        assert_eq!(model.index_count(), 3);
        assert_eq!(model.material_count(), 1);
        assert_eq!(model.bone_manager.bone_count(), 1);
        assert!(model.bone_manager.find_bone_by_name("全ての親").is_some());
        // 自定义 scale=2.0 生效，(1, 0, 0) 经 180° Y 旋转后为 (-2, 0, 0)
        assert!((model.vertices[1].position.x + 2.0).abs() < 1e-4);
    }
}
