//! Contact foot placement and visual body height for entity locomotion.

use std::sync::Arc;

use glam::{DVec3, IVec3, Quat, Vec3, Vec3Swizzles};

use crate::animation::{AnimationLayerManager, VmdAnimation};
use crate::skeleton::BoneManager;

pub(crate) const MAX_SURFACES: usize = 256;
const FEET: [[&str; 3]; 2] = [
    ["左足ＩＫ", "左足IK", "左つま先ＩＫ"],
    ["右足ＩＫ", "右足IK", "右つま先ＩＫ"],
];
const STEP_TIME: f32 = 0.125;
const MAX_BODY_OFFSET: f32 = 0.30;
/// Canonical reference rig dimensions (Grass Wonder baseline) used for proportional retargeting.
const REF_LEG_REACH: f32 = 8.92;
const REF_BODY_HEIGHT: f32 = 16.16;
const SPRINT_LEAN_DEG: f32 = 28.0;
const REF_REST_ANKLE_Z_OFFSET: f32 = -0.33;
/// Maximum single-foot horizontal extent from model origin in world blocks (2.0 blocks total span).
const MAX_FOOT_EXTENT_BLOCKS: f32 = 1.0;

#[derive(Default)]
pub(crate) struct LocomotionInput {
    pub mode: i32,
    pub grounded: bool,
    pub terrain: bool,
    pub tick: i64,
    pub frame: i64,
    pub world: i32,
    pub block: IVec3,
    pub origin: Vec3,
    pub entity: Vec3,
    pub movement: Vec3,
    pub yaw: f32,
    pub scale: f32,
    pub surfaces: Vec<[f32; 6]>,
}

impl LocomotionInput {
    pub fn has_terrain(&self) -> bool {
        self.mode != 0 && self.terrain && self.continuous() && !self.surfaces.is_empty()
    }

    fn continuous(&self) -> bool {
        self.mode != 0
            && self.origin.is_finite()
            && self.movement.is_finite()
            && self.movement.x.hypot(self.movement.z) <= 0.85
            && self.movement.y.abs() <= 0.85
            && self.yaw.is_finite()
            && self.entity.is_finite()
            && self.scale.is_finite()
            && self.scale > 0.0001
    }

    fn to_world(&self, model: Vec3) -> DVec3 {
        self.block.as_dvec3() + (self.origin + self.rotate(model) * self.scale).as_dvec3()
    }

    fn model_vector(&self, world: Vec3) -> Vec3 {
        let (sin, cos) = self.yaw.sin_cos();
        Vec3::new(
            cos * world.x + sin * world.z,
            world.y,
            -sin * world.x + cos * world.z,
        ) / self.scale
    }

    fn rotate(&self, model: Vec3) -> Vec3 {
        let (sin, cos) = self.yaw.sin_cos();
        Vec3::new(
            cos * model.x - sin * model.z,
            model.y,
            sin * model.x + cos * model.z,
        )
    }

    /// Test the actual X/Z point against each collision face. A nearby higher box
    /// cannot become the foot's support merely because it intersects a wide probe.
    fn support(&self, world: DVec3, below: f32, above: f32) -> Option<f64> {
        let p = (world - self.block.as_dvec3()).as_vec3();
        self.surfaces
            .iter()
            .filter(|b| p.x >= b[0] && p.x < b[3] && p.z >= b[2] && p.z < b[5])
            .map(|b| b[4])
            .filter(|y| *y >= p.y - below && *y <= p.y + above)
            .max_by(f32::total_cmp)
            .map(|relative_y| f64::from(self.block.y) + f64::from(relative_y))
    }

    fn tread_near_entity(&self, y: f64) -> Option<f64> {
        let direction = Vec3::new(self.movement.x, 0.0, self.movement.z).normalize_or_zero();
        let position = self.block.as_dvec3() + self.entity.as_dvec3();
        let current = DVec3::new(position.x, y, position.z);
        // Step-up can raise the entity when its leading edge touches the riser.
        [0.0, 0.28, -0.28].into_iter().find_map(|offset| {
            self.support(current + (direction * offset).as_dvec3(), 0.035, 0.035)
        })
    }
}

pub(super) struct GroundSupport {
    center: usize,
    rigs: [FootRig; 2],
    body: f32,
}

#[derive(Default)]
pub(super) struct LocomotionState {
    frame: Option<i64>,
    world: i32,
    last_tick: Option<i64>,
    last_origin: DVec3,
    mode: i32,
    rate: Option<f32>,
    gait: Gait,
    tread: Option<(i64, f64)>,
    terrain_tick: Option<i64>,
    step: Option<Step>,
    pelvis: f32,
    stride_scale: f32,
    lean_delta: f32,
    transition_lean: f32,
    feet: [FootContact; 2],
}

