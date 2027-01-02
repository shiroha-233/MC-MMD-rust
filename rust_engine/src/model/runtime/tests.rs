use super::*;
use crate::skeleton::BoneLink;

#[test]
fn hand_matrix_should_prefer_explicit_attachment_over_dummy_and_wrist() {
    let mut model = MmdModel::new();
    add_test_bone(&mut model, "右手首", Vec3::new(1.0, 0.0, 0.0));
    add_test_bone(&mut model, "ダミー.R", Vec3::new(2.0, 0.0, 0.0));
    add_test_bone(&mut model, "Hand_Attach_R", Vec3::new(3.0, 0.0, 0.0));
    model.bone_manager.build_hierarchy();

    assert_eq!(
        model.get_right_hand_matrix().transform_point3(Vec3::ZERO),
        Vec3::new(3.0, 0.0, 0.0)
    );
}

#[test]
fn hand_matrix_should_fall_back_to_dummy_then_wrist() {
    let mut dummy_model = MmdModel::new();
    add_test_bone(&mut dummy_model, "右手首", Vec3::new(1.0, 0.0, 0.0));
    add_test_bone(&mut dummy_model, "ダミー.R", Vec3::new(2.0, 0.0, 0.0));
    dummy_model.bone_manager.build_hierarchy();

    let mut wrist_model = MmdModel::new();
    add_test_bone(&mut wrist_model, "右手首", Vec3::new(1.0, 0.0, 0.0));
    wrist_model.bone_manager.build_hierarchy();

    assert_eq!(
        dummy_model
            .get_right_hand_matrix()
            .transform_point3(Vec3::ZERO),
        Vec3::new(2.0, 0.0, 0.0)
    );
    assert_eq!(
        wrist_model
            .get_right_hand_matrix()
            .transform_point3(Vec3::ZERO),
        Vec3::new(1.0, 0.0, 0.0)
    );
}



fn add_test_bone(model: &mut MmdModel, name: &str, position: Vec3) {
    let mut bone = BoneLink::new(name.to_string());
    bone.initial_position = position;
    model.bone_manager.add_bone(bone);
}

#[test]
fn set_first_person_mode_should_restore_user_material_visibility() {
    let mut model = make_material_visibility_test_model();
    model.set_material_visible(2, false);

    model.set_first_person_mode(true);

    assert!(model.is_material_visible(0));
    assert!(!model.is_material_visible(1));
    assert!(!model.is_material_visible(2));
    assert_eq!(
        model.user_material_visibility_snapshot(),
        vec![true, true, false]
    );

    model.set_first_person_mode(false);

    assert!(model.is_material_visible(0));
    assert!(model.is_material_visible(1));
    assert!(!model.is_material_visible(2));
    assert_eq!(
        model.user_material_visibility_snapshot(),
        vec![true, true, false]
    );
}



#[test]
fn camera_anchor_should_follow_rendered_skinning_transition() {
    let mut model = make_camera_anchor_test_model(false, true, true);
    model
        .bone_manager
        .get_bone_mut(1)
        .unwrap()
        .animation_translate = Vec3::new(0.0, 0.0, -1.0);
    model
        .bone_manager
        .get_bone_mut(2)
        .unwrap()
        .animation_translate = Vec3::new(0.0, 0.0, -0.6);
    model.bone_manager.update_transforms(false);

    // 模拟 Sprint -> Idle 过渡中，网格仍只完成部分回正。
    model
        .bone_manager
        .set_skinning_matrix(1, Mat4::from_translation(Vec3::new(0.0, 0.0, -0.25)));
    model
        .bone_manager
        .set_skinning_matrix(2, Mat4::from_translation(Vec3::new(0.0, 0.0, -0.15)));

    let anchor = model.get_first_person_camera_anchor_position();
    let unblended_eye = model.get_eye_bone_animated_position();

    assert_eq!(anchor, Vec3::new(0.0, 17.6, 0.1));
    assert_eq!(unblended_eye, Vec3::new(0.0, 17.6, -0.5));
}


