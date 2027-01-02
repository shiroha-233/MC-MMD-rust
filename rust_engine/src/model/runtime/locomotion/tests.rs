use super::*;

fn input() -> LocomotionInput {
    LocomotionInput {
        mode: 2,
        grounded: true,
        terrain: true,
        origin: Vec3::new(0.25, 0.0, 0.25),
        entity: Vec3::new(0.25, 0.0, 0.25),
        movement: Vec3::new(0.20, 0.0, 0.0),
        scale: 0.09,
        surfaces: vec![
            [-1.0, -0.50, 0.0, 0.50, 0.00, 1.0],
            [0.50, -0.50, 0.0, 1.00, 0.50, 1.0],
            [1.00, 0.00, 0.0, 1.50, 1.00, 1.0],
        ],
        ..Default::default()
    }
}

fn move_to(input: &mut LocomotionInput, x: f32, y: f32, dy: f32) {
    input.tick += 1;
    input.frame += 1;
    input.entity = Vec3::new(x, y, 0.25);
    input.origin = input.entity;
    input.movement.y = dy;
}

#[test]
fn support_uses_the_actual_foot_point() {
    let input = input();
    assert_eq!(
        input.support(DVec3::new(0.49, 0.0, 0.25), 0.6, 0.6),
        Some(0.0)
    );
    assert_eq!(
        input.support(DVec3::new(0.50, 0.0, 0.25), 0.6, 0.6),
        Some(0.5)
    );
    assert_eq!(input.support(DVec3::new(0.50, 0.0, 1.01), 0.6, 0.6), None);
}

#[test]
fn half_step_reduces_peak_at_60_fps_in_both_directions() {
    for rising in [true, false] {
        let mut state = LocomotionState::default();
        let mut input = input();
        let (from, to, x) = if rising {
            (0.0, 0.5, 0.60)
        } else {
            (0.5, 0.0, 0.32)
        };
        if !rising {
            input.entity.x = 0.65;
            input.entity.y = from;
            input.origin = input.entity;
            input.movement.x = -input.movement.x;
        }
        assert_eq!(state.body_offset(&input, 0.0), Some(0.0));
        move_to(&mut input, x, to, to - from);
        input.origin.y = from;
        assert_eq!(state.body_offset(&input, 0.0), Some(0.0));
        let mut previous = from;
        let mut peak: f32 = 0.0;
        for frame in 1..=15 {
            let vanilla = from + (to - from) * (frame as f32 / 3.0).min(1.0);
            input.origin.y = vanilla;
            if frame > 3 {
                input.movement = Vec3::ZERO;
            }
            let offset = state.body_offset(&input, 1.0 / 60.0).unwrap();
            assert!(offset.abs() <= MAX_BODY_OFFSET);
            assert_eq!(state.body_offset(&input, 0.0), Some(offset));
            let visual = vanilla + offset;
            peak = peak.max((visual - previous).abs());
            previous = visual;
        }
        assert!(peak < 0.14, "maximum frame delta was {peak}");
        assert_eq!(previous, to);
    }
}

#[test]
fn consecutive_and_reversed_steps_retarget_from_current_height() {
    let mut state = LocomotionState::default();
    let mut input = input();
    state.body_offset(&input, 0.0);
    move_to(&mut input, 0.75, 0.5, 0.5);
    state.body_offset(&input, 0.02);
    state.body_offset(&input, 0.07);
    let (height, velocity) = state.step.as_ref().unwrap().sample();

    move_to(&mut input, 1.04, 1.0, 0.5);
    state.body_offset(&input, 0.0);
    let continued = state.step.as_ref().unwrap().sample();
    assert_eq!(continued, (height, velocity));
    state.body_offset(&input, 0.03);
    let before_turn = state.step.as_ref().unwrap().sample().0;

    move_to(&mut input, 0.82, 0.5, -0.5);
    state.body_offset(&input, 0.0);
    assert_eq!(state.step.as_ref().unwrap().sample().0, before_turn);
    for _ in 0..10 {
        state.body_offset(&input, 0.017);
    }
    assert!(state.step.is_none());
    assert_eq!(state.body_offset(&input, 0.017), Some(0.0));
}

#[test]
fn descent_can_begin_before_landing_but_jump_and_warp_clear_contact() {
    let mut state = LocomotionState::default();
    let mut input = input();
    input.entity.x = 0.75;
    input.entity.y = 0.5;
    input.origin = input.entity;
    state.begin_frame(&input, 0.016);
    state.body_offset(&input, 0.016);

    move_to(&mut input, 0.43, 0.45, -0.05);
    input.grounded = false;
    assert!(state.body_offset(&input, 0.016).is_some());
    assert_eq!(state.step.as_ref().unwrap().to, 0.0);
    input.tick += 1;
    input.movement.y = 0.42;
    assert!(state.body_offset(&input, 0.016).is_none());
    assert!(state.tread.is_none());

    state.feet[0].anchor = Some((DVec3::ZERO, 0.0));
    input.world = 3;
    input.frame += 1;
    state.begin_frame(&input, 0.016);
    assert!(state.feet[0].anchor.is_none());
    state.feet[0].anchor = Some((DVec3::ZERO, 0.0));
    input.movement.x = 5.0;
    input.frame += 1;
    state.begin_frame(&input, 0.016);
    assert!(state.feet[0].anchor.is_none());
}

#[test]
fn one_tick_clock_correction_keeps_the_planted_foot_but_larger_jumps_reset_it() {
    let mut state = LocomotionState::default();
    let mut input = input();
    input.tick = 100;
    state.begin_frame(&input, 0.016);
    let anchor = (input.to_world(Vec3::Y), 0.0);
    for (tick, continuous) in [(99, true), (100, true), (98, false), (104, false)] {
        state.feet[0].anchor = Some(anchor);
        input.tick = tick;
        input.frame += 1;
        input.origin.x += 0.075;
        state.begin_frame(&input, 0.016);
        assert_eq!(state.feet[0].anchor, continuous.then_some(anchor));
    }
}

