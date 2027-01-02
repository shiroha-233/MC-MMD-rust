//! 保形态分层 QEM 网格简化与超高模顶点压缩（Link Condition + 密度地板 + 法线/UV/误差硬保护 + MMLOD002 磁盘缓存）。

use std::cmp::Reverse;
use std::collections::{BinaryHeap, HashMap};
use std::fs;
use std::io::{BufReader, BufWriter, Read, Write};
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::Instant;

use glam::Vec3;
use rayon::prelude::*;

use super::{MmdMaterial, MmdModel, RuntimeVertex, SubMesh, VertexWeight};
use crate::morph::{MorphManager, MorphType};

/// 触发自动 LOD 的最小顶点数阈值（<= 15,000 顶点完全跳过，零改动）。
pub const LOD_MIN_VERTICES: usize = 15_000;
/// 触发加载期基础网格高画质压缩的顶点数阈值（压缩实存顶点，彻底加速 CPU/GPU 蒙皮与传输）。
pub const COMPACT_MIN_VERTICES: usize = 45_000;

const LOD_CACHE_MAGIC: &[u8; 8] = b"MMLOD002";
const SMALL_SUBMESH_TRIS: usize = 1_500;
const BOUNDARY_QEM_WEIGHT: f64 = 100.0;
const NORMAL_VERT_MIN_DOT: f32 = 0.70;
const NORMAL_FLIP_MIN_DOT: f32 = 0.50;
const UV_MAX_EDGE_DIST_SQ: f32 = 0.08 * 0.08;
const DEGENERATE_AREA_SQ_EPS: f32 = 1e-12;
const FIFO_CACHE_SIZE: usize = 32;

static LOD_CACHE_DIR: Mutex<Option<PathBuf>> = Mutex::new(None);

/// 设置磁盘 LOD 缓存目录（传 None 禁用磁盘缓存）。
pub fn set_lod_cache_dir(dir: Option<PathBuf>) {
    if let Ok(mut guard) = LOD_CACHE_DIR.lock() {
        *guard = dir;
    }
}

fn current_lod_cache_dir() -> Option<PathBuf> {
    LOD_CACHE_DIR.lock().ok().and_then(|g| g.clone())
}

/// 单个 LOD 层级网格（与基础网格共享顶点缓冲）。
#[derive(Clone, Debug)]
pub struct LodMesh {
    pub indices: Vec<u32>,
    pub submeshes: Vec<SubMesh>,
    /// 升序去重的活跃顶点索引，供 Compute Shader 稀疏派发。
    pub active_vertices: Vec<u32>,
}

/// 压缩后的基础网格（仅对 > COMPACT_MIN_VERTICES 的超高模生成）。
#[derive(Clone, Debug)]
struct CompactedBase {
    kept_old_vertices: Vec<u32>,
    indices: Vec<u32>,
    submeshes: Vec<SubMesh>,
}

#[derive(Clone, Copy)]
struct SimplifyProfile {
    density_floor: f64,
    max_geom_err_ratio: f64,
    max_edge_ratio: f64,
    min_vert_normal_dot: f32,
    protect_skin_and_silk: bool,
    target_cap_ratio: f64,
}

/// 对称 4x4 二次误差矩阵（存储上三角 10 个元素）。
#[derive(Clone, Copy, Default)]
struct Quadric {
    m: [f64; 10],
}

impl Quadric {
    #[inline]
    fn from_plane(nx: f64, ny: f64, nz: f64, d: f64) -> Self {
        Self {
            m: [
                nx * nx,
                nx * ny,
                nx * nz,
                nx * d,
                ny * ny,
                ny * nz,
                ny * d,
                nz * nz,
                nz * d,
                d * d,
            ],
        }
    }

    #[inline]
    fn add_assign(&mut self, rhs: &Self) {
        for i in 0..10 {
            self.m[i] += rhs.m[i];
        }
    }

    #[inline]
    fn scale(&mut self, s: f64) {
        for v in &mut self.m {
            *v *= s;
        }
    }

    #[inline]
    fn evaluate(&self, p: Vec3) -> f64 {
        let x = p.x as f64;
        let y = p.y as f64;
        let z = p.z as f64;
        let q = &self.m;
        let val = q[0] * x * x
            + 2.0 * q[1] * x * y
            + 2.0 * q[2] * x * z
            + 2.0 * q[3] * x
            + q[4] * y * y
            + 2.0 * q[5] * y * z
            + 2.0 * q[6] * y
            + q[7] * z * z
            + 2.0 * q[8] * z
            + q[9];
        val.max(0.0)
    }
}

#[derive(Clone, Copy, Eq, PartialEq)]
struct EdgeCandidate {
    cost_bits: u64,
    u: u32,
    v: u32,
    gen_u: u32,
    gen_v: u32,
}

impl EdgeCandidate {
    #[inline]
    fn new(cost: f64, u: u32, v: u32, gen_u: u32, gen_v: u32) -> Self {
        let sanitized = if cost.is_finite() && cost >= 0.0 {
            cost
        } else {
            f64::MAX
        };
        Self {
            cost_bits: sanitized.to_bits(),
            u,
            v,
            gen_u,
            gen_v,
        }
    }
}

impl Ord for EdgeCandidate {
    #[inline]
    fn cmp(&self, other: &Self) -> std::cmp::Ordering {
        self.cost_bits
            .cmp(&other.cost_bits)
            .then_with(|| self.u.cmp(&other.u))
            .then_with(|| self.v.cmp(&other.v))
    }
}

impl PartialOrd for EdgeCandidate {
    #[inline]
    fn partial_cmp(&self, other: &Self) -> Option<std::cmp::Ordering> {
        Some(self.cmp(other))
    }
}

struct SubMeshInput<'a> {
    submesh_index: usize,
    material_id: i32,
    indices: &'a [u32],
    target_tris: usize,
}