impl LocomotionState {
    pub(super) fn begin_frame(&mut self, input: &LocomotionInput, elapsed: f32) -> f32 {
        let previous_frame = self.frame;
        let origin = input.to_world(Vec3::ZERO);
        if !input.continuous()
            || self.world != input.world
            // 客户端同步世界时间时可能回拨一刻，连续渲染的支撑脚应保留原锚点。
            || self
                .last_tick
                .is_some_and(|t| !(-1..=5).contains(&input.tick.saturating_sub(t)))
            || (self.last_tick.is_some() && origin.distance_squared(self.last_origin) > 1.44)
        {
            self.clear_terrain();
            self.rate = None;
        }
        self.frame = Some(input.frame);
        self.world = input.world;
        self.last_tick = input.continuous().then_some(input.tick);
        self.last_origin = origin;
        if previous_frame == Some(input.frame) || !elapsed.is_finite() {
            return 0.0;
        }
        elapsed.clamp(0.0, 0.05)
    }

    pub(super) fn cadence(
        &mut self,
        input: &LocomotionInput,
        layers: &AnimationLayerManager,
        elapsed: f32,
    ) -> Option<(f32, f32)> {
        if self.mode != input.mode {
            self.release_feet();
            self.rate = None;
            self.mode = input.mode;
        }
        if input.mode < 2 {
            self.gait = Gait::default();
            self.stride_scale = 1.0;
            return None;
        }
        let layer = layers.get_layer(0)?;
        let clip = layer.clip()?;
        if self
            .gait
            .clip
            .as_ref()
            .is_none_or(|last| !Arc::ptr_eq(last, clip))
        {
            self.gait = Gait::analyze(clip);
            self.release_feet();
            self.rate = None;
        }
        if !input.continuous() || (!input.grounded && self.descending_tread(input).is_none()) {
            self.rate = None;
            return Some((elapsed, 1.0));
        }
        let speed = input.movement.x.hypot(input.movement.z) * 20.0;
        let stride_scale = if self.stride_scale > 0.1 {
            self.stride_scale
        } else {
            1.0
        };
        let nominal = self
            .gait
            .speed
            .map_or(if input.mode == 2 { 4.3 } else { 5.6 }, |speed| {
                (speed * stride_scale * input.scale).max(0.5)
            });
        // Adapt cadence to movement speed while capping extremes so neither speed
        // potions nor slower custom clips turn into frantic churning.
        let min_rate = if input.mode == 2 { 0.35 } else { 0.45 };
        let target = (speed / nominal).clamp(min_rate, self.max_rate());
        let rate = self
            .rate
            .map_or(target, |old| smooth(old, target, 14.0, elapsed));
        self.rate = Some(rate);
        Some((elapsed, rate))
    }

    fn max_rate(&self) -> f32 {
        if self.mode == 2 { 1.12 } else { 1.60 }
    }

    fn release_feet(&mut self) {
        for foot in &mut self.feet {
            foot.anchor = None;
            foot.releasing = false;
        }
    }

    // 前倾校正在 animation_input_pose 保存之后应用，需以相同的混合权重单独淡出。
    pub(super) fn capture_transition_lean(&mut self) {
        self.transition_lean = self.lean_delta;
    }

    pub(super) fn blend_transition_lean(&mut self, weight: f32) {
        self.lean_delta = self.transition_lean * (1.0 - weight);
    }

    pub(super) fn clear_terrain(&mut self) {
        self.tread = None;
        self.terrain_tick = None;
        self.step = None;
        self.pelvis = 0.0;
        self.lean_delta = 0.0;
        self.transition_lean = 0.0;
        self.feet = [FootContact::default(); 2];
    }

    fn descending_tread(&self, input: &LocomotionInput) -> Option<f64> {
        let (grounded_tick, y) = self.tread?;
        if !input.has_terrain() || input.movement.y > 0.0 || input.tick - grounded_tick > 5 {
            return None;
        }
        let current = input.block.as_dvec3() + input.entity.as_dvec3();
        let point = DVec3::new(current.x, y, current.z);
        let active_tread = self
            .step
            .as_ref()
            .filter(|step| (step.to - y).abs() < 0.01)
            .map(|_| y);
        if input.support(point, 0.035, 0.035).is_some()
            || (active_tread.is_some() && current.y > y + 0.075)
        {
            return active_tread;
        }

        // At walking speed the entity can clear one of the two stair faces before
        // gravity brings it down to that tread. Check the swept path for real faces.
        let horizontal = DVec3::new(
            f64::from(input.movement.x),
            0.0,
            f64::from(input.movement.z),
        );
        let lower = point - DVec3::Y * 0.5;
        [0.0, 0.5, 1.0]
            .into_iter()
            .find_map(|fraction| input.support(lower - horizontal * fraction, 0.05, 0.05))
            .or_else(|| active_tread.filter(|_| current.y >= y - 0.09))
    }