#[test]
fn descent_keeps_intermediate_tread_when_the_collision_root_skips_it() {
    let mut state = LocomotionState::default();
    let mut input = input();
    move_to(&mut input, 1.08, 1.0, 0.0);
    input.movement.x = -0.25;
    state.body_offset(&input, 0.016);

    move_to(&mut input, 0.86, 0.92, -0.08);
    input.grounded = false;
    assert!(state.body_offset(&input, 0.016).is_some());
    assert_eq!(state.step.as_ref().unwrap().to, 0.5);

    move_to(&mut input, 0.44, 0.77, -0.15);
    input.movement.x = -0.42;
    state.body_offset(&input, 0.016);
    assert_eq!(state.step.as_ref().unwrap().to, 0.5);

    move_to(&mut input, 0.32, 0.54, -0.23);
    state.body_offset(&input, 0.016);
    assert_eq!(state.step.as_ref().unwrap().to, 0.0);
    assert_eq!(state.tread.unwrap().1, 0.0);

    move_to(&mut input, 0.26, 0.0, -0.25);
    input.grounded = true;
    state.body_offset(&input, 0.016);
    assert_eq!(state.step.as_ref().unwrap().to, 0.0);
}

#[test]
fn planted_ankle_remains_at_world_anchor_across_block_origins() {
    let mut input = input();
    input.block.x = 27_000_000;
    let mut contact = FootContact::default();
    let first = input.to_world(Vec3::new(0.0, 1.0, 0.0));
    let sample = |foot| ContactSample {
        foot,
        hip: foot + DVec3::Y * 0.4,
        reach: 0.78,
        surface: Some(0.0),
        terrain_y: 0.0,
        movable_stance: true,
        authored_stance: true,
        body: 0.0,
        dt: 0.06,
    };
    assert_eq!(contact.correction(&input, sample(first)), Vec3::ZERO);
    assert_eq!(contact.weight, 1.0);
    input.block.x += 1;
    input.origin.x -= 0.88;
    for bounds in &mut input.surfaces {
        bounds[0] -= 1.0;
        bounds[3] -= 1.0;
    }
    let moved = input.to_world(Vec3::new(0.0, 1.0, 0.0));
    let correction = contact.correction(&input, sample(moved));
    assert!((moved + correction.as_dvec3()).distance(first) < 0.00001);

    let swinging = ContactSample {
        movable_stance: false,
        authored_stance: false,
        dt: 0.02,
        ..sample(moved)
    };
    assert!(contact.correction(&input, swinging).length() < correction.length());
    assert!(contact.anchor.is_none());
    assert!(contact.weight > 0.0);
}

#[test]
fn walk_adapts_within_natural_band_and_sprint_adjusts_only_the_base_layer() {
    let walk = Arc::new(
        VmdAnimation::load_from_bytes(include_bytes!(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../common/src/main/resources/assets/mmdskin/default_anim/walk.vmd"
        )))
        .unwrap(),
    );
    let sprint = Arc::new(
        VmdAnimation::load_from_bytes(include_bytes!(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../common/src/main/resources/assets/mmdskin/default_anim/sprint.vmd"
        )))
        .unwrap(),
    );
    let sprint_stop = VmdAnimation::load_from_bytes(include_bytes!(concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/../common/src/main/resources/assets/mmdskin/default_anim/sprintStop.vmd"
    )))
    .unwrap();
    assert_eq!(sprint_stop.max_frame(), 22);
    for name in ["センター", "左足ＩＫ", "右足ＩＫ"] {
        let end = sprint_stop.get_bone_transform(name, sprint_stop.max_frame(), 0.0);
        assert!(
            end.translation.length() < 1e-4,
            "sprintStop should settle to neutral translation on {name}"
        );
    }
    let walk_speed = Gait::analyze(&walk).speed.unwrap();
    let sprint_speed = Gait::analyze(&sprint).speed.unwrap();
    assert!(
        (walk_speed * 0.09 - 4.32).abs() < 0.15,
        "unexpected authored walk speed: {}",
        walk_speed * 0.09
    );
    assert_eq!(walk.max_frame(), 20);
    assert!(
        (sprint_speed * 0.09 - 5.612).abs() < 0.02,
        "unexpected authored sprint speed: {}",
        sprint_speed * 0.09
    );
    assert_eq!(sprint.max_frame(), 18);
    // 支撑脚保持着地，另一脚在回收阶段屈膝抬高，半周期后左右互换。
    for (name, plant, lift) in [("左足ＩＫ", 5, 13), ("右足ＩＫ", 14, 4)] {
        assert!(sprint.get_bone_transform(name, plant, 0.0).translation.y.abs() < 1e-4);
        let height = sprint.get_bone_transform(name, lift, 0.0).translation.y;
        assert!((4.2..5.3).contains(&height), "{name}: {height}");
    }
    for (clip_name, clip) in [("walk", &walk), ("sprint", &sprint)] {
        for name in [
            "左足ＩＫ",
            "右足ＩＫ",
            "センター",
            "下半身",
            "上半身",
            "上半身2",
            "首",
            "左腕",
            "右腕",
            "左ひじ",
            "右ひじ",
        ] {
            let start = clip.get_bone_transform(name, 0, 0.0);
            let end = clip.get_bone_transform(name, clip.max_frame(), 0.0);
            assert!(
                (start.translation - end.translation).length() < 1e-4,
                "{clip_name} loop translation mismatch on {name}"
            );
            assert!(
                start.orientation.dot(end.orientation).abs() > 0.9999,
                "{clip_name} loop rotation mismatch on {name}"
            );
        }
    }
    let mut layers = AnimationLayerManager::new(2);
    layers.set_layer_animation(0, Some(walk));
    layers.set_layer_animation(1, Some(Arc::clone(&sprint)));
    layers.get_layer_mut(0).unwrap().play();
    layers.get_layer_mut(1).unwrap().play();
    let mut state = LocomotionState::default();
    let mut input = input();
    // Even at 2x speed, walk caps upper cadence to 1.12x so it never turns frantic.
    input.movement.x = walk_speed * input.scale * 2.0 / 20.0;
    let dt = state.begin_frame(&input, 0.02);
    let cadence = state.cadence(&input, &layers, dt);
    assert!((cadence.unwrap().1 - 1.12).abs() < 1e-4);
    layers.update_with_locomotion(dt, cadence);
    let base_frame = layers.get_layer(0).unwrap().current_frame();
    assert!((base_frame - 0.02 * 30.0 * 1.12).abs() < 0.002);
    assert!((layers.get_layer(1).unwrap().current_frame() - 0.6).abs() < 0.001);

    let repeat = state.begin_frame(&input, 0.02);
    let cadence = state.cadence(&input, &layers, repeat);
    layers.update_with_locomotion(0.02, cadence);
    assert_eq!(layers.get_layer(0).unwrap().current_frame(), base_frame);

    // At sneaking speed (~1.3 m/s), walk slows down smoothly toward 0.35x.
    input.frame += 1;
    input.movement.x = 1.30 / 20.0;
    let dt = state.begin_frame(&input, 0.05);
    let slowed_walk = state.cadence(&input, &layers, dt).unwrap().1;
    assert!(slowed_walk < 1.0, "expected slowed walk rate, got {slowed_walk}");

    // At normal MC walk speed (~4.317 m/s), rate sits right around 1.0x.
    state.rate = None;
    input.frame += 1;
    input.movement.x = 4.317 / 20.0;
    let dt = state.begin_frame(&input, 0.02);
    let normal_rate = state.cadence(&input, &layers, dt).unwrap().1;
    assert!(
        (normal_rate - 1.0).abs() < 0.05,
        "expected ~1.0 walk rate at 4.317 m/s, got {normal_rate}"
    );
    state.set_sample_frame(&layers);
    assert!(state.gait.stance(0).is_some());

    input.mode = 3;
    layers.set_layer_animation(0, Some(sprint));
    layers.get_layer_mut(0).unwrap().play();
    input.frame += 1;
    input.movement.x = sprint_speed * input.scale * 2.0 / 20.0;
    let dt = state.begin_frame(&input, 0.02);
    let cadence = state.cadence(&input, &layers, dt);
    assert!((cadence.unwrap().1 - 1.60).abs() < 1e-4);
    layers.update_with_locomotion(dt, cadence);
    assert!((layers.get_layer(0).unwrap().current_frame() - 0.02 * 30.0 * 1.60).abs() < 0.002);
    input.frame += 1;
    input.movement.x *= 0.5;
    let dt = state.begin_frame(&input, 0.02);
    let slowed = state.cadence(&input, &layers, dt).unwrap().1;
    assert!(slowed > 1.0 && slowed < 1.60);
}