/// 为模型执行超高模基础压缩（> 45,000 顶点）并构建多级 LOD（> 15,000 顶点）。
pub(crate) fn prepare_model_lods(model: &mut MmdModel) {
    if std::env::var("MMD_MESH_LOD_MODE")
        .map(|v| v.eq_ignore_ascii_case("off"))
        .unwrap_or(false)
    {
        model.lod_meshes.clear();
        return;
    }

    let orig_verts = model.vertices.len();
    let orig_tris = model.indices.len() / 3;
    if orig_verts <= LOD_MIN_VERTICES || orig_tris == 0 || model.submeshes.is_empty() {
        model.lod_meshes.clear();
        return;
    }

    let morph_locked = collect_morph_locked_vertices(orig_verts, &model.morph_manager);
    let cache_key = compute_model_hash(&model.vertices, &model.indices, &model.submeshes, &morph_locked);

    if let Some(cache_dir) = current_lod_cache_dir() {
        if let Some((compacted_opt, lods)) =
            try_load_cached_bundle(&cache_dir, cache_key, orig_verts, model.submeshes.len())
        {
            if let Some(compacted) = compacted_opt {
                apply_compacted_base(model, compacted);
            }
            model.lod_meshes = lods;
            log::info!(
                "LOD 缓存命中: 原 {}v/{}t -> 基础 {}v/{}t, LOD1 {}t, LOD2 {}t",
                orig_verts,
                orig_tris,
                model.vertices.len(),
                model.indices.len() / 3,
                model.lod_meshes.first().map_or(0, |l| l.indices.len() / 3),
                model.lod_meshes.get(1).map_or(0, |l| l.indices.len() / 3),
            );
            return;
        }
    }

    let started = Instant::now();
    let mut compacted_for_cache: Option<CompactedBase> = None;

    // 1. 超高模（> 45k 顶点）先执行高画质无损感基础压缩并重打包顶点数组
    if orig_verts > COMPACT_MIN_VERTICES {
        let model_height = compute_model_height(&model.vertices);
        let locked = build_locked_vertices(&model.vertices, &model.indices, &model.submeshes, &morph_locked);
        let compact_profile = SimplifyProfile {
            density_floor: 150.0,
            max_geom_err_ratio: 0.0012,
            max_edge_ratio: 0.020,
            min_vert_normal_dot: NORMAL_VERT_MIN_DOT,
            protect_skin_and_silk: true,
            target_cap_ratio: 0.25,
        };
        if let Some(lod_compact) = simplify_level(
            &model.vertices,
            &model.indices,
            &model.weights,
            &model.materials,
            &model.submeshes,
            &locked,
            model_height,
            compact_profile,
        ) {
            if lod_compact.active_vertices.len() * 100 < orig_verts * 90 {
                let mut old_to_new = vec![u32::MAX; orig_verts];
                for (new_idx, &old_idx) in lod_compact.active_vertices.iter().enumerate() {
                    old_to_new[old_idx as usize] = new_idx as u32;
                }
                let remapped_indices: Vec<u32> = lod_compact
                    .indices
                    .iter()
                    .map(|&old| old_to_new[old as usize])
                    .collect();
                let compacted = CompactedBase {
                    kept_old_vertices: lod_compact.active_vertices,
                    indices: remapped_indices,
                    submeshes: lod_compact.submeshes,
                };
                apply_compacted_base(model, compacted.clone());
                compacted_for_cache = Some(compacted);
            }
        }
    }

    // 2. 在（压缩后的）基础网格上，若顶点数仍 > 15,000，构建 LOD1 / LOD2
    let lods = if model.vertices.len() > LOD_MIN_VERTICES {
        build_lod_levels_from_base(
            &model.vertices,
            &model.indices,
            &model.weights,
            &model.materials,
            &model.submeshes,
            &model.morph_manager,
        )
    } else {
        Vec::new()
    };

    if compacted_for_cache.is_some() || !lods.is_empty() {
        log::info!(
            "LOD 构建完成 ({:.1} ms): 原 {}v/{}t -> 基础 {}v/{}t | LOD1 {}t | LOD2 {}t",
            started.elapsed().as_secs_f64() * 1000.0,
            orig_verts,
            orig_tris,
            model.vertices.len(),
            model.indices.len() / 3,
            lods.first().map_or(0, |l| l.indices.len() / 3),
            lods.get(1).map_or(0, |l| l.indices.len() / 3),
        );
        if let Some(cache_dir) = current_lod_cache_dir() {
            let _ = save_cached_bundle(&cache_dir, cache_key, compacted_for_cache.as_ref(), &lods);
        }
    }

    model.lod_meshes = lods;
}

fn apply_compacted_base(model: &mut MmdModel, compacted: CompactedBase) {
    let old_len = model.vertices.len();
    let new_len = compacted.kept_old_vertices.len();
    let mut old_to_new = vec![u32::MAX; old_len];

    let mut new_vertices = Vec::with_capacity(new_len);
    let mut new_weights = Vec::with_capacity(new_len);
    let mut new_edge_scales = Vec::with_capacity(new_len);
    let mut new_pos = Vec::with_capacity(new_len);
    let mut new_nor = Vec::with_capacity(new_len);
    let mut new_uv = Vec::with_capacity(new_len);

    for (new_idx, &old_idx) in compacted.kept_old_vertices.iter().enumerate() {
        let oi = old_idx as usize;
        old_to_new[oi] = new_idx as u32;
        let v = &model.vertices[oi];
        new_vertices.push(v.clone());
        new_weights.push(model.weights[oi].clone());
        new_edge_scales.push(model.edge_scales.get(oi).copied().unwrap_or(v.edge_scale));
        new_pos.push(v.position);
        new_nor.push(v.normal);
        new_uv.push(v.uv);
    }

    model.vertices = new_vertices;
    model.weights = new_weights;
    model.edge_scales = new_edge_scales;
    model.indices = compacted.indices;
    model.submeshes = compacted.submeshes;
    model.update_positions = new_pos;
    model.update_normals = new_nor;
    model.update_uvs = new_uv;
    model.update_positions_raw.clear();
    model.update_normals_raw.clear();
    model.update_uvs_raw.clear();
    model.morph_manager.remap_vertex_indices(&old_to_new, new_len);
}

fn build_lod_levels_from_base(
    vertices: &[RuntimeVertex],
    indices: &[u32],
    weights: &[VertexWeight],
    materials: &[MmdMaterial],
    submeshes: &[SubMesh],
    morph_manager: &MorphManager,
) -> Vec<LodMesh> {
    if vertices.len() <= LOD_MIN_VERTICES || indices.len() < 12 || submeshes.is_empty() {
        return Vec::new();
    }

    let model_height = compute_model_height(vertices);
    let morph_locked = collect_morph_locked_vertices(vertices.len(), morph_manager);
    let locked = build_locked_vertices(vertices, indices, submeshes, &morph_locked);

    let mut result = Vec::with_capacity(2);
    let base_tris = indices.len() / 3;

    let lod1_profile = SimplifyProfile {
        density_floor: 65.0,
        max_geom_err_ratio: 0.0035,
        max_edge_ratio: 0.040,
        min_vert_normal_dot: 0.50,
        protect_skin_and_silk: true,
        target_cap_ratio: 0.45,
    };

    if let Some(lod1) = simplify_level(
        vertices,
        indices,
        weights,
        materials,
        submeshes,
        &locked,
        model_height,
        lod1_profile,
    ) {
        let lod1_tris = lod1.indices.len() / 3;
        if lod1_tris > 0 && lod1_tris * 100 < base_tris * 92 {
            let lod2_profile = SimplifyProfile {
                density_floor: 30.0,
                max_geom_err_ratio: 0.0070,
                max_edge_ratio: 0.065,
                min_vert_normal_dot: 0.35,
                protect_skin_and_silk: false,
                target_cap_ratio: 0.45,
            };
            let lod2_opt = simplify_level(
                vertices,
                &lod1.indices,
                weights,
                materials,
                &lod1.submeshes,
                &locked,
                model_height,
                lod2_profile,
            )
            .filter(|lod2| {
                let t2 = lod2.indices.len() / 3;
                t2 > 0 && t2 * 100 < lod1_tris * 92
            });

            result.push(lod1);
            if let Some(lod2) = lod2_opt {
                result.push(lod2);
            }
        }
    }

    result
}

fn compute_model_height(vertices: &[RuntimeVertex]) -> f64 {
    let mut min_y = f32::MAX;
    let mut max_y = f32::MIN;
    for v in vertices {
        min_y = min_y.min(v.position.y);
        max_y = max_y.max(v.position.y);
    }
    ((max_y - min_y).abs() as f64).max(1.0)
}