    fn body_offset(&mut self, input: &LocomotionInput, elapsed: f32) -> Option<f32> {
        let descending = (!input.grounded)
            .then(|| self.descending_tread(input))
            .flatten();
        if !input.grounded && descending.is_none() {
            self.clear_terrain();
            return None;
        }
        if self.terrain_tick != Some(input.tick) {
            self.terrain_tick = Some(input.tick);
            let entity_y = f64::from(input.block.y) + f64::from(input.entity.y);
            let support = if input.grounded {
                input.tread_near_entity(entity_y)
            } else {
                descending
            };
            if let Some(tread) = support {
                if let Some((tick, previous)) = self.tread {
                    let height = (tread - previous).abs();
                    let already_targeting = self
                        .step
                        .as_ref()
                        .is_some_and(|s| (s.to - tread).abs() < 0.01);
                    if !already_targeting
                        && input.tick - tick <= 5
                        && (0.45..=0.55).contains(&height)
                        && (descending.is_some()
                            || input.movement.x.hypot(input.movement.z) > 0.004)
                        && (descending.is_some()
                            || input.tread_near_entity(previous).is_some()
                            || (f64::from(input.movement.y.abs()) - height).abs() <= 0.07)
                    {
                        let (from, velocity) =
                            self.step.as_ref().map_or((previous, 0.0), Step::sample);
                        self.step = Some(Step::new(from, tread, velocity));
                    }
                }
                if input.grounded {
                    self.tread = Some((input.tick, tread));
                    if self
                        .step
                        .as_ref()
                        .is_some_and(|s| (s.to - tread).abs() > 0.55)
                    {
                        self.step = None;
                    }
                } else if let Some((grounded_tick, _)) = self.tread {
                    self.tread = Some((grounded_tick, tread));
                }
            }
        }
        let Some(step) = &mut self.step else {
            return Some(0.0);
        };
        step.elapsed = (step.elapsed + elapsed).min(STEP_TIME);
        let base_y = input.to_world(Vec3::ZERO).y;
        let (height, _) = step.sample();
        let raw_offset = (height - base_y) as f32;
        const UNCOMPRESSED_OFFSET: f32 = 0.24;
        let remaining = MAX_BODY_OFFSET - UNCOMPRESSED_OFFSET;
        let magnitude = raw_offset.abs();
        let offset = raw_offset.signum()
            * (magnitude.min(UNCOMPRESSED_OFFSET)
                + remaining * ((magnitude - UNCOMPRESSED_OFFSET).max(0.0) / remaining).tanh());
        if step.elapsed >= STEP_TIME && offset.abs() < 0.0001 {
            self.step = None;
        }
        Some(offset)
    }

    pub(super) fn set_sample_frame(&mut self, layers: &AnimationLayerManager) {
        if let Some(layer) = layers.get_layer(0) {
            self.gait.frame = layer.current_frame();
        }
    }

    pub(super) fn prepare_stride(
        &mut self,
        input: &LocomotionInput,
        bones: &mut BoneManager,
        dt: f32,
    ) -> Option<GroundSupport> {
        let Some(center) = bones
            .find_bone_by_name("センター")
            .or_else(|| bones.find_bone_by_name("グルーブ"))
            .filter(|&index| stable_frame(bones, index))
        else {
            self.clear_terrain();
            return None;
        };
        let [Some(left), Some(right)] = FEET.map(|names| FootRig::find(bones, names, center)) else {
            self.clear_terrain();
            return None;
        };
        let body = self.body_offset(input, dt)?;
        if input.mode >= 2 {
            let avg_reach = 0.5 * (left.reach + right.reach);
            let scale = stride_scale_for(avg_reach, input.scale, self.gait.max_extent_z, input.mode);
            if (self.stride_scale - scale).abs() > 0.02 {
                self.rate = None;
            }
            self.stride_scale = scale;
            let max_model_extent = MAX_FOOT_EXTENT_BLOCKS / input.scale.max(1e-4);
            // Half-compensate rig-specific rest ankle-to-hip Z offset so both touchdown and
            // toe-off stay balanced inside leg reach across different PMX proportions.
            let z_bias = (0.5 * (left.rest_z_offset + right.rest_z_offset)
                - REF_REST_ANKLE_Z_OFFSET)
                .clamp(-0.8, 0.8)
                * 0.5;
            if (scale - 1.0).abs() > 0.01
                || z_bias.abs() > 0.08
                || self.gait.max_extent_z > max_model_extent
            {
                for rig in [&left, &right] {
                    let bone = bones.get_bone_mut(rig.control)?;
                    let mut t = bone.animation_translate * scale;
                    t.z -= z_bias;
                    t.y = t.y.max(0.0);
                    t.x = t.x.clamp(-max_model_extent, max_model_extent);
                    t.z = t.z.clamp(-max_model_extent, max_model_extent);
                    bone.animation_translate = t;
                }
                bones.get_bone_mut(center)?.animation_translate *= scale;
            }
        } else {
            self.stride_scale = 1.0;
        }
        Some(GroundSupport {
            center,
            rigs: [left, right],
            body,
        })
    }

