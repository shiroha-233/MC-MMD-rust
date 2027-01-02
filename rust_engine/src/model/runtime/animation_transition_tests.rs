use super::*;
use crate::animation::{BoneKeyframe, Motion};
use crate::skeleton::BoneLink;
use mmd::pmx::rigid_body::{RigidBody, RigidBodyMode, RigidBodyShape};

fn model() -> MmdModel {
    let mut model = MmdModel::new();
    model.bone_manager.add_bone(BoneLink::new("Root".into()));
    let mut anchor = BoneLink::new("Anchor".into());
    anchor.parent_index = 0;
    anchor.initial_position = Vec3::Y * 2.0;
    model.bone_manager.add_bone(anchor);
    model.bone_manager.build_hierarchy();
    model
}

fn swim() -> Arc<VmdAnimation> {
    let mut motion = Motion::new();
    motion.insert_bone_keyframe(
        "Root",
        BoneKeyframe::with_transform(
            0,
            Vec3::Z * 15.0,
            Quat::from_rotation_x(71.0_f32.to_radians()),
        ),
    );
    Arc::new(VmdAnimation::from_motion(motion))
}

fn idle() -> Arc<VmdAnimation> {
    Arc::new(VmdAnimation::from_motion(Motion::new()))
}

fn tick(model: &mut MmdModel, cpu: bool, dt: f32) {
    if cpu {
        model.tick_animation(dt);
    } else {
        model.tick_animation_no_skinning(dt);
    }
}

#[test]
fn animation_transition_blends_physics_input_and_rigid_skinning_in_both_paths() {
    for cpu in [false, true] {
        let mut model = model();
        model.transition_layer_to(0, Some(swim()), 0.0);
        tick(&mut model, cpu, 0.01);
        let start = model.bone_manager.get_global_transform(0);
        model.transition_layer_to(0, Some(idle()), 0.25);
        tick(&mut model, cpu, 0.125);
        let (_, rotation, position) = start.to_scale_rotation_translation();
        let expected =
            Mat4::from_rotation_translation(rotation.slerp(Quat::IDENTITY, 0.5), position * 0.5);
        assert!(model
            .bone_manager
            .get_global_transform(0)
            .abs_diff_eq(expected, 1e-5));
        let skinning = model.bone_manager.get_skinning_matrices()[0];
        assert!(skinning.abs_diff_eq(expected, 1e-5));
        assert!((skinning.x_axis.truncate().length() - 1.0).abs() < 1e-5);
        tick(&mut model, cpu, 0.125);
        assert!(model
            .bone_manager
            .get_global_transform(0)
            .abs_diff_eq(Mat4::IDENTITY, 1e-5));
    }
}

#[test]
fn animation_transition_interrupt_and_immediate_switch_are_continuous() {
    let mut model = model();
    model.transition_layer_to(0, Some(swim()), 0.0);
    model.tick_animation_no_skinning(0.01);
    model.transition_layer_to(0, Some(idle()), 0.25);
    model.tick_animation_no_skinning(0.1);
    let previous = model.bone_manager.get_global_transform(0);
    model.transition_layer_to(0, Some(swim()), 0.25);
    model.tick_animation_no_skinning(0.0);
    assert!(model
        .bone_manager
        .get_global_transform(0)
        .abs_diff_eq(previous, 1e-5));
    model.transition_layer_to(0, Some(idle()), 0.0);
    model.tick_animation_no_skinning(0.01);
    assert!(model.bone_manager.get_skinning_matrices()[0].abs_diff_eq(Mat4::IDENTITY, 1e-5));
}