fn collect_morph_locked_vertices(vertex_count: usize, morph_manager: &MorphManager) -> Vec<bool> {
    let mut locked = vec![false; vertex_count];
    for i in 0..morph_manager.morph_count() {
        let Some(morph) = morph_manager.get_morph(i) else {
            continue;
        };
        match morph.morph_type {
            MorphType::Vertex => {
                for off in &morph.vertex_offsets {
                    let vid = off.vertex_index as usize;
                    if vid < vertex_count {
                        locked[vid] = true;
                    }
                }
            }
            MorphType::Uv
            | MorphType::AdditionalUv1
            | MorphType::AdditionalUv2
            | MorphType::AdditionalUv3
            | MorphType::AdditionalUv4 => {
                for off in &morph.uv_offsets {
                    let vid = off.vertex_index as usize;
                    if vid < vertex_count {
                        locked[vid] = true;
                    }
                }
            }
            _ => {}
        }
    }
    locked
}

/// 锁死：Morph 顶点 + 跨材质空间接缝 + UV 接缝。
fn build_locked_vertices(
    vertices: &[RuntimeVertex],
    indices: &[u32],
    submeshes: &[SubMesh],
    morph_locked: &[bool],
) -> Vec<bool> {
    let mut locked = morph_locked.to_vec();
    let mut pos_state: HashMap<(i64, i64, i64), (i32, [f32; 2], bool)> =
        HashMap::with_capacity(vertices.len());

    for sub in submeshes {
        let start = sub.begin_index as usize;
        let end = (start + sub.index_count as usize).min(indices.len());
        let mat_id = sub.material_id;
        for &vid in &indices[start..end] {
            let Some(v) = vertices.get(vid as usize) else {
                continue;
            };
            let key = quantize_pos(v.position);
            let uv = [v.uv.x, v.uv.y];
            pos_state
                .entry(key)
                .and_modify(|(m, first_uv, seam)| {
                    if *m != mat_id {
                        *seam = true;
                    }
                    let du = uv[0] - first_uv[0];
                    let dv = uv[1] - first_uv[1];
                    if du * du + dv * dv > 1e-4 {
                        *seam = true;
                    }
                })
                .or_insert((mat_id, uv, false));
        }
    }

    for (vid, v) in vertices.iter().enumerate() {
        if pos_state
            .get(&quantize_pos(v.position))
            .is_some_and(|&(_, _, seam)| seam)
        {
            locked[vid] = true;
        }
    }
    locked
}

#[inline]
fn quantize_pos(p: Vec3) -> (i64, i64, i64) {
    (
        (p.x * 10_000.0).round() as i64,
        (p.y * 10_000.0).round() as i64,
        (p.z * 10_000.0).round() as i64,
    )
}

fn is_protected_material_name(name: &str, protect_skin_and_silk: bool) -> bool {
    let lower = name.to_ascii_lowercase();
    const FACIAL_KEYWORDS: &[&str] = &[
        "face", "eye", "iris", "lash", "brow", "mouth", "lip", "tooth", "teeth", "tongue",
        "眉", "目", "瞳", "まつ", "顔", "口", "歯", "舌", "白目", "瞳孔",
    ];
    if FACIAL_KEYWORDS.iter().any(|kw| lower.contains(kw)) {
        return true;
    }
    if protect_skin_and_silk {
        const BODY_KEYWORDS: &[&str] = &["skin", "silk", "肌", "素体"];
        return BODY_KEYWORDS.iter().any(|kw| lower.contains(kw));
    }
    false
}

fn simplify_level(
    vertices: &[RuntimeVertex],
    indices: &[u32],
    weights: &[VertexWeight],
    materials: &[MmdMaterial],
    submeshes: &[SubMesh],
    locked: &[bool],
    model_height: f64,
    profile: SimplifyProfile,
) -> Option<LodMesh> {
    if submeshes.is_empty() {
        return None;
    }

    let max_geom_err = profile.max_geom_err_ratio * model_height;
    let max_edge_len_sq = (profile.max_edge_ratio * model_height).powi(2);

    let jobs: Vec<SubMeshInput<'_>> = submeshes
        .iter()
        .enumerate()
        .map(|(idx, sub)| {
            let start = sub.begin_index as usize;
            let end = (start + sub.index_count as usize).min(indices.len());
            let slice = &indices[start..end];
            let tris = slice.len() / 3;
            let mat_name = usize::try_from(sub.material_id)
                .ok()
                .and_then(|id| materials.get(id))
                .map(|m| m.name.as_str())
                .unwrap_or("");

            let target_tris = if tris < SMALL_SUBMESH_TRIS
                || is_protected_material_name(mat_name, profile.protect_skin_and_silk)
            {
                tris
            } else {
                let area = compute_submesh_area(vertices, slice);
                let floor_tris = (area * profile.density_floor).ceil() as usize;
                let cap_tris = ((tris as f64 * profile.target_cap_ratio).ceil() as usize)
                    .max(floor_tris);
                cap_tris.min(tris)
            };

            SubMeshInput {
                submesh_index: idx,
                material_id: sub.material_id,
                indices: slice,
                target_tris,
            }
        })
        .collect();

    let mut simplified_parts: Vec<(usize, i32, Vec<u32>)> = jobs
        .par_iter()
        .map(|job| {
            let out_indices = simplify_submesh(
                vertices,
                weights,
                locked,
                job.indices,
                job.target_tris,
                max_geom_err,
                max_edge_len_sq,
                profile.min_vert_normal_dot,
            );
            let cached_indices = optimize_vertex_cache_fifo(&out_indices);
            (job.submesh_index, job.material_id, cached_indices)
        })
        .collect();
    simplified_parts.sort_by_key(|(idx, _, _)| *idx);

    let total_indices: usize = simplified_parts.iter().map(|(_, _, idx)| idx.len()).sum();
    let mut out_indices = Vec::with_capacity(total_indices);
    let mut out_submeshes = Vec::with_capacity(simplified_parts.len());
    let mut vertex_used = vec![false; vertices.len()];

    for (_, material_id, part_indices) in simplified_parts {
        let begin = out_indices.len() as u32;
        let count = part_indices.len() as u32;
        for &vid in &part_indices {
            if let Some(flag) = vertex_used.get_mut(vid as usize) {
                *flag = true;
            }
        }
        out_indices.extend_from_slice(&part_indices);
        out_submeshes.push(SubMesh::new(begin, count, material_id));
    }

    let mut active_vertices = Vec::new();
    for (vid, &used) in vertex_used.iter().enumerate() {
        if used {
            active_vertices.push(vid as u32);
        }
    }

    Some(LodMesh {
        indices: out_indices,
        submeshes: out_submeshes,
        active_vertices,
    })
}

fn compute_submesh_area(vertices: &[RuntimeVertex], slice: &[u32]) -> f64 {
    let mut area = 0.0f64;
    for tri in slice.chunks_exact(3) {
        let pa = vertices[tri[0] as usize].position;
        let pb = vertices[tri[1] as usize].position;
        let pc = vertices[tri[2] as usize].position;
        area += 0.5 * (pb - pa).cross(pc - pa).length() as f64;
    }
    area.max(1e-4)
}