    pub(super) fn apply(
        &mut self,
        input: &LocomotionInput,
        bones: &mut BoneManager,
        dt: f32,
        blending: bool,
        support: GroundSupport,
    ) -> bool {
        let GroundSupport { center, rigs, body } = support;
        let mut lean_applied = false;
        if input.mode >= 2 && input.grounded && !blending {
            let [left, right] = &rigs;
            let avg_reach = 0.5 * (left.reach + right.reach);
            if self.adapt_body_lean(input, bones, left, right, avg_reach, dt) {
                bones.compute_animated_transforms(false);
                lean_applied = true;
            }
        } else {
            // 过渡中只应用上一动作剩余的修正，避免从半混合的姿态估算新动作的前倾。
            if !blending {
                self.lean_delta = smooth(self.lean_delta, 0.0, 14.0, dt);
            }
            if self.lean_delta.abs() >= 0.05 {
                if let Some((pivot, neck)) = lean_bones(bones) {
                    apply_lean(bones, pivot, neck, self.lean_delta);
                    bones.compute_animated_transforms(false);
                    lean_applied = true;
                }
            }
        }
        let ground_y = input.to_world(Vec3::ZERO).y;
        let speed = input.movement.x.hypot(input.movement.z) * 20.0;
        // Sprint momentum can briefly exceed the incoming gait's ground speed.
        // Keep vertical support, but delay a new horizontal anchor until it can hold.
        let outrunning_stride = blending && self.gait.speed.is_some_and(|nominal| {
            speed > nominal * input.scale * self.stride_scale * self.max_rate()
        });
        let goals = [0, 1].map(|side| {
            let rig = &rigs[side];
            let foot = input.to_world(bones.get_global_transform(rig.control).w_axis.truncate());
            let sole = foot - DVec3::Y * f64::from(rig.rest_y * input.scale);
            // 起跑或转入蹲走时，目标轨道可能已着地，但混合后的脚还在空中。
            // 等实际落脚再锁定，避免吸地后立刻超出腿长。
            let height = (sole.y - ground_y).abs();
            let authored_stance = self.gait.stance(side).unwrap_or(height <= 0.065)
                && (!blending || height <= 0.001);
            let hip = input.to_world(bones.get_global_transform(rig.hip).w_axis.truncate());
            let reach = rig.reach * input.scale;
            let surface = input.support(sole, 0.62, if authored_stance { 0.55 } else { 0.28 });
            let terrain_y = surface
                .map(|surface| (surface - sole.y) as f32)
                .unwrap_or(0.0);
            let terrain_y = if authored_stance {
                terrain_y
            } else {
                terrain_y.max(0.0)
            };
            let movable_stance = input.mode >= 2
                && authored_stance
                && speed > 0.16
                && (!outrunning_stride || self.feet[side].anchor.is_some());
            let surface_drop = surface
                .map(|surface| (surface - input.to_world(Vec3::ZERO).y) as f32)
                .unwrap_or(0.0);
            (
                foot,
                hip,
                reach,
                self.feet[side].correction(
                    input,
                    ContactSample {
                        foot,
                        hip,
                        reach,
                        surface,
                        terrain_y,
                        movable_stance,
                        authored_stance,
                        body,
                        dt,
                    },
                ),
                authored_stance,
                surface_drop,
            )
        });

        // Lower the hips only when terrain actually drops or during a step transition;
        // on completely flat ground keep pelvis dip at 0 to avoid vertical micro-jitter.
        let down = goals
            .iter()
            .filter(|goal| goal.4 && (goal.5 < -0.02 || body.abs() > 0.005))
            .map(|&(foot, hip, reach, correction, _, _)| {
                let separation = (hip - foot).as_vec3() + Vec3::Y * body - correction;
                let vertical = (reach * reach - separation.x.powi(2) - separation.z.powi(2))
                    .max(0.0)
                    .sqrt();
                (vertical - separation.y).clamp(-0.15, 0.0)
            })
            .fold(0.0, f32::min);
        self.pelvis = approach(self.pelvis, down, 1.5 * dt);
        let body = Vec3::Y * (body + self.pelvis);
        let mut changed = add_offset(input, bones, center, body);

        for (rig, (foot, hip, reach, correction, _, _)) in rigs.into_iter().zip(goals) {
            let from_hip = (foot - hip).as_vec3() + correction - body;
            let clamped = from_hip.clamp_length_max(reach);
            // Preserve native animation on frames that need no terrain correction.
            let correction = if correction.length_squared() > 1e-8 {
                clamped - (foot - hip).as_vec3() + body
            } else {
                correction
            };
            let foot_offset = correction
                - if rig.control_inherits_center {
                    body
                } else {
                    Vec3::ZERO
                };
            changed |= add_offset(input, bones, rig.control, foot_offset);
            if let Some(toe) = rig.toe {
                let toe_offset = correction
                    - if ancestor(bones, center, toe) {
                        body
                    } else {
                        Vec3::ZERO
                    };
                changed |= add_offset(input, bones, toe, toe_offset);
            }
        }
        changed || lean_applied
    }
}