fn make_material_visibility_test_model() -> MmdModel {
    let mut model = MmdModel::new();
    model.materials = vec![
        MmdMaterial::default(),
        MmdMaterial::default(),
        MmdMaterial::default(),
    ];
    model.submeshes = vec![
        SubMesh::new(0, 3, 0),
        SubMesh::new(3, 3, 1),
        SubMesh::new(6, 3, 2),
    ];
    model.head_submesh_flags = vec![false, true, false];
    model.head_detection_initialized = true;
    model
        .bone_manager
        .add_bone(BoneLink::new("Head".to_string()));
    model.init_material_visibility();
    model
}

fn make_camera_anchor_test_model(
    has_combined_eye: bool,
    has_left_eye: bool,
    has_right_eye: bool,
) -> MmdModel {
    let mut model = MmdModel::new();

    let mut head = BoneLink::new("Head".to_string());
    head.initial_position = Vec3::new(0.0, 16.0, 0.0);
    model.bone_manager.add_bone(head);

    if has_combined_eye {
        let mut eye = BoneLink::new("両目".to_string());
        eye.initial_position = Vec3::new(4.0, 18.0, -2.0);
        model.bone_manager.add_bone(eye);
    }
    if has_left_eye {
        let mut left_eye = BoneLink::new("左目".to_string());
        left_eye.initial_position = Vec3::new(-0.3, 17.5, 0.2);
        model.bone_manager.add_bone(left_eye);
    }
    if has_right_eye {
        let mut right_eye = BoneLink::new("右目".to_string());
        right_eye.initial_position = Vec3::new(0.3, 17.7, 0.4);
        model.bone_manager.add_bone(right_eye);
    }

    model.bone_manager.build_hierarchy();
    model
}