fn bundled_styles(base: &str) -> [Arc<VmdAnimation>; 3] {
    let dir = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
        .join("../common/src/main/resources/assets/mmdskin/default_anim");
    ["", "_cute", "_mature"].map(|suffix| {
        let bytes = std::fs::read(dir.join(format!("{base}{suffix}.vmd"))).unwrap();
        Arc::new(VmdAnimation::load_from_bytes(&bytes).unwrap())
    })
}

fn bundled_walks() -> [Arc<VmdAnimation>; 3] {
    bundled_styles("walk")
}

#[test]
fn movement_styles_match_ground_speed_and_loop_without_resetting_the_face() {
    check_cycles(bundled_walks(), [20, 18, 22], 4.32);
    check_cycles(bundled_styles("sprint"), [18, 16, 20], 5.612);
    check_cycles(bundled_styles("crouch_walk"), [26, 22, 30], 1.295);
}

fn check_cycles(clips: [Arc<VmdAnimation>; 3], periods: [u32; 3], speed: f32) {
    let faces = ["mmd:にこり", "mmd:え", "mmd:にやり"];
    for ((clip, period), face) in clips.into_iter().zip(periods).zip(faces) {
        assert_eq!(clip.max_frame(), period);
        let gait = Gait::analyze(&clip);
        assert!((gait.speed.unwrap() * 0.09 - speed).abs() < 0.01);
        for frame in 0..period {
            let left = clip.get_bone_transform("左足ＩＫ", frame, 0.0).translation;
            let other = (frame + period / 2) % period;
            let right = clip.get_bone_transform("右足ＩＫ", other, 0.0).translation;
            assert!(left.distance(Vec3::new(-right.x, right.y, right.z)) < 1e-5);
        }
        for name in clip.bone_track_names() {
            let first = clip.get_bone_transform(&name, 0, 0.0);
            let last = clip.get_bone_transform(&name, period, 0.0);
            assert!(first.translation.distance(last.translation) < 1e-5, "{name}");
            assert!(first.orientation.dot(last.orientation).abs() > 0.99999, "{name}");
        }
        for track in ["mmd:armArcL", "mmd:armArcR", "左足ＩＫ", "右足ＩＫ", "頭"] {
            assert!(clip.contains_bone_track(track));
        }
        assert!(clip.get_morph_weight(face, 0, 0.0) > 0.2);
        assert!(clip.contains_morph_track("mmd:口角上げ"));
        for name in clip.morph_track_names() {
            assert!(name.starts_with("mmd:"));
            let weight = clip.get_morph_weight(&name, 0, 0.0);
            assert_eq!(clip.get_morph_weight(&name, period, 0.0), weight);
        }
    }
}

#[test]
fn crouching_keeps_staggered_feet_and_a_low_hip_through_the_first_step() {
    for (pose, steps) in bundled_styles("crouch").into_iter().zip(bundled_styles("crouch_walk")) {
        let left = pose.get_bone_transform("左足ＩＫ", 0, 0.0).translation;
        let right = pose.get_bone_transform("右足ＩＫ", 0, 0.0).translation;
        assert!((left.z - right.z).abs() > 4.0);
        for frame in 0..=pose.max_frame() {
            for (key, position) in [("左足ＩＫ", left), ("右足ＩＫ", right)] {
                assert_eq!(position.y, 0.0);
                assert_eq!(pose.get_bone_transform(key, frame, 0.0).translation, position);
            }
        }
        let hip = pose.get_bone_transform("センター", 0, 0.0).translation;
        assert!(hip.y < -2.8 && hip.z < -0.8);
        for frame in 0..=steps.max_frame() {
            let y = steps.get_bone_transform("センター", frame, 0.0).translation.y;
            assert!((hip.y - y).abs() < 0.2);
            let planted = ["左足ＩＫ", "右足ＩＫ"].iter()
                .any(|name| steps.get_bone_transform(name, frame, 0.0).translation.y < 0.001);
            assert!(planted, "both feet airborne during sneak at {frame}");
        }
    }
}