struct Step {
    from: f64,
    to: f64,
    velocity: f64,
    elapsed: f32,
}

impl Step {
    fn new(from: f64, to: f64, velocity: f64) -> Self {
        let span = to - from;
        let along = (velocity * span.signum()).clamp(0.0, 3.0 * span.abs() / f64::from(STEP_TIME));
        Self {
            from,
            to,
            velocity: along * span.signum(),
            elapsed: 0.0,
        }
    }

    fn sample(&self) -> (f64, f64) {
        const SUBDIVISIONS: f64 = 4.0;
        let t = (f64::from(self.elapsed) / f64::from(STEP_TIME)).clamp(0.0, 1.0);
        let delta = self.to - self.from;
        let tangent = self.velocity * f64::from(STEP_TIME);
        if delta.abs() <= f64::EPSILON {
            return (self.to, 0.0);
        }
        let progress = (3.0 - 2.0 * t) * t * t + (tangent / delta) * t * (1.0 - t).powi(2);
        let layer = (progress * SUBDIVISIONS).clamp(0.0, SUBDIVISIONS);
        let layer_height = delta / SUBDIVISIONS;
        let height = self.from + layer.floor() * layer_height + layer.fract() * layer_height;
        let velocity = (6.0 * t * (1.0 - t) * delta + tangent * (1.0 - t) * (1.0 - 3.0 * t))
            / f64::from(STEP_TIME);
        (height, velocity)
    }
}

#[derive(Default)]
struct Gait {
    clip: Option<Arc<VmdAnimation>>,
    feet: [Option<FootTrack>; 2],
    speed: Option<f32>,
    max_extent_z: f32,
    frame: f32,
}

struct FootTrack {
    name: &'static str,
    contact_height: f32,
}

impl Gait {
    fn analyze(clip: &Arc<VmdAnimation>) -> Self {
        let mut speeds = Vec::new();
        let mut max_extent_z = 0.0_f32;
        let feet = FEET.map(|names| {
            let name = names[..2]
                .iter()
                .copied()
                .find(|name| clip.contains_bone_track(name))?;
            let end = clip.max_frame();
            if end < 2 {
                return None;
            }
            let increment = (end / 1024 + 1).max(1);
            let samples: Vec<_> = (0..=end)
                .step_by(increment as usize)
                .map(|frame| clip.get_bone_transform(name, frame, 0.0).translation)
                .collect();
            if samples.iter().any(|position| !position.is_finite()) {
                return None;
            }
            for p in &samples {
                max_extent_z = max_extent_z.max(p.z.abs());
            }
            let low = samples.iter().map(|p| p.y).fold(f32::INFINITY, f32::min);
            let high = samples
                .iter()
                .map(|p| p.y)
                .fold(f32::NEG_INFINITY, f32::max);
            if high - low < 0.01 {
                return None;
            }
            let contact_height = low + ((high - low) * 0.03).clamp(0.04, 0.12);
            for pair in samples.windows(2) {
                if pair[0].y.max(pair[1].y) <= contact_height {
                    let delta = pair[1] - pair[0];
                    let speed = delta.x.hypot(delta.z) * 30.0 / increment as f32;
                    if speed >= 0.1 {
                        speeds.push(speed);
                    }
                }
            }
            Some(FootTrack {
                name,
                contact_height,
            })
        });
        speeds.sort_unstable_by(f32::total_cmp);
        let speed = speeds
            .get(speeds.len() / 2)
            .copied()
            .filter(|_| speeds.len() >= 2);
        Self {
            clip: Some(Arc::clone(clip)),
            feet,
            speed,
            max_extent_z,
            frame: 0.0,
        }
    }

    fn stance(&self, side: usize) -> Option<bool> {
        let clip = self.clip.as_ref()?;
        let track = self.feet[side].as_ref()?;
        let foot =
            clip.get_bone_transform(track.name, self.frame.floor() as u32, self.frame.fract());
        Some(foot.translation.y <= track.contact_height)
    }
}

#[derive(Clone, Copy, Default)]
struct FootContact {
    anchor: Option<(DVec3, f64)>,
    weight: f32,
    vertical: f32,
    last_correction: Vec3,
    releasing: bool,
}

struct ContactSample {
    foot: DVec3,
    hip: DVec3,
    reach: f32,
    surface: Option<f64>,
    terrain_y: f32,
    movable_stance: bool,
    authored_stance: bool,
    body: f32,
    dt: f32,
}