#[test]
fn animation_transition_sends_blended_pose_to_bullet_without_blending_dynamic_output() {
    let mut model = model();
    model.transition_layer_to(0, Some(idle()), 0.0);
    model.tick_animation_no_skinning(0.01);
    model.rigid_bodies.push(RigidBody {
        local_name: "Anchor".into(),
        universal_name: String::new(),
        bone_index: 1,
        group: 0,
        un_collision_group_flag: 0,
        shape: RigidBodyShape::Sphere,
        size: [0.1, 0.0, 0.0],
        position: [0.0, 2.0, 0.0],
        rotation: [0.0; 3],
        mass: 1.0,
        move_attenuation: 0.0,
        rotation_attenuation: 0.0,
        repulsion: 0.0,
        friction: 0.0,
        mode: RigidBodyMode::Static,
    });
    let mut dynamic_bone = BoneLink::new("Cloth".into());
    dynamic_bone.initial_position = Vec3::X * 5.0;
    model.bone_manager.add_bone(dynamic_bone);
    model.bone_manager.build_hierarchy();
    let mut dynamic = model.rigid_bodies[0].clone();
    dynamic.local_name = "Cloth".into();
    dynamic.bone_index = 2;
    dynamic.position = [5.0, 0.0, 0.0];
    dynamic.mode = RigidBodyMode::Dynamic;
    model.rigid_bodies.push(dynamic);
    assert!(model.init_physics());
    model.physics.as_ref().unwrap().set_gravity(0.0, 0.0, 0.0);
    model.transition_layer_to(0, Some(swim()), 0.0);
    model.tick_animation_no_skinning(1.0 / 60.0);
    model.physics.as_ref().unwrap().rigid_bodies[1]
        .bullet_body
        .as_ref()
        .unwrap()
        .set_linear_velocity(4.0, 0.0, 0.0);
    model.transition_layer_to(0, Some(idle()), 0.25);
    for _ in 0..8 {
        model.tick_animation_no_skinning(1.0 / 60.0);
        let physics = model.physics.as_ref().unwrap();
        let anchor = &physics.rigid_bodies[0];
        let expected = anchor.compute_body_matrix(crate::physics::inv_z(
            model.bone_manager.get_global_transform(1),
        ));
        assert!(anchor
            .bullet_body
            .as_ref()
            .unwrap()
            .get_simulation_transform()
            .abs_diff_eq(expected, 1e-4));
        // 独立动态骨骼的最终显示应直接使用物理结果，不再混合切换前矩阵。
        let dynamic = &physics.rigid_bodies[1];
        let expected_dynamic = crate::physics::inv_z(
            dynamic.compute_bone_matrix(dynamic.bullet_body.as_ref().unwrap().get_transform()),
        ) * Mat4::from_translation(-Vec3::X * 5.0);
        assert!(model.bone_manager.get_skinning_matrices()[2].abs_diff_eq(expected_dynamic, 1e-4));
    }
}

#[test]
fn resetting_vpd_pose_preserves_external_bone_inputs_in_both_evaluation_paths() {
    for cpu in [true, false] {
        let mut model = model();
        model.set_vpd_bone_override(0, Vec3::X, Quat::IDENTITY);
        model.set_external_bone_override(0, Vec3::X * 2.0, Quat::IDENTITY);
        tick(&mut model, cpu, 0.01);
        assert!((model.bone_manager.get_global_transform(0).w_axis.x - 2.0).abs() < 1e-5);
        model.clear_vpd_bone_overrides();
        tick(&mut model, cpu, 0.01);
        assert!((model.bone_manager.get_global_transform(0).w_axis.x - 2.0).abs() < 1e-5);
        model.clear_external_bone_overrides();
        tick(&mut model, cpu, 0.01);
        assert!(model.bone_manager.get_global_transform(0).abs_diff_eq(Mat4::IDENTITY, 1e-5));
    }
}

fn arm_gesture(marked: bool) -> Arc<VmdAnimation> {
    let mut motion = Motion::new();
    for name in ["左腕", "右腕"] {
        motion.insert_bone_keyframe(name, BoneKeyframe::with_transform(0, Vec3::ZERO, Quat::IDENTITY));
    }
    if marked {
        for (track, angle) in [("mmd:armArcL", 0.25), ("mmd:armArcR", -0.1)] {
            motion.insert_bone_keyframe(
                track,
                BoneKeyframe::with_transform(0, Vec3::ZERO, Quat::from_rotation_z(angle)),
            );
        }
    }
    Arc::new(VmdAnimation::from_motion(motion))
}

fn arm_model(marked: bool) -> MmdModel {
    let mut model = MmdModel::new();
    for name in ["左腕", "右腕"] {
        model.bone_manager.add_bone(BoneLink::new(name.into()));
    }
    model.bone_manager.build_hierarchy();
    model.transition_layer_to(0, Some(arm_gesture(marked)), 0.0);
    model.tick_animation_no_skinning(0.0);
    model
}