#[test]
fn csr_gpu_vertex_and_uv_morph_match_cpu_including_duplicates_negatives_and_over_128() {
    use crate::morph::{Morph, MorphType, UvMorphOffset, VertexMorphOffset};

    let mut model = MmdModel::new();
    let vertex_count = 4usize;
    model.vertices = (0..vertex_count)
        .map(|i| RuntimeVertex {
            position: Vec3::new(i as f32, 0.0, 0.0),
            normal: Vec3::Z,
            uv: Vec2::new(0.1 * i as f32, 0.2 * i as f32),
            edge_scale: 1.0,
        })
        .collect();
    model.update_positions = model.vertices.iter().map(|v| v.position).collect();
    model.update_normals = model.vertices.iter().map(|v| v.normal).collect();
    model.update_uvs = model.vertices.iter().map(|v| v.uv).collect();
    model.morph_manager.set_vertex_count(vertex_count);

    // 添加 140 个 Vertex Morph（超过旧 128 硬上限），其中 Morph #0 对顶点 1 有两条重复偏移（需累加）
    for m_idx in 0..140 {
        let mut m = Morph::new(format!("vm_{m_idx}"), MorphType::Vertex);
        if m_idx == 0 {
            m.vertex_offsets.push(VertexMorphOffset {
                vertex_index: 1,
                offset: Vec3::new(0.25, 0.5, 0.0),
            });
            m.vertex_offsets.push(VertexMorphOffset {
                vertex_index: 1,
                offset: Vec3::new(0.75, -0.25, 1.0),
            });
        } else if m_idx == 135 {
            m.vertex_offsets.push(VertexMorphOffset {
                vertex_index: 2,
                offset: Vec3::new(0.0, 2.0, -0.5),
            });
        } else {
            m.vertex_offsets.push(VertexMorphOffset {
                vertex_index: 3,
                offset: Vec3::new(0.01, 0.0, 0.0),
            });
        }
        model.morph_manager.add_morph(m);
    }

    // 添加 40 个 UV Morph（超过旧 32 硬上限），包含同顶点重复条目
    for u_idx in 0..40 {
        let mut m = Morph::new(format!("uvm_{u_idx}"), MorphType::Uv);
        if u_idx == 0 {
            m.uv_offsets.push(UvMorphOffset {
                vertex_index: 1,
                offset: glam::Vec4::new(0.1, 0.2, 0.0, 0.0),
            });
            m.uv_offsets.push(UvMorphOffset {
                vertex_index: 1,
                offset: glam::Vec4::new(0.3, -0.1, 0.0, 0.0),
            });
        } else if u_idx == 36 {
            m.uv_offsets.push(UvMorphOffset {
                vertex_index: 2,
                offset: glam::Vec4::new(-0.25, 0.5, 0.0, 0.0),
            });
        } else {
            m.uv_offsets.push(UvMorphOffset {
                vertex_index: 3,
                offset: glam::Vec4::new(0.001, 0.0, 0.0, 0.0),
            });
        }
        model.morph_manager.add_morph(m);
    }

    model.morph_manager.set_morph_weight(0, 0.5);
    model.morph_manager.set_morph_weight(135, -0.75);
    model.morph_manager.set_morph_weight(140, 0.5);
    model.morph_manager.set_morph_weight(140 + 36, -0.5);

    model.init_gpu_morph_data();
    model.init_gpu_uv_morph_data();
    model.sync_gpu_morph_weights();

    assert_eq!(model.get_vertex_morph_count(), 140);
    assert_eq!(model.get_uv_morph_count(), 40);

    // 模拟 GLSL CSR 解码并与预期结果比对
    let v_words = unsafe {
        std::slice::from_raw_parts(
            model.get_gpu_morph_offsets_ptr(),
            model.get_gpu_morph_offsets_size() / 4,
        )
    };
    let v_weights = unsafe {
        std::slice::from_raw_parts(model.get_gpu_morph_weights_ptr(), model.get_vertex_morph_count())
    };
    let header_v = vertex_count + 1;
    let mut gpu_pos = vec![Vec3::ZERO; vertex_count];
    for vid in 0..vertex_count {
        let mut p = model.vertices[vid].position;
        let start = v_words[vid] as usize;
        let end = v_words[vid + 1] as usize;
        for e in start..end {
            let base = header_v + e * 4;
            let m = v_words[base] as usize;
            let w = v_weights[m];
            if w.abs() > 0.001 {
                p.x += f32::from_bits(v_words[base + 1]) * w;
                p.y += f32::from_bits(v_words[base + 2]) * w;
                p.z += f32::from_bits(v_words[base + 3]) * w;
            }
        }
        gpu_pos[vid] = p;
    }

    assert!((gpu_pos[0] - Vec3::new(0.0, 0.0, 0.0)).length() < 1e-6);
    // vertex 1: base (1,0,0) + 0.5 * ((0.25,0.5,0)+(0.75,-0.25,1.0)) = (1.5, 0.125, 0.5)
    assert!((gpu_pos[1] - Vec3::new(1.5, 0.125, 0.5)).length() < 1e-6);
    // vertex 2: base (2,0,0) + (-0.75) * (0,2,-0.5) = (2.0, -1.5, 0.375)
    assert!((gpu_pos[2] - Vec3::new(2.0, -1.5, 0.375)).length() < 1e-6);

    let uv_words = unsafe {
        std::slice::from_raw_parts(
            model.get_gpu_uv_morph_offsets_ptr(),
            model.get_gpu_uv_morph_offsets_size() / 4,
        )
    };
    let uv_weights = unsafe {
        std::slice::from_raw_parts(model.get_gpu_uv_morph_weights_ptr(), model.get_uv_morph_count())
    };
    let header_uv = vertex_count + 1;
    let mut gpu_uv = vec![Vec2::ZERO; vertex_count];
    for vid in 0..vertex_count {
        let mut uv = model.vertices[vid].uv;
        let start = uv_words[vid] as usize;
        let end = uv_words[vid + 1] as usize;
        for e in start..end {
            let base = header_uv + e * 3;
            let m = uv_words[base] as usize;
            let w = uv_weights[m];
            if w.abs() > 0.001 {
                uv.x += f32::from_bits(uv_words[base + 1]) * w;
                uv.y += f32::from_bits(uv_words[base + 2]) * w;
            }
        }
        gpu_uv[vid] = uv;
    }

    // vertex 1: base (0.1, 0.2) + 0.5 * (0.4, 0.1) = (0.3, 0.25)
    assert!((gpu_uv[1] - Vec2::new(0.3, 0.25)).length() < 1e-6);
    // vertex 2: base (0.2, 0.4) + (-0.5) * (-0.25, 0.5) = (0.325, 0.15)
    assert!((gpu_uv[2] - Vec2::new(0.325, 0.15)).length() < 1e-6);
}