#[test]
fn sprint_styles_have_flight_and_brake_to_rest() {
    for (run, stop) in bundled_styles("sprint").into_iter().zip(bundled_styles("sprintStop")) {
        let flying = (0..run.max_frame()).filter(|&f| {
            ["左足ＩＫ", "右足ＩＫ"].iter()
                .all(|key| run.get_bone_transform(key, f, 0.0).translation.y > 0.2)
        }).count();
        assert!(flying > 2);
        assert_eq!(stop.max_frame(), 22);
        for key in ["センター", "左足ＩＫ", "右足ＩＫ"] {
            assert!(stop.get_bone_transform(key, 0, 0.0).translation.length() > 0.5);
            assert!(stop.get_bone_transform(key, 22, 0.0).translation.length() < 1e-4);
        }
    }
}

#[test]
fn walking_styles_differ_in_foot_clearance_and_weight_transfer() {
    let [elegant, cute, mature] = bundled_walks().map(|clip| {
        let range = |name| {
            let mut low = Vec3::splat(f32::INFINITY);
            let mut high = Vec3::splat(f32::NEG_INFINITY);
            for f in 0..clip.max_frame() {
                let pos = clip.get_bone_transform(name, f, 0.0).translation;
                low = low.min(pos);
                high = high.max(pos);
            }
            high - low
        };
        (range("左足ＩＫ"), range("センター"))
    });
    let (foot, body) = elegant;
    // Longer strides cover more ground, short steps lift the heel higher.
    assert!(cute.0.z < foot.z && foot.z < mature.0.z);
    assert!(cute.0.y > foot.y && foot.y > mature.0.y);
    assert!(cute.1.x < body.x && body.x < mature.1.x);
    assert!(cute.1.y > body.y && body.y > mature.1.y);
}

#[test]
fn walk_styles_share_a_relaxed_arm_swing_at_matching_footfalls() {
    // Each walk starts on a different foot phase to suit its idle. Align by heel strike.
    let walks = bundled_walks().map(|clip| {
        let n = clip.max_frame();
        let height = |f| clip.get_bone_transform("左足ＩＫ", f, 0.0).translation.y;
        let landing = (0..n).find(|&f| height(f) == 0.0 && height((f + n - 1) % n) > 0.0)
            .expect("left heel strike");
        (clip, landing, n)
    });
    for side in ["左", "右"] {
        for joint in ["肩", "腕", "ひじ", "手首", "中指１", "小指２"] {
            let name = format!("{side}{joint}");
            let mut reference = None;
            for (clip, start, period) in &walks {
                assert!(clip.contains_bone_track(&name), "{name}");
                let length = *period as f32;
                let swing = [0, 1, 2, 3].map(|quarter| {
                    let frame = (*start as f32 + quarter as f32 * length / 4.0) % length;
                    clip.get_bone_transform(&name, frame as u32, frame.fract()).orientation
                });
                if joint == "腕" {
                    assert!(swing[0].dot(swing[2]).abs() < 0.99, "static {name}");
                }
                for (actual, expected) in swing.iter().zip(reference.get_or_insert(swing).iter()) {
                    assert!(actual.dot(*expected).abs() > 0.999, "{name} at period {period}");
                }
            }
        }
    }
}

#[test]
fn idle_presets_loop_with_planted_feet_and_distinct_arm_poses() {
    let clips: [&[u8]; 3] = [
        include_bytes!("../../../../../common/src/main/resources/assets/mmdskin/default_anim/idle.vmd"),
        include_bytes!("../../../../../common/src/main/resources/assets/mmdskin/default_anim/idle_cute.vmd"),
        include_bytes!("../../../../../common/src/main/resources/assets/mmdskin/default_anim/idle_mature.vmd"),
    ];
    let mut arms: Vec<Quat> = Vec::new();
    for (style, bytes) in clips.into_iter().enumerate() {
        let clip = VmdAnimation::load_from_bytes(bytes).unwrap();
        assert_eq!(clip.max_frame(), 270);
        assert!(clip.contains_morph_track("mmd:口角上げ"));
        for name in clip.morph_track_names() {
            assert!(name.starts_with("mmd:"));
            let first = clip.get_morph_weight(&name, 0, 0.0);
            let last = clip.get_morph_weight(&name, clip.max_frame(), 0.0);
            assert_eq!(first, last, "expression seam: {name}");
        }
        for name in ["左足ＩＫ", "右足ＩＫ", "頭", "右腕", "左腕", "左手首", "右手首"] {
            assert!(clip.contains_bone_track(name), "missing {name}");
        }
        for name in clip.bone_track_names() {
            let start = clip.get_bone_transform(&name, 0, 0.0);
            let mut prev = start;
            for frame in 1..=clip.max_frame() {
                let pose = clip.get_bone_transform(&name, frame, 0.0);
                assert!(pose.translation.distance(prev.translation) < 0.03, "{name} at {frame}");
                assert!(pose.orientation.dot(prev.orientation).abs() > 0.9998, "{name} at {frame}");
                if name.ends_with("足ＩＫ") {
                    // Constant sole offsets compensate the crossed stance's ankle roll.
                    let sole_y = match (style, name.as_str()) {
                        (0, "左足ＩＫ") => 0.015,
                        (0, "右足ＩＫ") => 0.004,
                        _ => 0.0,
                    };
                    assert!((pose.translation.y - sole_y).abs() < 1e-5);
                    assert!(pose.translation.distance(start.translation) < 1e-5);
                    assert!(pose.orientation.dot(start.orientation).abs() > 0.99999);
                }
                prev = pose;
            }
            assert!(start.translation.distance(prev.translation) < 1e-5, "{name}");
            assert!(start.orientation.dot(prev.orientation).abs() > 0.99999, "{name}");
        }
        let arm = clip.get_bone_transform("右腕", 0, 0.0).orientation;
        assert!(arms.iter().all(|other| other.dot(arm).abs() < 0.98));
        arms.push(arm);
    }
}