impl FootContact {
    fn correction(&mut self, input: &LocomotionInput, sample: ContactSample) -> Vec3 {
        let ContactSample {
            foot,
            hip,
            reach,
            surface,
            terrain_y,
            movable_stance,
            authored_stance,
            body,
            dt,
        } = sample;
        if !authored_stance {
            self.releasing = false;
        }
        if dt > 0.0
            && self.anchor.is_none()
            && movable_stance
            && !self.releasing
            && self.weight <= 0.1
        {
            if let Some(surface) = surface {
                let ankle = foot + DVec3::Y * f64::from(terrain_y);
                self.anchor = Some((ankle, surface));
            }
        }
        if let Some((anchor, surface)) = self.anchor {
            let support = input.support(DVec3::new(anchor.x, surface, anchor.z), 0.02, 0.02);
            let offset_hip = hip + DVec3::Y * f64::from(body);
            if !movable_stance
                || support.is_none()
                || anchor.distance(offset_hip) > f64::from(reach + 0.015)
                || (anchor - foot).xz().length() > f64::from((reach * 0.28).min(0.24))
            {
                self.anchor = None;
                self.releasing = authored_stance;
            } else {
                self.last_correction = (anchor - foot).as_vec3();
            }
        }
        let weight_speed = if self.anchor.is_some() { 28.0 } else { 18.0 };
        self.weight = approach(
            self.weight,
            if self.anchor.is_some() { 1.0 } else { 0.0 },
            weight_speed * dt,
        );
        self.vertical = approach(self.vertical, terrain_y, 4.0 * dt);
        (Vec3::Y * self.vertical).lerp(self.last_correction, self.weight)
    }
}

struct FootRig {
    control: usize,
    hip: usize,
    toe: Option<usize>,
    reach: f32,
    rest_y: f32,
    rest_z_offset: f32,
    control_inherits_center: bool,
}

impl FootRig {
    fn find(bones: &BoneManager, names: [&str; 3], center: usize) -> Option<Self> {
        let control = names[..2]
            .iter()
            .find_map(|name| bones.find_bone_by_name(name))?;
        if !stable_frame(bones, control) || !bones.ik_is_enabled(control) {
            return None;
        }
        let bone = bones.get_bone(control)?;
        let config = bone.ik_config.as_ref()?;
        let ankle = bones.get_bone(usize::try_from(config.target_bone).ok()?)?;
        let knee = usize::try_from(ankle.parent_index).ok()?;
        let knee_bone = bones.get_bone(knee)?;
        let hip = usize::try_from(knee_bone.parent_index).ok()?;
        if !ancestor(bones, center, hip)
            || !config
                .links
                .iter()
                .any(|link| link.bone_index == hip as i32)
            || !config
                .links
                .iter()
                .any(|link| link.bone_index == knee as i32)
            || bones.is_physics_bone(knee)
            || !stable_hip_frame(bones, hip)
        {
            return None;
        }
        let hip_bone = bones.get_bone(hip)?;
        let reach = ankle.initial_position.distance(knee_bone.initial_position)
            + knee_bone.initial_position.distance(hip_bone.initial_position);
        if !reach.is_finite() || reach <= 0.0001 {
            return None;
        }
        let toe = bones.find_bone_by_name(names[2]).filter(|&idx| {
            !ancestor(bones, control, idx) && stable_frame(bones, idx) && bones.ik_is_enabled(idx)
        });
        Some(Self {
            control,
            hip,
            toe,
            reach,
            rest_y: bone.initial_position.y,
            rest_z_offset: bone.initial_position.z - hip_bone.initial_position.z,
            control_inherits_center: ancestor(bones, center, control),
        })
    }
}

fn stable_frame(bones: &BoneManager, mut index: usize) -> bool {
    for _ in 0..bones.bone_count() {
        let Some(bone) = bones.get_bone(index) else {
            return false;
        };
        if bones.is_physics_bone(index)
            || bones.external_parents().contains_key(&index)
            || bone.deform_after_physics()
            || bone.is_append_rotate()
            || bone.is_append_translate()
        {
            return false;
        }
        let Ok(parent) = usize::try_from(bone.parent_index) else {
            return true;
        };
        index = parent;
    }
    false
}

/// Like `stable_frame`, but permits pre-physics append-rotate ancestors such as
/// standard MMD waist-cancel bones (`腰キャンセル左/右`) above the hip joint.
fn stable_hip_frame(bones: &BoneManager, mut index: usize) -> bool {
    for _ in 0..bones.bone_count() {
        let Some(bone) = bones.get_bone(index) else {
            return false;
        };
        if bones.is_physics_bone(index)
            || bones.external_parents().contains_key(&index)
            || bone.deform_after_physics()
            || bone.is_append_translate()
        {
            return false;
        }
        let Ok(parent) = usize::try_from(bone.parent_index) else {
            return true;
        };
        index = parent;
    }
    false
}

