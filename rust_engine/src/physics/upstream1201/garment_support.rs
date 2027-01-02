//! 用绑定姿态下的重力矩给有弹簧的衣摆链提供预载，保留碰撞和摆动自由度。
use super::mmd_rigid_body::MmdRigidBodyData;
use crate::physics::mmd_rigid_body::{
    classify_tail_dynamic, has_non_skirt_local_semantics, is_garment_name,
};
use glam::{Mat3, Vec3};
use mmd::pmx::{
    joint::Joint,
    rigid_body::{RigidBody, RigidBodyMode},
};

pub(super) struct GarmentSupport {
    anchor: usize,
    body: usize,
    local_mass_arm: Vec3,
    swing_inertia: f32,
}

impl GarmentSupport {
    pub fn collect(
        bodies: &[RigidBody],
        joints: &[&Joint],
        names: &[String],
        runtime: &[MmdRigidBodyData],
    ) -> Vec<Self> {
        let mut edges = vec![Vec::new(); bodies.len()];
        for &j in joints {
            let a = j.rigid_body_a_index as usize;
            let b = j.rigid_body_b_index as usize;
            edges[a].push((b, j));
            edges[b].push((a, j));
        }
        let mut result = Vec::new();
        let mut chain = Vec::new();
        for (anchor, root) in bodies.iter().enumerate() {
            if root.mode != RigidBodyMode::Static {
                continue;
            }
            'branch: for &(mut i, mut joint) in &edges[anchor] {
                chain.clear();
                let mut parent = anchor;
                loop {
                    let body = &bodies[i];
                    // 交叉连接的布网、自由平移关节以及无弹簧的链保持 PMX 原有负载。
                    if edges[i].len() > 2 || !supported(body, joint, names) {
                        continue 'branch;
                    }
                    chain.push((i, Vec3::from(joint.position)));
                    let Some(&(next, next_joint)) = edges[i].iter().find(|&&(k, _)| k != parent)
                    else {
                        break;
                    };
                    parent = i;
                    i = next;
                    joint = next_joint;
                }
                if chain.len() < 2 {
                    continue;
                }

                // 每节只抵消自身力矩和下游重量在下一关节点产生的力矩，避免重复计入末端。
                let to_local = Mat3::from_mat4(runtime[anchor].initial_transform).transpose();
                let mut load = 0.0;
                let mut end = Vec3::ZERO;
                for &(body, pivot) in chain.iter().rev() {
                    let rb = &bodies[body];
                    let own = Vec3::from(rb.position) - pivot;
                    let downstream = end - pivot;
                    let arm = own * rb.mass + downstream * load;
                    // 轻小的连接段不能承担整条长链的阻尼冲量。
                    let inertia = own.length_squared() * rb.mass;
                    let carried = (downstream.length_squared() * load).min(8.0 * inertia);
                    result.push(Self {
                        anchor,
                        body,
                        local_mass_arm: to_local * Vec3::new(arm.x, 0.0, arm.z),
                        swing_inertia: inertia + carried,
                    });
                    load += rb.mass;
                    end = pivot;
                }
            }
        }
        result
    }

    pub fn apply(&self, bodies: &[MmdRigidBodyData], gravity: Vec3) {
        let anchor = &bodies[self.anchor];
        let (Some(root), Some(body)) = (&anchor.bullet_body, &bodies[self.body].bullet_body) else {
            return;
        };
        let arm = root
            .get_simulation_transform()
            .transform_vector3(self.local_mass_arm);
        // 只抵消绑定姿态的部分静载。对悬摆的俯仰和侧倾吸收冲击，保留绕竖轴的转动。
        let swing = body.get_angular_velocity() * Vec3::new(1.0, 0.0, 1.0);
        let torque = gravity.cross(arm) * 0.9 - swing * (1.5 * self.swing_inertia);
        if torque.is_finite() {
            body.apply_torque(torque);
        }
    }
}

fn supported(body: &RigidBody, joint: &Joint, names: &[String]) -> bool {
    if body.mode != RigidBodyMode::DynamicWithBonePosition
        || !body.mass.is_finite()
        || body.mass <= 0.0
        || body.position[1] >= joint.position[1]
        || joint.position_min != [0.0; 3]
        || joint.position_max != [0.0; 3]
        || joint.rotation_spring[0] <= 0.0
        || joint.rotation_spring[2] <= 0.0
    {
        return false;
    }
    let name = names
        .get(body.bone_index as usize)
        .map_or("", String::as_str);
    let parts = [body.local_name.as_str(), body.universal_name.as_str(), name];
    !classify_tail_dynamic(true, parts)
        && !parts
            .iter()
            .any(|part| has_non_skirt_local_semantics(&part.to_ascii_lowercase()))
        && parts.into_iter().any(is_garment_name)
}