#[test]
fn cheek_gesture_clears_the_chin_only_for_its_own_idle_layer() {
    use crate::skeleton::BoneLink;

    let cute = Arc::new(VmdAnimation::load_from_bytes(include_bytes!(
        "../../../../../common/src/main/resources/assets/mmdskin/default_anim/idle_cute.vmd"
    )).unwrap());
    let plain = Arc::new(VmdAnimation::load_from_bytes(include_bytes!(
        "../../../../../common/src/main/resources/assets/mmdskin/default_anim/idle.vmd"
    )).unwrap());
    let sample = |clip: &Arc<VmdAnimation>, mode, pitch: f32, overlay| {
        let mut model = crate::model::MmdModel::new();
        model.bone_manager.add_bone(BoneLink::new("右ひじ".into()));
        model.bone_manager.build_hierarchy();
        model.locomotion_input.mode = mode;
        model.transition_layer_to(0, Some(Arc::clone(clip)), 0.0);
        if overlay {
            model.transition_layer_to(1, Some(Arc::clone(&plain)), 0.0);
        }
        model.set_head_angle(pitch.to_radians(), 0.0, 0.0);
        model.tick_animation_no_skinning(0.0);
        model.bone_manager.get_bone(0).unwrap().animation_rotate
    };
    let neutral = sample(&cute, 1, 0.0, false);
    let angle = |pitch| neutral.angle_between(sample(&cute, 1, pitch, false)).to_degrees().abs();
    assert!(angle(-30.0) < 0.1);
    assert!((2.0..7.0).contains(&angle(25.0)));
    assert!((15.0..20.0).contains(&angle(50.0)));
    assert!(neutral.dot(sample(&cute, 0, 50.0, false)).abs() > 0.99999);
    for (clip, overlay) in [(&plain, false), (&cute, true)] {
        let level = sample(clip, 1, 0.0, overlay);
        assert!(level.dot(sample(clip, 1, 50.0, overlay)).abs() > 0.99999);
    }
}

fn long_leg_model() -> crate::model::MmdModel {
    use crate::skeleton::{BoneLink, IkConfig, IkLink};

    // Use long legs so a transition that drops the stride scale on frame one is observable.
    let mut model = crate::model::MmdModel::new();
    let bones = &mut model.bone_manager;
    bones.add_bone(BoneLink::new("センター".into()));
    for (side, x) in [("左", 0.9), ("右", -0.9)] {
        let hip = bones.bone_count() as i32;
        for (name, parent, y) in [("足", 0, 12.0), ("ひざ", hip, 6.5), ("足首", hip + 1, 1.0)] {
            let mut bone = BoneLink::new(format!("{side}{name}"));
            bone.parent_index = parent;
            bone.initial_position = Vec3::new(x, y, 0.0);
            bones.add_bone(bone);
        }
        let mut control = BoneLink::new(format!("{side}足ＩＫ"));
        control.initial_position = Vec3::new(x, 1.0, 0.0);
        control.ik_config = Some(IkConfig {
            target_bone: hip + 2,
            iterations: 4,
            limit_angle: 1.0,
            links: [hip + 1, hip].map(|bone_index| IkLink {
                bone_index,
                has_limits: false,
                limit_min: Vec3::ZERO,
                limit_max: Vec3::ZERO,
            }).to_vec(),
        });
        bones.add_bone(control);
    }
    bones.build_hierarchy();
    model
}

#[test]
fn sprint_to_crouch_walk_waits_for_landing_and_deceleration_to_lock_the_foot() {
    for (run, low) in bundled_styles("sprint").into_iter().zip(bundled_styles("crouch_walk")) {
        let mut model = long_leg_model();
        model.locomotion_input = LocomotionInput {
            mode: 3,
            grounded: true,
            terrain: true,
            scale: 0.09,
            surfaces: vec![[-3.0, -1.0, -3.0, 3.0, 0.0, 3.0]],
            ..Default::default()
        };
        model.transition_layer_to(0, Some(run), 0.0);
        model.animation_layer_manager.set_layer_loop(0, true);
        let mut planted = false;
        let mut z = 0.0_f32;
        for frame in -60_i64..50 {
            if frame == 0 {
                model.transition_layer_to(0, Some(Arc::clone(&low)), 0.25);
                model.animation_layer_manager.set_layer_loop(0, true);
                model.locomotion_input.mode = 2;
            }
            let speed = 1.295 + 4.317 * 0.546_f32.powi((frame.max(0) / 3) as i32);
            z += speed / 60.0;
            let loc = model.locomotion_input_mut();
            loc.frame = frame + 61;
            loc.tick = (frame + 60) / 3;
            loc.block.z = z.floor() as i32;
            loc.origin.z = z.fract();
            loc.entity = loc.origin;
            loc.movement.z = speed / 20.0;
            model.tick_animation_no_skinning(1.0 / 60.0);
            if frame >= 0 {
                for foot in &model.locomotion.feet {
                    assert!(!foot.releasing, "premature release on frame {frame}");
                    if frame < 3 {
                        assert!(foot.anchor.is_none(), "locked at sprint speed on frame {frame}");
                    }
                    planted |= foot.anchor.is_some();
                }
            }
        }
        assert!(planted, "did not regain foot contact after decelerating");
    }
}