fn ancestor(bones: &BoneManager, ancestor: usize, mut index: usize) -> bool {
    for _ in 0..bones.bone_count() {
        if ancestor == index {
            return true;
        }
        let Some(parent) = bones
            .get_bone(index)
            .and_then(|bone| usize::try_from(bone.parent_index).ok())
        else {
            break;
        };
        index = parent;
    }
    false
}

fn stride_scale_for(reach: f32, world_scale: f32, max_extent_z: f32, mode: i32) -> f32 {
    if mode < 2
        || !reach.is_finite()
        || reach <= 0.1
        || !world_scale.is_finite()
        || world_scale <= 1e-4
    {
        return 1.0;
    }
    let leg_ratio = (reach / REF_LEG_REACH).clamp(0.55, 1.50);
    // Cap each foot to at most 1.0 block forward/backward from origin (2.0 blocks total span).
    let world_cap = if max_extent_z > 0.1 {
        (MAX_FOOT_EXTENT_BLOCKS / (max_extent_z * world_scale)).clamp(0.40, 1.50)
    } else {
        1.50
    };
    leg_ratio.min(world_cap)
}

fn lean_factors(head_height: f32, avg_reach: f32, scale: f32) -> (f32, f32) {
    let head_height = head_height.max(4.0);
    // Scale-aware effective height relative to canonical 0.09 block scale so both tall PMX
    // rigs and user-upscaled models reduce their forward lean proportionally.
    let effective_height = (head_height * (scale / 0.09).max(0.1)).max(4.0);
    let leg_prop = (avg_reach / head_height) / (REF_LEG_REACH / REF_BODY_HEIGHT);
    let height_factor = (REF_BODY_HEIGHT / effective_height)
        .powf(0.70)
        .clamp(0.45, 1.10);
    let prop_factor = (1.0 / leg_prop.clamp(0.82, 1.22))
        .powf(0.35)
        .clamp(0.90, 1.10);
    (height_factor, prop_factor)
}

fn lean_bones(bones: &BoneManager) -> Option<(usize, usize)> {
    let pivot = bones
        .find_bone_by_name("上半身")
        .or_else(|| bones.find_bone_by_name("腰"))?;
    let neck = bones.find_bone_by_name("首")?;
    (stable_frame(bones, pivot) && stable_frame(bones, neck)).then_some((pivot, neck))
}

fn apply_lean(bones: &mut BoneManager, pivot: usize, neck: usize, delta_deg: f32) {
    let delta = delta_deg.to_radians();
    if let Some(bone) = bones.get_bone_mut(pivot) {
        bone.animation_rotate = Quat::from_rotation_x(delta) * bone.animation_rotate;
    }
    if let Some(bone) = bones.get_bone_mut(neck) {
        bone.animation_rotate = Quat::from_rotation_x(-0.85 * delta) * bone.animation_rotate;
    }
}

impl LocomotionState {
    fn adapt_body_lean(
        &mut self,
        input: &LocomotionInput,
        bones: &mut BoneManager,
        left: &FootRig,
        right: &FootRig,
        avg_reach: f32,
        dt: f32,
    ) -> bool {
        // Pivot on `上半身` when available so hip/leg roots and waist-cancel bones (`腰キャンセル`)
        // remain completely undisturbed and cannot introduce planted-foot slip.
        let Some((pivot, neck)) = lean_bones(bones) else {
            return false;
        };
        let head_height = bones
            .find_bone_by_name("頭")
            .and_then(|idx| bones.get_bone(idx))
            .map(|bone| bone.initial_position.y)
            .or_else(|| bones.get_bone(neck).map(|bone| bone.initial_position.y + 0.8))
            .unwrap_or(REF_BODY_HEIGHT)
            .max(4.0);

        // For sprint, measure the whole torso from hip midpoint to neck.
        // For walk (`mode == 2`), measure `pivot -> neck` relative to rest pose to keep walk intact.
        let base_rest = bones
            .get_bone(pivot)
            .map(|b| b.initial_position)
            .unwrap_or(Vec3::ZERO);
        let neck_rest = bones
            .get_bone(neck)
            .map(|b| b.initial_position)
            .unwrap_or(Vec3::ZERO);
        let hip_mid = 0.5
            * (bones.get_global_transform(left.hip).w_axis.truncate()
                + bones.get_global_transform(right.hip).w_axis.truncate());
        let pivot_pos = bones.get_global_transform(pivot).w_axis.truncate();
        let neck_pos = bones.get_global_transform(neck).w_axis.truncate();
        let dy_upper = neck_pos.y - pivot_pos.y;
        let dy_full = neck_pos.y - hip_mid.y;
        let rest_dy = neck_rest.y - base_rest.y;
        if !dy_upper.is_finite()
            || dy_upper <= 0.25
            || !dy_full.is_finite()
            || dy_full <= 0.25
            || rest_dy <= 0.25
        {
            return false;
        }
        let current_lean_deg = if input.mode == 3 {
            (neck_pos.z - hip_mid.z).atan2(dy_full).to_degrees()
        } else {
            let world_upper = (neck_pos.z - pivot_pos.z).atan2(dy_upper).to_degrees();
            let rest_upper = (neck_rest.z - base_rest.z).atan2(rest_dy).to_degrees();
            world_upper - rest_upper
        };

        let speed = input.movement.x.hypot(input.movement.z) * 20.0;
        let (height_factor, prop_factor) = lean_factors(head_height, avg_reach, input.scale);
        let target_lean_deg = if input.mode == 3 {
            // Scale sprint forward lean down smoothly as effective height grows so tall or
            // upscaled rigs stay balanced instead of pitching forward excessively.
            let body_factor = (height_factor * prop_factor).clamp(0.45, 1.06);
            SPRINT_LEAN_DEG * body_factor * (speed / 5.612).clamp(0.55, 1.06)
        } else {
            // Keep walk posture close to the authored clip; only apply subtle body-proportion tuning.
            let walk_target = 8.0 * height_factor * prop_factor * (speed / 4.317).clamp(0.45, 1.08);
            current_lean_deg + (walk_target - current_lean_deg).clamp(-3.0, 3.0) * 0.4
        };
        let lever_gain = if input.mode == 3 {
            ((neck_pos - hip_mid).length() / (neck_pos - pivot_pos).length()).clamp(1.0, 1.45)
        } else {
            1.0
        };
        let desired_delta = ((target_lean_deg - current_lean_deg) * lever_gain).clamp(-28.0, 22.0);
        // 跑步只追踪平均姿态，保留每次蹬地时模板中的俯仰变化。
        let response = if input.mode == 3 { 5.0 } else { 10.0 };
        self.lean_delta = smooth(self.lean_delta, desired_delta, response, dt);
        if self.lean_delta.abs() < 0.05 {
            return false;
        }
        apply_lean(bones, pivot, neck, self.lean_delta);
        true
    }
}