#[allow(clippy::too_many_arguments)]
fn simplify_submesh(
    vertices: &[RuntimeVertex],
    weights: &[VertexWeight],
    locked: &[bool],
    sub_indices: &[u32],
    target_tris: usize,
    max_geom_err: f64,
    max_edge_len_sq: f64,
    min_vert_normal_dot: f32,
) -> Vec<u32> {
    let tri_count = sub_indices.len() / 3;
    if tri_count <= target_tris || tri_count < 4 {
        return sub_indices.to_vec();
    }

    let mut global_verts: Vec<u32> = Vec::with_capacity(tri_count * 2);
    let mut global_to_local: HashMap<u32, u32> = HashMap::with_capacity(tri_count * 2);
    let mut tri_verts: Vec<[u32; 3]> = Vec::with_capacity(tri_count);

    for tri in sub_indices.chunks_exact(3) {
        let a = tri[0];
        let b = tri[1];
        let c = tri[2];
        if a == b || b == c || a == c {
            continue;
        }
        let la = *global_to_local.entry(a).or_insert_with(|| {
            let id = global_verts.len() as u32;
            global_verts.push(a);
            id
        });
        let lb = *global_to_local.entry(b).or_insert_with(|| {
            let id = global_verts.len() as u32;
            global_verts.push(b);
            id
        });
        let lc = *global_to_local.entry(c).or_insert_with(|| {
            let id = global_verts.len() as u32;
            global_verts.push(c);
            id
        });
        tri_verts.push([la, lb, lc]);
    }

    let nv = global_verts.len();
    let nt = tri_verts.len();
    if nt <= target_tris || nv < 4 {
        return sub_indices.to_vec();
    }

    let mut tri_alive = vec![true; nt];
    let mut vert_tris: Vec<Vec<u32>> = vec![Vec::new(); nv];
    let mut quadrics = vec![Quadric::default(); nv];
    let mut edge_counts: HashMap<(u32, u32), u32> = HashMap::with_capacity(nt * 2);

    for (ti, &[a, b, c]) in tri_verts.iter().enumerate() {
        vert_tris[a as usize].push(ti as u32);
        vert_tris[b as usize].push(ti as u32);
        vert_tris[c as usize].push(ti as u32);

        let pa = vertices[global_verts[a as usize] as usize].position;
        let pb = vertices[global_verts[b as usize] as usize].position;
        let pc = vertices[global_verts[c as usize] as usize].position;

        let cross = (pb - pa).cross(pc - pa);
        let area2 = cross.length();
        if area2 > 1e-12 {
            let n = cross / area2;
            let d = -n.dot(pa);
            let mut q = Quadric::from_plane(n.x as f64, n.y as f64, n.z as f64, d as f64);
            q.scale((area2 as f64) * 0.5);
            quadrics[a as usize].add_assign(&q);
            quadrics[b as usize].add_assign(&q);
            quadrics[c as usize].add_assign(&q);
        }

        for &(e0, e1) in &[(a, b), (b, c), (c, a)] {
            let key = if e0 < e1 { (e0, e1) } else { (e1, e0) };
            *edge_counts.entry(key).or_insert(0) += 1;
        }
    }

    let mut is_boundary = vec![false; nv];
    for &[a, b, c] in &tri_verts {
        let pa = vertices[global_verts[a as usize] as usize].position;
        let pb = vertices[global_verts[b as usize] as usize].position;
        let pc = vertices[global_verts[c as usize] as usize].position;
        let face_n = (pb - pa).cross(pc - pa);
        if face_n.length_squared() <= DEGENERATE_AREA_SQ_EPS {
            continue;
        }
        let face_n = face_n.normalize();
        for &(e0, e1) in &[(a, b), (b, c), (c, a)] {
            let key = if e0 < e1 { (e0, e1) } else { (e1, e0) };
            if edge_counts.get(&key).copied() == Some(1) {
                is_boundary[e0 as usize] = true;
                is_boundary[e1 as usize] = true;
                let p0 = vertices[global_verts[e0 as usize] as usize].position;
                let p1 = vertices[global_verts[e1 as usize] as usize].position;
                let edge_dir = p1 - p0;
                let perp = edge_dir.cross(face_n);
                if perp.length_squared() > DEGENERATE_AREA_SQ_EPS {
                    let bn = perp.normalize();
                    let bd = -bn.dot(p0);
                    let mut bq = Quadric::from_plane(bn.x as f64, bn.y as f64, bn.z as f64, bd as f64);
                    bq.scale(BOUNDARY_QEM_WEIGHT * (edge_dir.length() as f64).max(1e-4));
                    quadrics[e0 as usize].add_assign(&bq);
                    quadrics[e1 as usize].add_assign(&bq);
                }
            }
        }
    }

    let mut vert_gen = vec![0u32; nv];
    let mut heap: BinaryHeap<Reverse<EdgeCandidate>> = BinaryHeap::with_capacity(edge_counts.len() * 2);

    for &(e0, e1) in edge_counts.keys() {
        push_half_edge_if_valid(
            e0,
            e1,
            &global_verts,
            vertices,
            weights,
            locked,
            &is_boundary,
            &quadrics,
            &vert_gen,
            max_geom_err,
            max_edge_len_sq,
            min_vert_normal_dot,
            &mut heap,
        );
        push_half_edge_if_valid(
            e1,
            e0,
            &global_verts,
            vertices,
            weights,
            locked,
            &is_boundary,
            &quadrics,
            &vert_gen,
            max_geom_err,
            max_edge_len_sq,
            min_vert_normal_dot,
            &mut heap,
        );
    }

    let mut alive_tris = nt;
    let mut neighbor_scratch: Vec<u32> = Vec::with_capacity(32);

    while alive_tris > target_tris {
        let Some(Reverse(cand)) = heap.pop() else {
            break;
        };
        let u = cand.u as usize;
        let v = cand.v as usize;
        if u == v
            || vert_gen[u] != cand.gen_u
            || vert_gen[v] != cand.gen_v
            || vert_tris[u].is_empty()
            || vert_tris[v].is_empty()
        {
            continue;
        }

        if !can_collapse_safely(
            u as u32,
            v as u32,
            &global_verts,
            vertices,
            &is_boundary,
            &tri_verts,
            &tri_alive,
            &vert_tris,
        ) {
            continue;
        }

        let q_u = quadrics[u];
        quadrics[v].add_assign(&q_u);

        let u_tris = std::mem::take(&mut vert_tris[u]);
        vert_gen[u] = vert_gen[u].wrapping_add(1);
        vert_gen[v] = vert_gen[v].wrapping_add(1);

        neighbor_scratch.clear();
        for &ti in &u_tris {
            if !tri_alive[ti as usize] {
                continue;
            }
            let tri = &mut tri_verts[ti as usize];
            if tri[0] == cand.v || tri[1] == cand.v || tri[2] == cand.v {
                tri_alive[ti as usize] = false;
                alive_tris = alive_tris.saturating_sub(1);
                continue;
            }
            for slot in tri.iter_mut() {
                if *slot == cand.u {
                    *slot = cand.v;
                } else {
                    neighbor_scratch.push(*slot);
                }
            }
            vert_tris[v].push(ti);
        }

        vert_tris[v].retain(|&ti| tri_alive[ti as usize]);
        for &ti in &vert_tris[v] {
            for &nv_idx in &tri_verts[ti as usize] {
                if nv_idx != cand.v {
                    neighbor_scratch.push(nv_idx);
                }
            }
        }
        neighbor_scratch.sort_unstable();
        neighbor_scratch.dedup();

        for &nb in &neighbor_scratch {
            push_half_edge_if_valid(
                cand.v,
                nb,
                &global_verts,
                vertices,
                weights,
                locked,
                &is_boundary,
                &quadrics,
                &vert_gen,
                max_geom_err,
                max_edge_len_sq,
                min_vert_normal_dot,
                &mut heap,
            );
            push_half_edge_if_valid(
                nb,
                cand.v,
                &global_verts,
                vertices,
                weights,
                locked,
                &is_boundary,
                &quadrics,
                &vert_gen,
                max_geom_err,
                max_edge_len_sq,
                min_vert_normal_dot,
                &mut heap,
            );
        }
    }

    let mut out = Vec::with_capacity(alive_tris * 3);
    for (ti, &alive) in tri_alive.iter().enumerate() {
        if alive {
            let [a, b, c] = tri_verts[ti];
            out.push(global_verts[a as usize]);
            out.push(global_verts[b as usize]);
            out.push(global_verts[c as usize]);
        }
    }
    out
}