#[test]
fn walk_to_idle_blends_the_retargeted_swing_foot_all_the_way_to_rest() {
    let mut model = long_leg_model();
    let bones = &model.bone_manager;
    let walk = VmdAnimation::load_from_bytes(include_bytes!(
        "../../../../../common/src/main/resources/assets/mmdskin/default_anim/walk.vmd"
    )).unwrap();
    let idle = VmdAnimation::load_from_bytes(include_bytes!(
        "../../../../../common/src/main/resources/assets/mmdskin/default_anim/idle.vmd"
    )).unwrap();
    let foot = "左足ＩＫ";
    let index = bones.find_bone_by_name(foot).unwrap();
    let rest = bones.get_bone(index).unwrap().initial_position;
    let lift = |frame| walk.get_bone_transform(foot, frame, 0.0).translation.y;
    let peak = (0..walk.max_frame()).max_by(|&a, &b| lift(a).total_cmp(&lift(b))).unwrap();
    let authored = lift(peak);
    let end = rest + idle.get_bone_transform(foot, 0, 0.0).translation;
    model.locomotion_input = LocomotionInput {
        mode: 2,
        grounded: true,
        terrain: true,
        scale: 0.09,
        surfaces: vec![[-3.0, -1.0, -3.0, 3.0, 0.0, 3.0]],
        ..Default::default()
    };
    model.transition_layer_to(0, Some(Arc::new(walk)), 0.0);
    model.seek_layer(0, peak as f32);
    model.tick_animation_no_skinning(0.0);
    let start = model.bone_manager.get_global_transform(index).w_axis.truncate();
    assert!(start.y - rest.y > authored * 1.1);
    model.transition_layer_to(0, Some(Arc::new(idle)), 0.25);
    model.locomotion_input.mode = 1;
    for frame in 1..=15 {
        model.locomotion_input.frame += 1;
        model.tick_animation_no_skinning(1.0 / 60.0);
        let t = frame as f32 / 15.0;
        let blend = t * t * (3.0 - 2.0 * t);
        let mut expected = start.lerp(end, blend);
        // Only the lateral axis detours on the way to the crossed-foot stance.
        expected.x += 0.32 * 4.0 * blend * (1.0 - blend);
        if frame == 15 {
            // Once blending ends, the flat terrain solver sets the ankle to rest height.
            expected.y = rest.y;
        }
        let actual = model.bone_manager.get_global_transform(index).w_axis.truncate();
        assert!(actual.distance(expected) < 0.012, "frame {frame}: {actual} vs {expected}");
    }
}

#[test]
fn stride_scale_adapts_to_leg_reach_and_caps_world_extent_to_one_block_per_foot() {
    // Reference model (Grass Wonder, reach = 8.92) keeps 1.0x stride.
    assert!((stride_scale_for(8.92, 0.09, 7.30, 3) - 1.0).abs() < 1e-3);
    // Tall HSR model (Zhenzhu, reach = 10.61) scales stride proportionally (~1.19x).
    let zhenzhu = stride_scale_for(10.61, 0.09, 7.30, 3);
    assert!((zhenzhu - 10.61 / 8.92).abs() < 1e-3);
    assert!(7.30 * zhenzhu * 0.09 <= MAX_FOOT_EXTENT_BLOCKS + 1e-4);
    // Large model scale still caps each foot to <= 1.0 block from origin (<= 2.0 blocks total).
    let huge_scale = stride_scale_for(12.5, 0.16, 7.30, 3);
    assert!(7.30 * huge_scale * 0.16 <= MAX_FOOT_EXTENT_BLOCKS + 1e-4);
    // Short / chibi model scales stride down proportionally.
    let chibi = stride_scale_for(6.0, 0.09, 7.30, 3);
    assert!((chibi - 6.0 / 8.92).abs() < 1e-3);
}