#[test]
fn apply_non_vertex_morphs_matches_bone_and_material_without_touching_positions() {
    use crate::morph::{
        BoneMorphOffset, GroupMorphOffset, MaterialMorphOffset, Morph, MorphManager, MorphType,
        UvMorphOffset, VertexMorphOffset,
    };

    let mut bone_mgr_full = BoneManager::new();
    bone_mgr_full.add_bone(BoneLink::new("Head".to_string()));
    bone_mgr_full.build_hierarchy();
    let mut bone_mgr_non_vert = BoneManager::new();
    bone_mgr_non_vert.add_bone(BoneLink::new("Head".to_string()));
    bone_mgr_non_vert.build_hierarchy();

    let build_morphs = || {
        let mut mgr = MorphManager::new();
        mgr.set_material_count(1);
        mgr.set_vertex_count(2);

        let mut vm = Morph::new("v".to_string(), MorphType::Vertex);
        vm.vertex_offsets.push(VertexMorphOffset {
            vertex_index: 0,
            offset: Vec3::new(1.0, 2.0, 3.0),
        });
        mgr.add_morph(vm);

        let mut bm = Morph::new("b".to_string(), MorphType::Bone);
        bm.bone_offsets.push(BoneMorphOffset {
            bone_index: 0,
            translation: Vec3::new(0.5, -0.25, 1.0),
            rotation: glam::Vec4::new(0.0, 0.0, 0.0, 1.0),
        });
        mgr.add_morph(bm);

        let mut mm = Morph::new("m".to_string(), MorphType::Material);
        mm.material_offsets.push(MaterialMorphOffset {
            material_index: 0,
            operation: 0,
            diffuse: glam::Vec4::new(0.5, 0.5, 0.5, 0.25),
            specular: Vec3::ONE,
            specular_strength: 1.0,
            ambient: Vec3::ONE,
            edge_color: glam::Vec4::ONE,
            edge_size: 1.0,
            texture_tint: glam::Vec4::ONE,
            environment_tint: glam::Vec4::ONE,
            toon_tint: glam::Vec4::ONE,
        });
        mgr.add_morph(mm);

        let mut uvm = Morph::new("uv".to_string(), MorphType::Uv);
        uvm.uv_offsets.push(UvMorphOffset {
            vertex_index: 1,
            offset: glam::Vec4::new(0.2, 0.3, 0.0, 0.0),
        });
        mgr.add_morph(uvm);

        let mut gm = Morph::new("g".to_string(), MorphType::Group);
        gm.group_offsets.push(GroupMorphOffset {
            morph_index: 1,
            influence: 0.5,
        });
        gm.group_offsets.push(GroupMorphOffset {
            morph_index: 2,
            influence: 1.0,
        });
        mgr.add_morph(gm);

        mgr.set_morph_weight(0, 1.0);
        mgr.set_morph_weight(3, 1.0);
        mgr.set_morph_weight(4, 1.0);
        mgr
    };

    let mut mgr_full = build_morphs();
    let mut mgr_non_vert = build_morphs();

    let mut pos_full = vec![Vec3::ZERO, Vec3::ONE];
    mgr_full.apply_morphs(&mut bone_mgr_full, &mut pos_full);
    mgr_non_vert.apply_non_vertex_morphs(&mut bone_mgr_non_vert);

    assert_eq!(mgr_non_vert.get_uv_morph_deltas(), &[Vec2::ZERO, Vec2::ZERO]);
    let mat_full = &mgr_full.get_material_morph_results()[0];
    let mat_nv = &mgr_non_vert.get_material_morph_results()[0];
    assert!((mat_full.mul.diffuse - mat_nv.mul.diffuse).length() < 1e-6);
    bone_mgr_full.update_transforms(false);
    bone_mgr_non_vert.update_transforms(false);
    let tf_full = bone_mgr_full.get_global_transform(0);
    let tf_nv = bone_mgr_non_vert.get_global_transform(0);
    assert!((tf_full.w_axis - tf_nv.w_axis).length() < 1e-6);
}
