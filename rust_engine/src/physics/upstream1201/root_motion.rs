//! 从世界空间的连续采样估计模型参考系的加速度，单独保留原有的匀速拖拽。
use glam::{Mat3, Mat4, Vec3};

#[derive(Default)]
pub(super) struct RootMotion {
    previous: Option<(Vec3, Vec3)>,
    velocity: Vec3,
    yaw_rate: f32,
}

#[derive(Default)]
pub(super) struct MotionForces {
    pub world_velocity: Vec3,
    pub drag: Vec3,
    linear: Vec3,
    angular: f32,
    outward: f32,
}

impl RootMotion {
    pub fn sample(&mut self, transform: Mat4, dt: f32, strength: f32, scale: f32) -> MotionForces {
        if !transform.is_finite() || !dt.is_finite() || dt <= 0.0 {
            *self = Self::default();
            return MotionForces::default();
        }
        let position = transform.w_axis.truncate();
        let right = transform.x_axis.truncate();
        let Some((last, old_right)) = self.previous.replace((position, right)) else {
            return MotionForces::default();
        };
        let velocity = (position - last) / dt;
        // 用两个朝向的夹角取最短转向，避免 ±π 换向处的整圈跳变。
        let yaw = (old_right.x * right.z - old_right.z * right.x)
            .atan2(old_right.x * right.x + old_right.z * right.z);
        if velocity.length_squared() > 20.0_f32.powi(2) || yaw.abs() > 1.5 || !yaw.is_finite() {
            self.velocity = Vec3::ZERO;
            self.yaw_rate = 0.0;
            return MotionForces::default();
        }

        // 对世界速度做低通再求差，匀速转身时不会重复计入坐标系旋转。
        let blend = 1.0 - (-dt / 0.085).exp();
        let dv = (velocity - self.velocity) * blend;
        let dw = ((yaw / dt).clamp(-8.0, 8.0) - self.yaw_rate) * blend;
        self.velocity += dv;
        self.yaw_rate += dw;

        let to_local = Mat3::from_mat4(transform).transpose();
        let opposite = |v| (to_local * v) * Vec3::new(-1.0, -1.0, 1.0);
        let strength = if strength.is_finite() {
            strength.max(0.0)
        } else {
            0.0
        };
        MotionForces {
            world_velocity: velocity,
            drag: opposite(velocity) * strength,
            // 方块转模型单位只用于速度变化项。部分跟随根节点，避免游戏瞬时起停拉直整条链。
            linear: (opposite(dv / dt) * (0.08 * strength / scale.max(1e-4)))
                .clamp_length_max(16.0),
            angular: (dw / dt + self.yaw_rate) * strength,
            outward: self.yaw_rate.powi(2) * strength,
        }
    }
}

impl MotionForces {
    pub fn active(&self) -> bool {
        self.drag.length_squared()
            + self.linear.length_squared()
            + self.angular.powi(2)
            + self.outward.powi(2)
            > 1e-8
    }

    pub fn at(&self, center: Vec3) -> Vec3 {
        let radius = Vec3::new(center.x, 0.0, center.z);
        let tangent = Vec3::Y.cross(radius);
        (self.linear - self.angular * tangent + self.outward * radius).clamp_length_max(80.0)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn start_and_stop_give_opposite_impulses_but_not_teleports() {
        for fps in [30.0, 60.0, 144.0] {
            let mut motion = RootMotion::default();
            let mut x = 0.0;
            let mut sample = |speed| {
                x += speed / fps;
                motion.sample(Mat4::from_translation(Vec3::X * x), 1.0 / fps, 0.3, 0.09)
            };
            assert!(!sample(0.0).active());
            assert!(sample(5.6).at(Vec3::ZERO).x < -10.0);
            for _ in 0..fps as usize {
                sample(5.6);
            }
            let steady = sample(5.6);
            assert!(steady.at(Vec3::ZERO).length() < 0.01);
            assert!((steady.drag.x + 1.68).abs() < 0.001);
            assert!(sample(0.0).at(Vec3::ZERO).x > 10.0);
            assert!(!sample(100.0).active());
            assert!(!sample(0.0).active());
        }
    }

    #[test]
    fn yaw_wrap_follows_short_arc_and_ignores_discontinuities() {
        let mut motion = RootMotion::default();
        // Minecraft 的正 yaw 在右手模型空间是负 Y 旋转。
        let mut turn = |degrees: f32, strength| {
            motion.sample(
                Mat4::from_rotation_y(-degrees.to_radians()),
                1.0 / 60.0,
                strength,
                0.09,
            )
        };
        assert!(!turn(179.0, 0.3).active());
        let wrapped = turn(-179.0, 0.3);
        assert!(wrapped.at(Vec3::Z).x < -1.0);
        assert!(wrapped.at(-Vec3::Z).x > 1.0);
        assert_eq!(wrapped.at(Vec3::Y), Vec3::ZERO);
        assert!(!turn(-175.0, 0.0).active());
        assert!(!turn(0.0, 0.3).active());
        assert!(!turn(0.0, 0.3).active());
    }
}