#[test]
fn flat_ground_walk_and_sprint_track_ground_without_early_release_or_crouch() {
    let fixtures = [
        "../run/3d-skin/EntityPlayer/grasswonder/1011_Grass Wonder.pmx",
        "../run/3d-skin/EntityPlayer/teio/1003_Tokai Teio.pmx",
        "../neoforge/run/client/3d-skin/EntityPlayer/TDA 方舟指令[乐正绫][蝶律] Ver 1.00/TDA 方舟指令[乐正绫][蝶律] Ver 1.00.pmx",
        "D:/minecraft/.minecraft/versions/1.21.1-NeoForge_21.1.252/3d-skin/EntityPlayer/真珠_眼部修复/星穹铁道—真珠2.pmx",
    ];
    let [walk, cute, mature] = bundled_walks();
    let [sprint, short_run, long_run] = bundled_styles("sprint");
    let [low, short_low, long_low] = bundled_styles("crouch_walk");
    let mut cfg = crate::physics::get_config();
    cfg.foot_ik_enabled = true;
    crate::physics::set_config(cfg);

    let mut failures = Vec::new();
    for (label, mode, speed_mps, clip) in [
        ("walk", 2, 4.317_f32, &walk),
        ("walk_cute", 2, 4.317_f32, &cute),
        ("walk_mature", 2, 4.317_f32, &mature),
        ("sprint", 3, 5.612_f32, &sprint),
        ("sprint_cute", 3, 5.612_f32, &short_run),
        ("sprint_mature", 3, 5.612_f32, &long_run),
        ("crouch_walk", 2, 1.295_f32, &low),
        ("crouch_walk_cute", 2, 1.295_f32, &short_low),
        ("crouch_walk_mature", 2, 1.295_f32, &long_low),
    ] {
        for rel_path in fixtures {
            let pmx_path = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join(rel_path);
            if !pmx_path.exists() {
                continue;
            }
            let mut model = crate::model::load_pmx(&pmx_path).expect("load fixture pmx");
            model
                .animation_layer_manager
                .set_layer_animation(0, Some(Arc::clone(clip)));
            model.animation_layer_manager.set_layer_loop(0, true);
            model.animation_layer_manager.get_layer_mut(0).unwrap().play();

            let dt = 1.0_f32 / 60.0;
            let mut world_z = 0.0_f64;
            let mut early_releases = 0usize;
            let mut max_pelvis_dip = 0.0_f32;
            let mut max_planted_slip = 0.0_f64;
            let mut prev_planted = [None::<DVec3>; 2];
            let mut sprint_lean_sum = 0.0_f32;
            let mut sprint_lean_count = 0usize;
            let mut min_foot_z_blocks = f32::INFINITY;
            let mut max_foot_z_blocks = f32::NEG_INFINITY;

            for step in 0..120 {
                world_z += f64::from(speed_mps * dt);
                let block_z = world_z.floor() as i32;
                let rel_z = (world_z - f64::from(block_z)) as f32;
                let loc = model.locomotion_input_mut();
                loc.mode = mode;
                loc.grounded = true;
                loc.terrain = true;
                loc.tick = (step / 3) as i64;
                loc.frame = step as i64 + 1;
                loc.world = 1;
                loc.block = IVec3::new(0, 0, block_z);
                loc.origin = Vec3::new(0.0, 0.0, rel_z);
                loc.entity = loc.origin;
                loc.movement = Vec3::new(0.0, 0.0, speed_mps / 20.0);
                loc.yaw = 0.0;
                loc.scale = 0.09;
                loc.surfaces = vec![[-3.0, -1.0, -3.0, 3.0, 0.0, 3.0]];

                model.tick_animation_no_skinning(dt);

                if step >= 10 {
                    for side in 0..2 {
                        if model.locomotion.feet[side].releasing {
                            early_releases += 1;
                        }
                        let ankle_name = if side == 0 { "左足首" } else { "右足首" };
                        let ankle_idx = model.bone_manager.find_bone_by_name(ankle_name).unwrap();
                        let ankle_pos = model
                            .bone_manager
                            .get_global_transform(ankle_idx)
                            .w_axis
                            .truncate();
                        let foot_z_blocks = ankle_pos.z * model.locomotion_input.scale;
                        min_foot_z_blocks = min_foot_z_blocks.min(foot_z_blocks);
                        max_foot_z_blocks = max_foot_z_blocks.max(foot_z_blocks);
                        let world_ankle = model.locomotion_input.to_world(ankle_pos);
                        if model.locomotion.feet[side].anchor.is_some()
                            && model.locomotion.feet[side].weight >= 0.99
                        {
                            if let Some(prev) = prev_planted[side] {
                                let slip = (world_ankle - prev).xz().length();
                                max_planted_slip = max_planted_slip.max(slip);
                            }
                            prev_planted[side] = Some(world_ankle);
                        } else {
                            prev_planted[side] = None;
                        }
                    }
                    max_pelvis_dip = max_pelvis_dip.max(model.locomotion.pelvis.abs());
                    if mode == 3 {
                        let l_hip = model.bone_manager.find_bone_by_name("左足").unwrap();
                        let r_hip = model.bone_manager.find_bone_by_name("右足").unwrap();
                        let neck_idx = model.bone_manager.find_bone_by_name("首").unwrap();
                        let hip_mid = 0.5
                            * (model.bone_manager.get_global_transform(l_hip).w_axis.truncate()
                                + model.bone_manager.get_global_transform(r_hip).w_axis.truncate());
                        let neck = model.bone_manager.get_global_transform(neck_idx).w_axis.truncate();
                        let lean_deg = (neck.z - hip_mid.z).atan2(neck.y - hip_mid.y).to_degrees();
                        sprint_lean_sum += lean_deg;
                        sprint_lean_count += 1;
                    }
                }
            }
            let avg_lean_opt =
                (mode == 3).then(|| sprint_lean_sum / sprint_lean_count as f32);
            if mode == 3 {
                // 从直立姿态起跑，混合过程不能被当成持续的前倾不足。
                let idle = VmdAnimation::load_from_bytes(include_bytes!(concat!(
                    env!("CARGO_MANIFEST_DIR"),
                    "/../common/src/main/resources/assets/mmdskin/default_anim/idle.vmd"
                ))).unwrap();
                model.transition_layer_to(0, Some(Arc::new(idle)), 0.0);
                model.locomotion_input_mut().mode = 1;
                model.locomotion_input_mut().movement = Vec3::ZERO;
                for _ in 0..30 {
                    model.locomotion_input_mut().frame += 1;
                    model.tick_animation_no_skinning(dt);
                }
                model.transition_layer_to(0, Some(Arc::clone(clip)), 0.25);
                model.locomotion_input_mut().mode = mode;
                model.locomotion_input_mut().movement = Vec3::Z * (speed_mps / 20.0);
                for step in 0..30 {
                    model.locomotion_input_mut().frame += 1;
                    model.tick_animation_no_skinning(dt);
                    if step < 13 {
                        assert!(model.locomotion.lean_delta.abs() < 0.2, "{rel_path}: frame {step}");
                    }
                    let pos = |name| {
                        let index = model.bone_manager.find_bone_by_name(name).unwrap();
                        model.bone_manager.get_global_transform(index).w_axis.truncate()
                    };
                    let torso = pos("首") - (pos("左足") + pos("右足")) * 0.5;
                    let lean = torso.z.atan2(torso.y).to_degrees();
                    assert!(lean < 34.0, "{rel_path}: frame {step} lean={lean}");
                }
            }
            failures.push((
                label,
                rel_path,
                avg_lean_opt,
                early_releases,
                max_pelvis_dip,
                max_planted_slip,
                min_foot_z_blocks,
                max_foot_z_blocks,
            ));
        }
    }
    for (
        label,
        rel_path,
        avg_lean_opt,
        early_releases,
        max_pelvis_dip,
        max_planted_slip,
        min_foot_z_blocks,
        max_foot_z_blocks,
    ) in failures
    {
        if let Some(avg_lean) = avg_lean_opt {
            assert!(
                (23.0..=31.0).contains(&avg_lean),
                "{label} on {rel_path}: expected 23..31 deg whole-body hip->neck lean, got {avg_lean:.1} deg"
            );
        }
        assert!(
            min_foot_z_blocks >= -MAX_FOOT_EXTENT_BLOCKS - 0.02
                && max_foot_z_blocks <= MAX_FOOT_EXTENT_BLOCKS + 0.02,
            "{label} on {rel_path}: foot Z extent [{min_foot_z_blocks:.2}, {max_foot_z_blocks:.2}] exceeded ±{MAX_FOOT_EXTENT_BLOCKS} block cap"
        );
        assert_eq!(
            early_releases, 0,
            "{label} on {rel_path}: feet released anchor prematurely on flat ground"
        );
        assert!(
            max_pelvis_dip < 0.025,
            "{label} on {rel_path}: unexpected flat-ground pelvis crouch: {max_pelvis_dip:.4}m"
        );
        assert!(
            max_planted_slip < 0.012,
            "{label} on {rel_path}: planted foot slipped {max_planted_slip:.4}m per frame"
        );
    }
}