#[test]
fn arm_arcs_require_two_marked_clips_and_leave_the_endpoints_unchanged() {
    for (from, to) in [(false, true), (true, false), (true, true)] {
        let mut model = arm_model(from);
        model.transition_layer_to(0, Some(arm_gesture(to)), 0.25);
        for (dt, weight) in [(0.0, 0.0), (0.125, 1.0), (0.125, 0.0)] {
            model.tick_animation_no_skinning(dt);
            for (index, angle) in [(0, 0.25), (1, -0.1)] {
                let expected = Quat::from_rotation_z(if from && to { angle * weight } else { 0.0 });
                let arm = model.bone_manager.get_bone(index).unwrap().animation_rotate;
                assert!(arm.abs_diff_eq(expected, 1e-5));
            }
        }
    }
}

#[test]
fn arm_arcs_respect_upper_layers_and_interrupted_transitions() {
    let mut model = arm_model(true);
    let mut overlay = Motion::new();
    overlay.insert_bone_keyframe(
        "右腕",
        BoneKeyframe::with_transform(0, Vec3::ZERO, Quat::IDENTITY),
    );
    model.transition_layer_to(1, Some(Arc::new(VmdAnimation::from_motion(overlay))), 0.0);
    model.transition_layer_to(0, Some(arm_gesture(true)), 0.25);
    model.tick_animation(0.125);
    let before = model.bone_manager.get_bone(0).unwrap().animation_rotate;
    assert!(before.abs_diff_eq(Quat::from_rotation_z(0.25), 1e-5));
    let right = model.bone_manager.get_bone(1).unwrap().animation_rotate;
    assert!(right.abs_diff_eq(Quat::IDENTITY, 1e-5));
    model.transition_layer_to(0, Some(arm_gesture(true)), 0.25);
    model.tick_animation(0.0);
    assert!(model.bone_manager.get_bone(0).unwrap().animation_rotate.abs_diff_eq(before, 1e-5));
    model.tick_animation(0.125);
    let left = model.bone_manager.get_bone(0).unwrap().animation_rotate;
    assert!(left.abs_diff_eq(Quat::from_rotation_z(0.125), 1e-5));
}

fn crossed_pose(cute: bool) -> Arc<VmdAnimation> {
    let mut m = Motion::new();
    for name in [
        "左腕",
        "左ひじ",
        "左手首",
        "右腕",
        "左足",
        "右足",
        "左足ＩＫ",
        "右足ＩＫ",
        "mmd:armArcL",
        "mmd:armArcR",
    ] {
        m.insert_bone_keyframe(
            name,
            BoneKeyframe::with_transform(0, Vec3::ZERO, Quat::IDENTITY),
        );
    }
    if cute {
        for name in ["mmd:armOutL", "mmd:elbowOutL", "mmd:wristOutL"] {
            for (frame, angle) in [(0, 0.1), (5, 0.2), (10, 0.3), (15, 0.1)] {
                let q = Quat::from_rotation_x(angle);
                m.insert_bone_keyframe(
                    name,
                    BoneKeyframe::with_transform(
                        frame,
                        Vec3::ZERO,
                        if frame == 5 { -q } else { q },
                    ),
                );
            }
        }
    } else {
        m.insert_bone_keyframe(
            "mmd:stepArc",
            BoneKeyframe::with_transform(0, Vec3::X * 0.32, Quat::from_rotation_y(0.2)),
        );
    }
    Arc::new(VmdAnimation::from_motion(m))
}

fn guided_model(cute: bool) -> MmdModel {
    let mut m = MmdModel::new();
    for name in [
        "左腕",
        "左ひじ",
        "左手首",
        "右腕",
        "左足",
        "右足",
        "左足ＩＫ",
        "右足ＩＫ",
    ] {
        m.bone_manager.add_bone(BoneLink::new(name.into()));
    }
    m.bone_manager.build_hierarchy();
    m.transition_layer_to(0, Some(crossed_pose(cute)), 0.0);
    tick(&mut m, false, 0.0);
    m
}