#[allow(clippy::too_many_arguments)]
#[inline]
fn push_half_edge_if_valid(
    u: u32,
    v: u32,
    global_verts: &[u32],
    vertices: &[RuntimeVertex],
    weights: &[VertexWeight],
    locked: &[bool],
    is_boundary: &[bool],
    quadrics: &[Quadric],
    vert_gen: &[u32],
    max_geom_err: f64,
    max_edge_len_sq: f64,
    min_vert_normal_dot: f32,
    heap: &mut BinaryHeap<Reverse<EdgeCandidate>>,
) {
    if u == v {
        return;
    }
    let gu = global_verts[u as usize] as usize;
    let gv = global_verts[v as usize] as usize;
    if locked[gu] {
        return;
    }
    if is_boundary[u as usize] && !is_boundary[v as usize] {
        return;
    }

    let vu = &vertices[gu];
    let vv = &vertices[gv];
    // 法线连续性保护（禁止跨折痕/双面壳折叠）
    if vu.normal.dot(vv.normal) < min_vert_normal_dot {
        return;
    }
    // UV 拉伸保护
    let uv_dist_sq = vu.uv.distance_squared(vv.uv);
    if uv_dist_sq > UV_MAX_EDGE_DIST_SQ {
        return;
    }
    // 边长上限
    let edge_len_sq = vu.position.distance_squared(vv.position) as f64;
    if edge_len_sq > max_edge_len_sq {
        return;
    }
    // 骨骼权重跳变保护
    let w_diff = bone_weight_diff(&weights[gu], &weights[gv]);
    if w_diff > 0.6 {
        return;
    }

    let mut combined = quadrics[u as usize];
    combined.add_assign(&quadrics[v as usize]);
    let geom_err = combined.evaluate(vv.position);
    if geom_err > max_geom_err * max_geom_err {
        return;
    }

    let mut cost = geom_err + edge_len_sq * 1e-6 + (uv_dist_sq as f64) * 1e-4;
    if w_diff > 0.35 {
        cost *= 50.0;
    }

    heap.push(Reverse(EdgeCandidate::new(
        cost,
        u,
        v,
        vert_gen[u as usize],
        vert_gen[v as usize],
    )));
}

fn bone_weight_diff(a: &VertexWeight, b: &VertexWeight) -> f32 {
    let ea = extract_weights(a);
    let eb = extract_weights(b);
    if ea[0].0 != eb[0].0 {
        return 1.0;
    }
    let mut diff = 0.0f32;
    for &(ba, wa) in &ea {
        if ba < 0 || wa <= 1e-4 {
            continue;
        }
        let wb = eb
            .iter()
            .filter(|&&(bb, _)| bb == ba)
            .map(|&(_, w)| w)
            .sum::<f32>();
        diff += (wa - wb).abs();
    }
    diff
}

#[inline]
fn extract_weights(w: &VertexWeight) -> [(i32, f32); 4] {
    match w {
        VertexWeight::Bdef1 { bone } => [(*bone, 1.0), (-1, 0.0), (-1, 0.0), (-1, 0.0)],
        VertexWeight::Bdef2 { bones, weight }
        | VertexWeight::Sdef { bones, weight, .. } => {
            [(bones[0], *weight), (bones[1], 1.0 - *weight), (-1, 0.0), (-1, 0.0)]
        }
        VertexWeight::Bdef4 { bones, weights } | VertexWeight::Qdef { bones, weights } => [
            (bones[0], weights[0]),
            (bones[1], weights[1]),
            (bones[2], weights[2]),
            (bones[3], weights[3]),
        ],
    }
}

#[allow(clippy::too_many_arguments)]
fn can_collapse_safely(
    u: u32,
    v: u32,
    global_verts: &[u32],
    vertices: &[RuntimeVertex],
    is_boundary: &[bool],
    tri_verts: &[[u32; 3]],
    tri_alive: &[bool],
    vert_tris: &[Vec<u32>],
) -> bool {
    let pv = vertices[global_verts[v as usize] as usize].position;
    let mut shared_count = 0usize;
    let mut link_u: Vec<u32> = Vec::with_capacity(16);
    let mut link_v: Vec<u32> = Vec::with_capacity(16);
    let mut surviving_tris: Vec<[u32; 3]> = Vec::with_capacity(16);

    for &ti in &vert_tris[u as usize] {
        if !tri_alive[ti as usize] {
            continue;
        }
        let [a, b, c] = tri_verts[ti as usize];
        if a == v || b == v || c == v {
            shared_count += 1;
            for &x in &[a, b, c] {
                if x != u && x != v {
                    link_u.push(x);
                }
            }
            continue;
        }
        for &x in &[a, b, c] {
            if x != u {
                link_u.push(x);
            }
        }

        let pa = vertices[global_verts[a as usize] as usize].position;
        let pb = vertices[global_verts[b as usize] as usize].position;
        let pc = vertices[global_verts[c as usize] as usize].position;
        let old_cross = (pb - pa).cross(pc - pa);
        let old_len_sq = old_cross.length_squared();

        let na = if a == u { pv } else { pa };
        let nb = if b == u { pv } else { pb };
        let nc = if c == u { pv } else { pc };
        let new_cross = (nb - na).cross(nc - na);
        let new_len_sq = new_cross.length_squared();

        if new_len_sq <= DEGENERATE_AREA_SQ_EPS {
            return false;
        }
        if old_len_sq > DEGENERATE_AREA_SQ_EPS {
            let dot = old_cross.dot(new_cross) / (old_len_sq * new_len_sq).sqrt();
            if dot < NORMAL_FLIP_MIN_DOT {
                return false;
            }
        }

        let mut mapped = [if a == u { v } else { a }, if b == u { v } else { b }, if c == u { v } else { c }];
        mapped.sort_unstable();
        surviving_tris.push(mapped);
    }

    if shared_count == 0 || shared_count > 2 || surviving_tris.is_empty() {
        return false;
    }
    // 禁止把两条独立边界捏合在一起（如薄丝带/发片/袖口两侧）
    if is_boundary[u as usize] && is_boundary[v as usize] && shared_count != 1 {
        return false;
    }

    let mut v_existing: Vec<[u32; 3]> = Vec::with_capacity(16);
    for &ti in &vert_tris[v as usize] {
        if !tri_alive[ti as usize] {
            continue;
        }
        let mut tv = tri_verts[ti as usize];
        for &x in &tv {
            if x != u && x != v {
                link_v.push(x);
            }
        }
        if tv[0] != u && tv[1] != u && tv[2] != u {
            tv.sort_unstable();
            v_existing.push(tv);
        }
    }

    // 拓扑 Link Condition: |link(u) ∩ link(v)| 必须严格等于共享边关联三角形数
    link_u.sort_unstable();
    link_u.dedup();
    link_v.sort_unstable();
    link_v.dedup();
    let mut common = 0usize;
    for &x in &link_u {
        if link_v.binary_search(&x).is_ok() {
            common += 1;
        }
    }
    if common != shared_count {
        return false;
    }

    // 防止产生重复三角形
    for tri in &surviving_tris {
        if v_existing.contains(tri) {
            return false;
        }
    }

    true
}