#[test]
fn stopping_blends_height_correction_with_pose_even_when_interrupted() {
    let mut state = LocomotionState {
        lean_delta: -12.0,
        ..Default::default()
    };
    state.capture_transition_lean();
    state.blend_transition_lean(0.25);
    assert_eq!(state.lean_delta, -9.0);
    state.blend_transition_lean(0.5);
    assert_eq!(state.lean_delta, -6.0);
    state.capture_transition_lean();
    state.blend_transition_lean(0.5);
    assert_eq!(state.lean_delta, -3.0);
    state.clear_terrain();
    state.blend_transition_lean(0.75);
    assert_eq!(state.lean_delta, 0.0);
}

#[test]
fn sprint_lean_reduces_smoothly_for_tall_and_upscaled_models() {
    let target_deg = |head_height: f32, avg_reach: f32, scale: f32| {
        let (hf, pf) = lean_factors(head_height, avg_reach, scale);
        SPRINT_LEAN_DEG * (hf * pf).clamp(0.45, 1.06)
    };
    let std_lean = target_deg(REF_BODY_HEIGHT, REF_LEG_REACH, 0.09);
    let tall_lean = target_deg(24.0, REF_LEG_REACH * (24.0 / REF_BODY_HEIGHT), 0.09);
    let giant_lean = target_deg(32.0, REF_LEG_REACH * (32.0 / REF_BODY_HEIGHT), 0.09);
    let upscaled_lean = target_deg(REF_BODY_HEIGHT, REF_LEG_REACH, 0.18);

    assert!((std_lean - 28.0).abs() < 0.2, "std_lean={std_lean}");
    assert!(
        tall_lean < std_lean - 5.0 && tall_lean > 17.0,
        "unexpected tall model lean: {tall_lean}"
    );
    assert!(
        giant_lean < tall_lean - 2.5 && giant_lean > 13.0,
        "unexpected giant model lean: {giant_lean}"
    );
    assert!(
        (upscaled_lean - giant_lean).abs() < 0.5,
        "upscaled 2x model ({upscaled_lean}) should match 2x tall rig ({giant_lean})"
    );
}

#[test]
fn adapt_body_lean_applies_smaller_lean_to_tall_skeleton() {
    use crate::skeleton::BoneLink;

    let build_rig = |height_scale: f32| {
        let mut bones = BoneManager::new();
        let mut center = BoneLink::new("センター".to_string());
        center.initial_position = Vec3::new(0.0, 9.0 * height_scale, 0.0);
        bones.add_bone(center); // 0

        let mut upper = BoneLink::new("上半身".to_string());
        upper.parent_index = 0;
        upper.initial_position = Vec3::new(0.0, 10.5 * height_scale, 0.0);
        bones.add_bone(upper); // 1

        let mut neck = BoneLink::new("首".to_string());
        neck.parent_index = 1;
        neck.initial_position = Vec3::new(0.0, 14.8 * height_scale, 0.0);
        bones.add_bone(neck); // 2

        let mut head = BoneLink::new("頭".to_string());
        head.parent_index = 2;
        head.initial_position = Vec3::new(0.0, REF_BODY_HEIGHT * height_scale, 0.0);
        bones.add_bone(head); // 3

        let mut l_hip = BoneLink::new("左足".to_string());
        l_hip.parent_index = 0;
        l_hip.initial_position = Vec3::new(0.9, 9.0 * height_scale, 0.0);
        bones.add_bone(l_hip); // 4

        let mut r_hip = BoneLink::new("右足".to_string());
        r_hip.parent_index = 0;
        r_hip.initial_position = Vec3::new(-0.9, 9.0 * height_scale, 0.0);
        bones.add_bone(r_hip); // 5

        bones.build_hierarchy();
        bones.compute_animated_transforms(false);

        let (upper_idx, neck_idx, l_hip_idx, r_hip_idx) = (1usize, 2usize, 4usize, 5usize);
        let left = FootRig {
            control: 0,
            hip: l_hip_idx,
            toe: None,
            reach: REF_LEG_REACH * height_scale,
            rest_y: 0.5,
            rest_z_offset: REF_REST_ANKLE_Z_OFFSET,
            control_inherits_center: false,
        };
        let right = FootRig {
            control: 0,
            hip: r_hip_idx,
            toe: None,
            reach: REF_LEG_REACH * height_scale,
            rest_y: 0.5,
            rest_z_offset: REF_REST_ANKLE_Z_OFFSET,
            control_inherits_center: false,
        };
        (bones, left, right, upper_idx, neck_idx, l_hip_idx, r_hip_idx)
    };

    let measure_lean = |height_scale: f32| {
        let (mut bones, left, right, upper_idx, neck_idx, l_hip_idx, r_hip_idx) =
            build_rig(height_scale);
        let mut state = LocomotionState::default();
        let input = LocomotionInput {
            mode: 3,
            grounded: true,
            movement: Vec3::new(0.0, 0.0, 5.612 / 20.0),
            scale: 0.09,
            ..Default::default()
        };
        for _ in 0..45 {
            if let Some(b) = bones.get_bone_mut(upper_idx) {
                b.animation_rotate = Quat::from_rotation_x(35.0_f32.to_radians());
            }
            if let Some(b) = bones.get_bone_mut(neck_idx) {
                b.animation_rotate = Quat::IDENTITY;
            }
            bones.compute_animated_transforms(false);
            state.adapt_body_lean(&input, &mut bones, &left, &right, left.reach, 1.0 / 60.0);
            bones.compute_animated_transforms(false);
        }
        let hip_mid = 0.5
            * (bones.get_global_transform(l_hip_idx).w_axis.truncate()
                + bones.get_global_transform(r_hip_idx).w_axis.truncate());
        let neck_pos = bones.get_global_transform(neck_idx).w_axis.truncate();
        (neck_pos.z - hip_mid.z)
            .atan2(neck_pos.y - hip_mid.y)
            .to_degrees()
    };

    let std_lean = measure_lean(1.0);
    let tall_lean = measure_lean(1.8);
    assert!(
        std_lean > 26.0 && std_lean < 30.0,
        "expected standard rig near 28 deg, got {std_lean:.1}"
    );
    assert!(
        tall_lean < std_lean - 6.0 && tall_lean > 15.0,
        "expected tall rig (1.8x) lean noticeably smaller than standard ({std_lean:.1}), got {tall_lean:.1}"
    );
}