#[test]
fn guided_arm_reverses_on_entry_and_opens_the_legs_only_mid_transition() {
    for cpu in [true, false] {
        for cute in [true, false] {
            let mut m = guided_model(cute);
            m.transition_layer_to(0, Some(crossed_pose(!cute)), 1.0);
            tick(&mut m, cpu, 0.0);
            assert_eq!(m.animation_input_pose[2].rotation, Quat::IDENTITY);
            tick(&mut m, cpu, 0.25);
            let x = m.animation_input_pose[2].rotation.x;
            assert!(if cute { x < 0.05 } else { x > 0.10 });
            tick(&mut m, cpu, 0.25);
            for joint in &m.animation_input_pose[0..3] {
                assert!(joint.rotation.abs_diff_eq(Quat::from_rotation_x(0.2), 1e-5));
            }
            for (i, sign) in [(0, 1.0), (1, -1.0)] {
                assert!((m.animation_input_pose[6 + i].translation.x - sign * 0.32).abs() < 1e-5);
                assert!(m.animation_input_pose[4 + i]
                    .rotation
                    .abs_diff_eq(Quat::from_rotation_y(sign * 0.2), 1e-5));
            }
            tick(&mut m, cpu, 0.5);
            for pose in &m.animation_input_pose {
                assert_eq!(pose.translation, Vec3::ZERO);
                assert_eq!(pose.rotation, Quat::IDENTITY);
            }
        }
    }
}

#[test]
fn upper_layer_elbow_and_foot_disable_the_corresponding_guide() {
    let mut m = guided_model(true);
    let mut overlay = Motion::new();
    for name in ["左ひじ", "左足ＩＫ"] {
        overlay.insert_bone_keyframe(
            name,
            BoneKeyframe::with_transform(0, Vec3::ZERO, Quat::IDENTITY),
        );
    }
    m.transition_layer_to(1, Some(Arc::new(VmdAnimation::from_motion(overlay))), 0.0);
    m.transition_layer_to(0, Some(crossed_pose(false)), 1.0);
    tick(&mut m, false, 0.5);
    for i in [0, 1, 2, 4, 6] {
        assert_eq!(m.animation_input_pose[i].rotation, Quat::IDENTITY);
        assert_eq!(m.animation_input_pose[i].translation, Vec3::ZERO);
    }
    assert!(m.animation_input_pose[7].translation.x < -0.3);
}

fn smile(raise: f32) -> Arc<VmdAnimation> {
    use crate::animation::MorphKeyframe;

    let mut motion = Motion::new();
    for (name, value) in [
        ("mmd:口角上げ", raise),
        ("mmd:びっくり", 0.2),
        ("mmd:え", 0.5),
    ] {
        motion.insert_morph_keyframe(name, MorphKeyframe::new(0, value));
    }
    Arc::new(VmdAnimation::from_motion(motion))
}

fn face_model() -> MmdModel {
    use crate::morph::{Morph, MorphType};

    let mut m = model();
    for name in ["口角上げ", "びっくり", "え", "まばたき", "怒り", "長髪"] {
        m.morph_manager
            .add_morph(Morph::new(name.into(), MorphType::Vertex));
    }
    m.transition_layer_to(0, Some(smile(0.8)), 0.0);
    m
}

#[test]
fn hem_corrections_blend_independently_of_face_and_manual_controls() {
    use crate::animation::MorphKeyframe;
    use crate::morph::{Morph, MorphType};

    for cpu in [true, false] {
        let mut m = face_model();
        for name in ["裾調整左", "裾調整右"] {
            m.morph_manager.add_morph(Morph::new(name.into(), MorphType::Vertex));
        }
        let mut motion = Motion::new();
        for (key, value) in [("mmd:口角上げ", 0.6), ("mmd:裾調整左", 0.3), ("mmd:裾調整右", 0.2)] {
            motion.insert_morph_keyframe(key, MorphKeyframe::new(0, value));
        }
        m.transition_layer_to(0, Some(Arc::new(VmdAnimation::from_motion(motion))), 0.0);
        tick(&mut m, cpu, 0.0);
        assert_eq!(m.morph_manager.get_morph_weight(6), 0.3);
        m.set_user_morph_weight(4, 0.8);
        m.set_user_morph_weight(7, 0.4);
        tick(&mut m, cpu, 0.0);
        assert_eq!(m.morph_manager.get_morph_weight(0), 0.0);
        assert_eq!(m.morph_manager.get_morph_weight(6), 0.3);
        assert_eq!(m.morph_manager.get_morph_weight(7), 0.4);
        m.set_user_morph_weight(4, 0.0);
        m.transition_layer_to(0, Some(smile(0.7)), 0.25);
        tick(&mut m, cpu, 0.125);
        assert_eq!(m.morph_manager.get_morph_weight(6), 0.15);
        tick(&mut m, cpu, 0.125);
        assert_eq!(m.morph_manager.get_morph_weight(0), 0.7);
        assert_eq!(m.morph_manager.get_morph_weight(6), 0.0);
        assert_eq!(m.morph_manager.get_morph_weight(7), 0.4);
    }
}