fn add_offset(
    input: &LocomotionInput,
    bones: &mut BoneManager,
    index: usize,
    offset: Vec3,
) -> bool {
    if !offset.is_finite() || offset.length_squared() < 1e-8 {
        return false;
    }
    let bone = bones
        .get_bone_mut(index)
        .expect("validated locomotion bone");
    bone.terrain_translate = bone
        .parent_to_world
        .inverse()
        .transform_vector3(input.model_vector(offset));
    true
}

fn approach(value: f32, target: f32, limit: f32) -> f32 {
    value + (target - value).clamp(-limit, limit)
}

fn smooth(value: f32, target: f32, speed: f32, dt: f32) -> f32 {
    value + (target - value) * (1.0 - (-speed * dt).exp())
}

impl super::MmdModel {
    pub(crate) fn locomotion_diagnostic(&mut self) -> String {
        if self.locomotion_input.mode < 1 {
            return String::new();
        }
        let eye = self.get_first_person_camera_anchor_position();
        let input = &self.locomotion_input;
        let center_delta = self
            .bone_manager
            .find_bone_by_name("センター")
            .or_else(|| self.bone_manager.find_bone_by_name("グルーブ"))
            .and_then(|index| self.bone_manager.get_bone(index))
            .map_or(0.0, |bone| {
                bone.parent_to_world
                    .transform_vector3(bone.terrain_translate)
                    .y
                    * input.scale
            });
        let ankle = |side: usize| {
            FEET[side][..2]
                .iter()
                .find_map(|name| self.bone_manager.find_bone_by_name(name))
                .and_then(|control| self.bone_manager.get_bone(control)?.ik_config.as_ref())
                .and_then(|ik| usize::try_from(ik.target_bone).ok())
                .and_then(|idx| self.rendered_bone_position(idx))
                .map(|position| input.to_world(position).to_array())
        };
        let origin = input.to_world(Vec3::ZERO);
        let state = &self.locomotion;
        format!(
            "[MMD locomotion] model={} frame={} tick={} mode={} terrain={} grounded={} surfaces={} entity_y={:.4} model_y={:.4} eye_y={:.4} target_tread={:?} left_ankle={:?} right_ankle={:?} left_planted={} right_planted={} rate={:.3} origin_x={:.5} origin_z={:.5} left_early_release={} right_early_release={}",
            self.name, input.frame, input.tick, input.mode, input.terrain, input.grounded, input.surfaces.len(),
            f64::from(input.block.y) + f64::from(input.entity.y), origin.y + f64::from(center_delta),
            input.to_world(eye).y, state.step.as_ref().map(|step| step.to),
            ankle(0), ankle(1), state.feet[0].anchor.is_some(), state.feet[1].anchor.is_some(),
            state.rate.unwrap_or(1.0), origin.x, origin.z,
            state.feet[0].releasing, state.feet[1].releasing,
        )
    }
}

#[cfg(test)]
mod tests;