/// 轻量 32 槽 FIFO 顶点缓存重排（无需额外依赖）。
pub(crate) fn optimize_vertex_cache_fifo(indices: &[u32]) -> Vec<u32> {
    let tri_count = indices.len() / 3;
    if tri_count < 8 {
        return indices.to_vec();
    }

    let mut vert_map: HashMap<u32, u32> = HashMap::with_capacity(tri_count);
    let mut local_tris: Vec<[u32; 3]> = Vec::with_capacity(tri_count);
    for tri in indices.chunks_exact(3) {
        let mut lt = [0u32; 3];
        for (i, &g) in tri.iter().enumerate() {
            let next_id = vert_map.len() as u32;
            lt[i] = *vert_map.entry(g).or_insert(next_id);
        }
        local_tris.push(lt);
    }

    let nv = vert_map.len();
    let mut adj: Vec<Vec<u32>> = vec![Vec::new(); nv];
    for (ti, &[a, b, c]) in local_tris.iter().enumerate() {
        adj[a as usize].push(ti as u32);
        adj[b as usize].push(ti as u32);
        adj[c as usize].push(ti as u32);
    }

    let mut emitted = vec![false; tri_count];
    let mut cache_stamp = vec![0u32; nv];
    let mut fifo = [0u32; FIFO_CACHE_SIZE];
    let mut fifo_head = 0usize;
    let mut stamp = 1u32;
    let mut out = Vec::with_capacity(indices.len());
    let mut next_unemitted = 0usize;

    let mut cursor_tri = 0usize;
    loop {
        if emitted[cursor_tri] {
            while next_unemitted < tri_count && emitted[next_unemitted] {
                next_unemitted += 1;
            }
            if next_unemitted >= tri_count {
                break;
            }
            cursor_tri = next_unemitted;
        }

        emitted[cursor_tri] = true;
        let orig_base = cursor_tri * 3;
        out.push(indices[orig_base]);
        out.push(indices[orig_base + 1]);
        out.push(indices[orig_base + 2]);

        let tri = local_tris[cursor_tri];
        for &lv in &tri {
            let old_stamp = cache_stamp[lv as usize];
            if old_stamp == 0 || stamp.saturating_sub(old_stamp) >= FIFO_CACHE_SIZE as u32 {
                fifo[fifo_head] = lv;
                fifo_head = (fifo_head + 1) % FIFO_CACHE_SIZE;
                stamp = stamp.wrapping_add(1).max(1);
                cache_stamp[lv as usize] = stamp;
            }
        }

        let mut best_tri = None;
        let mut best_hits = -1i32;
        for &lv in &tri {
            for &cand in &adj[lv as usize] {
                if emitted[cand as usize] {
                    continue;
                }
                let ct = local_tris[cand as usize];
                let mut hits = 0i32;
                for &cv in &ct {
                    let s = cache_stamp[cv as usize];
                    if s != 0 && stamp.saturating_sub(s) < FIFO_CACHE_SIZE as u32 {
                        hits += 1;
                    }
                }
                if hits > best_hits {
                    best_hits = hits;
                    best_tri = Some(cand as usize);
                }
            }
        }
        if let Some(next_t) = best_tri {
            cursor_tri = next_t;
        }
    }

    out
}

fn compute_model_hash(
    vertices: &[RuntimeVertex],
    indices: &[u32],
    submeshes: &[SubMesh],
    morph_locked: &[bool],
) -> (u64, u64) {
    let mut h1 = 0xcbf29ce484222325u64;
    let mut h2 = 0x9e3779b97f4a7c15u64;
    let mut mix = |val: u64| {
        h1 ^= val;
        h1 = h1.wrapping_mul(0x100000001b3);
        h2 = h2.wrapping_add(val ^ 0x517cc1b727220a95).rotate_left(13);
        h2 = h2.wrapping_mul(0x94d049bb133111eb);
    };

    mix(vertices.len() as u64);
    mix(indices.len() as u64);
    mix(submeshes.len() as u64);

    for v in vertices {
        mix(v.position.x.to_bits() as u64);
        mix(v.position.y.to_bits() as u64);
        mix(v.position.z.to_bits() as u64);
    }
    for &idx in indices {
        mix(idx as u64);
    }
    for s in submeshes {
        mix(s.begin_index as u64);
        mix(s.index_count as u64);
        mix(s.material_id as u64);
    }
    for (i, &locked) in morph_locked.iter().enumerate() {
        if locked {
            mix(i as u64);
        }
    }
    (h1, h2)
}

fn cache_file_path(dir: &Path, key: (u64, u64)) -> PathBuf {
    dir.join(format!("{:016x}{:016x}.mmlod", key.0, key.1))
}

fn try_load_cached_bundle(
    dir: &Path,
    key: (u64, u64),
    orig_vertex_count: usize,
    submesh_count: usize,
) -> Option<(Option<CompactedBase>, Vec<LodMesh>)> {
    let path = cache_file_path(dir, key);
    let file = fs::File::open(&path).ok()?;
    let mut reader = BufReader::new(file);
    match read_cached_bundle(&mut reader, key, orig_vertex_count, submesh_count) {
        Some(bundle) => Some(bundle),
        None => {
            let _ = fs::remove_file(&path);
            None
        }
    }
}

fn read_u32<R: Read>(r: &mut R) -> Option<u32> {
    let mut b = [0u8; 4];
    r.read_exact(&mut b).ok()?;
    Some(u32::from_le_bytes(b))
}

fn read_u64<R: Read>(r: &mut R) -> Option<u64> {
    let mut b = [0u8; 8];
    r.read_exact(&mut b).ok()?;
    Some(u64::from_le_bytes(b))
}

fn read_submeshes<R: Read>(r: &mut R, expected_submesh_count: usize, idx_len: usize) -> Option<Vec<SubMesh>> {
    let sub_len = read_u32(r)? as usize;
    if sub_len != expected_submesh_count {
        return None;
    }
    let mut submeshes = Vec::with_capacity(sub_len);
    let mut sum_count = 0usize;
    for _ in 0..sub_len {
        let begin = read_u32(r)?;
        let count = read_u32(r)?;
        let mat_id = read_u32(r)? as i32;
        if begin as usize != sum_count || (begin as usize + count as usize) > idx_len {
            return None;
        }
        sum_count += count as usize;
        submeshes.push(SubMesh::new(begin, count, mat_id));
    }
    if sum_count != idx_len {
        return None;
    }
    Some(submeshes)
}

fn read_sorted_u32_vec<R: Read>(r: &mut R, max_exclusive: usize) -> Option<Vec<u32>> {
    let len = read_u32(r)? as usize;
    if len > max_exclusive {
        return None;
    }
    let mut out = Vec::with_capacity(len);
    let mut prev = None;
    for _ in 0..len {
        let v = read_u32(r)?;
        if v as usize >= max_exclusive {
            return None;
        }
        if let Some(p) = prev {
            if v <= p {
                return None;
            }
        }
        prev = Some(v);
        out.push(v);
    }
    Some(out)
}