#[test]
fn idle_smile_follows_the_pose_and_releases_its_channels_on_exit() {
    for cpu in [true, false] {
        let mut m = face_model();
        tick(&mut m, cpu, 0.0);
        assert_eq!(m.morph_manager.get_morph_weight(0), 0.8);
        m.transition_layer_to(0, Some(smile(0.2)), 0.25);
        tick(&mut m, cpu, 0.125);
        assert!((m.morph_manager.get_morph_weight(0) - 0.5).abs() < 1e-5);
        m.transition_layer_to(0, Some(idle()), 0.25);
        tick(&mut m, cpu, 0.125);
        assert!((m.morph_manager.get_morph_weight(0) - 0.25).abs() < 1e-5);
        tick(&mut m, cpu, 0.125);
        for i in 0..3 {
            assert_eq!(m.morph_manager.get_morph_weight(i), 0.0);
        }
    }
}

#[test]
fn idle_smile_respects_blinks_manual_expressions_and_outfit_controls() {
    for cpu in [true, false] {
        let mut m = face_model();
        m.set_user_morph_weight(3, 1.0);
        m.set_user_morph_weight(5, 1.0);
        m.track_vpd_morph(5);
        tick(&mut m, cpu, 0.0);
        assert_eq!(m.morph_manager.get_morph_weight(0), 0.8);
        assert_eq!(m.morph_manager.get_morph_weight(1), 0.0);
        assert_eq!(m.morph_manager.get_morph_weight(2), 0.5);
        m.set_user_morph_weight(3, 0.0);
        tick(&mut m, cpu, 0.0);
        assert_eq!(m.morph_manager.get_morph_weight(1), 0.2);
        // A user can set the exact same value the idle supplied on the preceding frame.
        m.set_user_morph_weight(0, 0.8);
        tick(&mut m, cpu, 0.0);
        assert_eq!(m.morph_manager.get_morph_weight(0), 0.8);
        assert_eq!(m.morph_manager.get_morph_weight(2), 0.0);
        m.set_user_morph_weight(0, 0.0);
        m.set_user_morph_weight(4, 0.9);
        tick(&mut m, cpu, 0.0);
        assert_eq!(m.morph_manager.get_morph_weight(0), 0.0);
        assert_eq!(m.morph_manager.get_morph_weight(4), 0.9);
        m.set_user_morph_weight(4, 0.0);
        m.track_vpd_morph(2);
        tick(&mut m, cpu, 0.0);
        assert_eq!(m.morph_manager.get_morph_weight(2), 0.0);
        assert_eq!(m.morph_manager.get_morph_weight(5), 1.0);
        m.clear_vpd_morphs();
        tick(&mut m, cpu, 0.0);
        assert_eq!(m.morph_manager.get_morph_weight(2), 0.5);
    }
}

#[test]
fn explicit_neutral_expression_on_an_upper_layer_takes_precedence() {
    let mut m = face_model();
    let mut motion = Motion::new();
    motion.insert_morph_keyframe("え", crate::animation::MorphKeyframe::new(0, 0.0));
    m.transition_layer_to(1, Some(Arc::new(VmdAnimation::from_motion(motion))), 0.0);
    m.tick_animation_no_skinning(0.0);
    assert_eq!(m.morph_manager.get_morph_weight(2), 0.0);
    m.stop_layer(1);
    m.tick_animation_no_skinning(0.0);
    assert_eq!(m.morph_manager.get_morph_weight(2), 0.5);
}