fn read_cached_bundle<R: Read>(
    r: &mut R,
    key: (u64, u64),
    orig_vertex_count: usize,
    expected_submesh_count: usize,
) -> Option<(Option<CompactedBase>, Vec<LodMesh>)> {
    let mut magic = [0u8; 8];
    r.read_exact(&mut magic).ok()?;
    if &magic != LOD_CACHE_MAGIC {
        return None;
    }
    if read_u64(r)? != key.0 || read_u64(r)? != key.1 {
        return None;
    }

    let has_compacted = read_u32(r)? != 0;
    let mut base_vertex_count = orig_vertex_count;
    let compacted = if has_compacted {
        let kept_old_vertices = read_sorted_u32_vec(r, orig_vertex_count)?;
        if kept_old_vertices.is_empty() {
            return None;
        }
        base_vertex_count = kept_old_vertices.len();
        let idx_len = read_u32(r)? as usize;
        if idx_len == 0 || idx_len % 3 != 0 || idx_len > 20_000_000 {
            return None;
        }
        let mut indices = Vec::with_capacity(idx_len);
        for _ in 0..idx_len {
            let idx = read_u32(r)?;
            if idx as usize >= base_vertex_count {
                return None;
            }
            indices.push(idx);
        }
        let submeshes = read_submeshes(r, expected_submesh_count, idx_len)?;
        Some(CompactedBase {
            kept_old_vertices,
            indices,
            submeshes,
        })
    } else {
        None
    };

    let level_count = read_u32(r)? as usize;
    if level_count > 4 {
        return None;
    }
    let mut lods = Vec::with_capacity(level_count);
    for _ in 0..level_count {
        let idx_len = read_u32(r)? as usize;
        if idx_len == 0 || idx_len % 3 != 0 || idx_len > 20_000_000 {
            return None;
        }
        let mut indices = Vec::with_capacity(idx_len);
        for _ in 0..idx_len {
            let idx = read_u32(r)?;
            if idx as usize >= base_vertex_count {
                return None;
            }
            indices.push(idx);
        }
        let submeshes = read_submeshes(r, expected_submesh_count, idx_len)?;
        let active_vertices = read_sorted_u32_vec(r, base_vertex_count)?;
        lods.push(LodMesh {
            indices,
            submeshes,
            active_vertices,
        });
    }
    Some((compacted, lods))
}

fn save_cached_bundle(
    dir: &Path,
    key: (u64, u64),
    compacted: Option<&CompactedBase>,
    lods: &[LodMesh],
) -> std::io::Result<()> {
    fs::create_dir_all(dir)?;
    let path = cache_file_path(dir, key);
    let tmp = path.with_extension("mmlod.tmp");
    {
        let file = fs::File::create(&tmp)?;
        let mut w = BufWriter::new(file);
        w.write_all(LOD_CACHE_MAGIC)?;
        w.write_all(&key.0.to_le_bytes())?;
        w.write_all(&key.1.to_le_bytes())?;
        w.write_all(&(if compacted.is_some() { 1u32 } else { 0u32 }).to_le_bytes())?;
        if let Some(c) = compacted {
            w.write_all(&(c.kept_old_vertices.len() as u32).to_le_bytes())?;
            for &v in &c.kept_old_vertices {
                w.write_all(&v.to_le_bytes())?;
            }
            w.write_all(&(c.indices.len() as u32).to_le_bytes())?;
            for &idx in &c.indices {
                w.write_all(&idx.to_le_bytes())?;
            }
            w.write_all(&(c.submeshes.len() as u32).to_le_bytes())?;
            for sub in &c.submeshes {
                w.write_all(&sub.begin_index.to_le_bytes())?;
                w.write_all(&sub.index_count.to_le_bytes())?;
                w.write_all(&(sub.material_id as u32).to_le_bytes())?;
            }
        }
        w.write_all(&(lods.len() as u32).to_le_bytes())?;
        for lod in lods {
            w.write_all(&(lod.indices.len() as u32).to_le_bytes())?;
            for &idx in &lod.indices {
                w.write_all(&idx.to_le_bytes())?;
            }
            w.write_all(&(lod.submeshes.len() as u32).to_le_bytes())?;
            for sub in &lod.submeshes {
                w.write_all(&sub.begin_index.to_le_bytes())?;
                w.write_all(&sub.index_count.to_le_bytes())?;
                w.write_all(&(sub.material_id as u32).to_le_bytes())?;
            }
            w.write_all(&(lod.active_vertices.len() as u32).to_le_bytes())?;
            for &v in &lod.active_vertices {
                w.write_all(&v.to_le_bytes())?;
            }
        }
        w.flush()?;
    }
    if path.exists() {
        let _ = fs::remove_file(&path);
    }
    fs::rename(tmp, path)?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::morph::{Morph, UvMorphOffset, VertexMorphOffset};
    use glam::Vec2;

    fn make_grid_mesh(
        nx: usize,
        ny: usize,
        mat_id: i32,
        offset_x: f32,
        step: f32,
    ) -> (Vec<RuntimeVertex>, Vec<u32>, Vec<VertexWeight>, SubMesh) {
        let mut verts = Vec::with_capacity((nx + 1) * (ny + 1));
        for y in 0..=ny {
            for x in 0..=nx {
                verts.push(RuntimeVertex {
                    position: Vec3::new(offset_x + x as f32 * step, y as f32 * step, 0.0),
                    normal: Vec3::Z,
                    uv: Vec2::new(x as f32 / nx as f32, y as f32 / ny as f32),
                    edge_scale: 1.0,
                });
            }
        }
        let mut indices = Vec::with_capacity(nx * ny * 6);
        for y in 0..ny {
            for x in 0..nx {
                let i0 = (y * (nx + 1) + x) as u32;
                let i1 = i0 + 1;
                let i2 = i0 + (nx + 1) as u32;
                let i3 = i2 + 1;
                indices.extend_from_slice(&[i0, i1, i2, i1, i3, i2]);
            }
        }
        let weights = vec![VertexWeight::Bdef1 { bone: 0 }; verts.len()];
        let sub = SubMesh::new(0, indices.len() as u32, mat_id);
        (verts, indices, weights, sub)
    }

    fn count_non_manifold_edges(indices: &[u32]) -> usize {
        let mut counts: HashMap<(u32, u32), u32> = HashMap::new();
        for tri in indices.chunks_exact(3) {
            for &(a, b) in &[(tri[0], tri[1]), (tri[1], tri[2]), (tri[2], tri[0])] {
                let key = if a < b { (a, b) } else { (b, a) };
                *counts.entry(key).or_insert(0) += 1;
            }
        }
        counts.values().filter(|&&c| c > 2).count()
    }

    fn count_degenerate_tris(vertices: &[RuntimeVertex], indices: &[u32]) -> usize {
        indices
            .chunks_exact(3)
            .filter(|tri| {
                let a = tri[0];
                let b = tri[1];
                let c = tri[2];
                if a == b || b == c || a == c {
                    return true;
                }
                let pa = vertices[a as usize].position;
                let pb = vertices[b as usize].position;
                let pc = vertices[c as usize].position;
                (pb - pa).cross(pc - pa).length_squared() <= DEGENERATE_AREA_SQ_EPS
            })
            .count()
    }

    #[test]
    fn skips_models_at_or_below_15000_vertices() {
        let (verts, indices, weights, sub) = make_grid_mesh(120, 120, 0, 0.0, 0.05);
        assert!(verts.len() <= LOD_MIN_VERTICES);
        let mut model = MmdModel::new();
        model.vertices = verts;
        model.indices = indices;
        model.weights = weights;
        model.submeshes = vec![sub];
        model.materials = vec![MmdMaterial::default()];
        prepare_model_lods(&mut model);
        assert_eq!(model.lod_level_count(), 1);
    }

    #[test]
    fn enables_lod_above_15000_vertices_without_non_manifold_or_degenerates() {
        // 130x130 顶点 = 17,161 (> 15,000), 高密度小网格
        let (verts, indices, weights, sub) = make_grid_mesh(130, 130, 0, 0.0, 0.01);
        assert!(verts.len() > LOD_MIN_VERTICES && verts.len() < COMPACT_MIN_VERTICES);
        let mut mat = MmdMaterial::default();
        mat.name = "Hair".to_string();

        let mut model = MmdModel::new();
        model.vertices = verts;
        model.indices = indices;
        model.weights = weights;
        model.submeshes = vec![sub];
        model.materials = vec![mat];
        model.morph_manager.set_vertex_count(model.vertices.len());

        let mut vm = Morph::new("Pin".to_string(), MorphType::Vertex);
        let pinned_v = 65 * 131 + 65;
        vm.vertex_offsets.push(VertexMorphOffset {
            vertex_index: pinned_v as u32,
            offset: Vec3::new(0.0, 0.05, 0.0),
        });
        model.morph_manager.add_morph(vm);

        let mut uvm = Morph::new("UvPin".to_string(), MorphType::Uv);
        let pinned_uv = 40 * 131 + 40;
        uvm.uv_offsets.push(UvMorphOffset {
            vertex_index: pinned_uv as u32,
            offset: glam::Vec4::new(0.05, 0.0, 0.0, 0.0),
        });
        model.morph_manager.add_morph(uvm);

        prepare_model_lods(&mut model);
        assert!(model.lod_level_count() >= 2, "expected LOD1 above 15,000 verts");
        for lvl in 1..model.lod_level_count() {
            let idx = model.lod_indices(lvl);
            assert_eq!(count_non_manifold_edges(idx), 0);
            assert_eq!(count_degenerate_tris(&model.vertices, idx), 0);
            let act = model.lod_active_vertices(lvl);
            assert!(act.binary_search(&(pinned_v as u32)).is_ok());
            assert!(act.binary_search(&(pinned_uv as u32)).is_ok());
        }
    }

    #[test]
    fn link_condition_prevents_thin_tube_pinch() {
        // 细长薄带（2 行 x 4000 列 = 8002 顶点，但构造为 >15k 顶点的 3 行 x 5500 列 = 16,503 顶点）
        let (verts, indices, weights, sub) = make_grid_mesh(5500, 2, 0, 0.0, 0.005);
        let mut mat = MmdMaterial::default();
        mat.name = "Hair".to_string();
        let lod = build_lod_levels_from_base(&verts, &indices, &weights, &[mat], &[sub], &MorphManager::new());
        for l in &lod {
            assert_eq!(count_non_manifold_edges(&l.indices), 0);
            assert_eq!(count_degenerate_tris(&verts, &l.indices), 0);
        }
    }

    #[test]
    fn disk_cache_roundtrip_and_rejects_old_v1_magic() {
        let tmp_dir = std::env::temp_dir().join(format!("mmd_lod_v2_test_{}", std::process::id()));
        let _ = fs::remove_dir_all(&tmp_dir);
        fs::create_dir_all(&tmp_dir).unwrap();

        let key = (0x1234_5678_9abc_def0, 0x0fed_cba9_8765_4321);
        let compacted = CompactedBase {
            kept_old_vertices: vec![0, 2, 4, 6],
            indices: vec![0, 1, 2, 2, 1, 3],
            submeshes: vec![SubMesh::new(0, 6, 0)],
        };
        let lods = vec![LodMesh {
            indices: vec![0, 1, 2],
            submeshes: vec![SubMesh::new(0, 3, 0)],
            active_vertices: vec![0, 1, 2],
        }];
        save_cached_bundle(&tmp_dir, key, Some(&compacted), &lods).unwrap();
        let (loaded_c, loaded_lods) =
            try_load_cached_bundle(&tmp_dir, key, 10, 1).expect("v2 cache should load");
        assert_eq!(loaded_c.unwrap().kept_old_vertices, vec![0, 2, 4, 6]);
        assert_eq!(loaded_lods.len(), 1);

        // 旧 MMLOD001 魔数文件应被自动淘汰
        let path = cache_file_path(&tmp_dir, key);
        let mut bytes = fs::read(&path).unwrap();
        bytes[..8].copy_from_slice(b"MMLOD001");
        fs::write(&path, bytes).unwrap();
        assert!(try_load_cached_bundle(&tmp_dir, key, 10, 1).is_none());
        assert!(!path.exists());

        let _ = fs::remove_dir_all(&tmp_dir);
    }

    #[test]
    fn zhixuan_real_model_quality_and_compaction_verification() {
        let model_path = Path::new(
            r"C:\Users\JuziD\Documents\ChatGPT\blenderAI\ZhiXuan_Anime\MMD01\ZhiXuan\ZhiXuan.pmx",
        );
        if !model_path.exists() {
            return;
        }
        let started = Instant::now();
        let mut model = crate::model::load_pmx(model_path).expect("load ZhiXuan.pmx");
        let load_ms = started.elapsed().as_secs_f64() * 1000.0;

        let base_verts = model.vertex_count();
        let base_tris = model.index_count() / 3;
        let lod1_tris = model.lod_index_count(1) / 3;
        let lod2_tris = model.lod_index_count(2) / 3;

        let skin_started = Instant::now();
        model.update();
        let skin_ms = skin_started.elapsed().as_secs_f64() * 1000.0;

        println!(
            "ZhiXuan.pmx load+compact+LOD={:.1}ms | CPU update()={:.2}ms | Base={}v/{}t | LOD1={}t | LOD2={}t",
            load_ms, skin_ms, base_verts, base_tris, lod1_tris, lod2_tris
        );

        assert!(base_verts <= 85_000, "compacted verts too high: {base_verts}");
        assert!(base_tris <= 145_000, "compacted tris too high: {base_tris}");
        assert!(model.lod_level_count() >= 2);
        // 原始 ZhiXuan.pmx 在未简化的微细装饰材质中自带 381 个极小面积三角；压缩过程不得新增任何退化面
        assert!(
            count_degenerate_tris(&model.vertices, &model.indices) <= 381,
            "compaction introduced new degenerate triangles"
        );

        // 校验关键低密度与面部材质（Face=0, Skin=1, Iris=2, Lashes=3, Brow=4, SilkL=32, SilkR=33）保留 >= 95%
        let expected_min_tris = [(0, 12528), (1, 5410), (2, 800), (3, 2104), (4, 200), (32, 5268), (33, 5264)];
        for (mat_id, orig_t) in expected_min_tris {
            let kept = model
                .submeshes
                .iter()
                .filter(|s| s.material_id == mat_id)
                .map(|s| s.index_count as usize / 3)
                .sum::<usize>();
            assert!(
                kept * 100 >= orig_t * 95,
                "material {mat_id} shrunk too much: kept={kept} vs orig={orig_t}"
            );
        }

        // 校验所有 26 个 Morph 均无越界索引
        for i in 0..model.morph_manager.morph_count() {
            let m = model.morph_manager.get_morph(i).unwrap();
            for off in &m.vertex_offsets {
                assert!((off.vertex_index as usize) < base_verts);
            }
            for off in &m.uv_offsets {
                assert!((off.vertex_index as usize) < base_verts);
            }
        }
    }
}
