//! 多标准骨骼（Rigify / Meta-Rig / Mixamo / UE / Auto-Rig Pro / VRM / MMD）与表情名称适配器

use std::collections::HashMap;
use std::path::Path;

use serde_json::Value;

use super::bone_mapping;

/// 默认 glTF (米) → PMX 单位缩放
pub(crate) const DEFAULT_GLTF_TO_PMX_SCALE: f32 = 12.5;
/// 默认 glTF (+Z 朝前) → PMX (-Z 朝前) 旋转角
pub(crate) const DEFAULT_FACING_YAW_DEG: f32 = 180.0;

/// glTF 标准 Rig 外部覆盖与元数据配置（来自 `extras.mmdlite_rig` 或 `rig_map.json`）
#[derive(Clone, Debug, Default)]
pub(crate) struct RigAdapterConfig {
    pub bones: HashMap<String, String>,
    pub scale: Option<f32>,
    pub facing_yaw_deg: Option<f32>,
}

impl RigAdapterConfig {
    /// 从 glTF 根 `extras`（`mmdlite_rig` / `humanoid`）及模型目录 `rig_map.json` 加载配置
    pub(crate) fn load(document: &gltf::Document, model_dir: &Path) -> Self {
        let mut config = Self::default();

        if let Some(raw_extras) = document.as_json().extras.as_ref() {
            if let Ok(Value::Object(root_map)) = serde_json::from_str::<Value>(raw_extras.get()) {
                if let Some(rig_val) = root_map
                    .get("mmdlite_rig")
                    .or_else(|| root_map.get("humanoid"))
                {
                    config.merge_json(rig_val);
                }
            }
        }

        let sidecar_path = model_dir.join("rig_map.json");
        if sidecar_path.is_file() {
            match std::fs::read_to_string(&sidecar_path) {
                Ok(text) => match serde_json::from_str::<Value>(&text) {
                    Ok(val) => {
                        config.merge_json(&val);
                        log::info!("已加载骨骼映射覆写配置: {}", sidecar_path.display());
                    }
                    Err(e) => {
                        log::warn!("解析 {} 失败: {}", sidecar_path.display(), e);
                    }
                },
                Err(e) => {
                    log::warn!("读取 {} 失败: {}", sidecar_path.display(), e);
                }
            }
        }

        config
    }

    pub(crate) fn effective_scale(&self) -> f32 {
        self.scale
            .filter(|s| s.is_finite() && *s > 0.0)
            .unwrap_or(DEFAULT_GLTF_TO_PMX_SCALE)
    }

    pub(crate) fn effective_facing_yaw_deg(&self) -> f32 {
        self.facing_yaw_deg
            .filter(|y| y.is_finite())
            .unwrap_or(DEFAULT_FACING_YAW_DEG)
    }

    fn merge_json(&mut self, value: &Value) {
        let Some(obj) = value.as_object() else {
            return;
        };
        if let Some(scale) = obj.get("scale").and_then(Value::as_f64) {
            let s = scale as f32;
            if s.is_finite() && s > 0.0 {
                self.scale = Some(s);
            }
        }
        if let Some(yaw) = obj.get("facing_yaw_deg").and_then(Value::as_f64) {
            let y = yaw as f32;
            if y.is_finite() {
                self.facing_yaw_deg = Some(y);
            }
        }
        if let Some(bones_obj) = obj.get("bones").and_then(Value::as_object) {
            for (raw_name, target_val) in bones_obj {
                if let Some(target_str) = target_val.as_str() {
                    let normalized = normalize_target_bone_name(target_str);
                    if !normalized.is_empty() {
                        self.bones.insert(raw_name.clone(), normalized);
                    }
                }
            }
        }
    }
}

/// 规范化配置里填写的目标骨骼名（支持直接写 MMD 日文名或 VRM humanoid 名）
fn normalize_target_bone_name(target: &str) -> String {
    let trimmed = target.trim();
    if trimmed.is_empty() {
        return String::new();
    }
    let vrm_mapped = bone_mapping::vrm_to_mmd_bone_name(trimmed);
    if vrm_mapped != trimmed {
        return vrm_mapped.to_string();
    }
    // 大小写不敏感匹配 VRM humanoid 标准名
    let lower = trimmed.to_ascii_lowercase();
    let vrm_ci = match lower.as_str() {
        "hips" => Some("下半身"),
        "spine" => Some("上半身"),
        "chest" => Some("上半身2"),
        "upperchest" => Some("上半身3"),
        "neck" => Some("首"),
        "head" => Some("頭"),
        "leftshoulder" => Some("左肩"),
        "leftupperarm" => Some("左腕"),
        "leftlowerarm" => Some("左ひじ"),
        "lefthand" => Some("左手首"),
        "rightshoulder" => Some("右肩"),
        "rightupperarm" => Some("右腕"),
        "rightlowerarm" => Some("右ひじ"),
        "righthand" => Some("右手首"),
        "leftupperleg" => Some("左足"),
        "leftlowerleg" => Some("左ひざ"),
        "leftfoot" => Some("左足首"),
        "lefttoes" => Some("左つま先"),
        "rightupperleg" => Some("右足"),
        "rightlowerleg" => Some("右ひざ"),
        "rightfoot" => Some("右足首"),
        "righttoes" => Some("右つま先"),
        "lefteye" => Some("左目"),
        "righteye" => Some("右目"),
        "jaw" => Some("あご"),
        _ => None,
    };
    vrm_ci.unwrap_or(trimmed).to_string()
}

/// 骨骼解析结果
#[derive(Clone, Debug)]
pub(crate) struct ResolvedRigBones {
    pub names: HashMap<usize, String>,
    pub hips_node: Option<usize>,
}

/// 将拓扑排序后的 glTF 骨骼节点解析为标准 MMD 骨骼名（每个规范 MMD 骨名最多分配一次）
pub(crate) fn resolve_rig_bone_names(
    ordered_joints: &[(usize, String)],
    _parent_map: &HashMap<usize, usize>,
    config: &RigAdapterConfig,
) -> ResolvedRigBones {
    // 预先计算 Rigify DEF-spine* 链映射
    let rigify_spine_map = resolve_rigify_spine_chain(ordered_joints);
    // 预先计算 Meta-Rig spine* 链映射（仅当存在非 DEF 的标准 spine[.NNN] 时生效）
    let metarig_spine_map = resolve_metarig_spine_chain(ordered_joints);

    struct Candidate<'a> {
        node_idx: usize,
        raw_name: &'a str,
        mapped: Option<String>,
        priority: u8,
    }

    let mut candidates = Vec::with_capacity(ordered_joints.len());
    for (node_idx, raw_name) in ordered_joints {
        let mut best: Option<(u8, String)> = None;

        // 优先级 100: 显式配置覆写
        if let Some(overridden) = config.bones.get(raw_name) {
            let normalized = normalize_target_bone_name(overridden);
            if !normalized.is_empty() {
                best = Some((100, normalized));
            }
        }

        // 优先级 90: Rigify Deform 骨骼
        if best.is_none() {
            if let Some(mmd) = rigify_spine_map
                .get(node_idx)
                .map(String::as_str)
                .or_else(|| map_rigify_bone(raw_name))
            {
                best = Some((90, mmd.to_string()));
            }
        }

        // 优先级 80: MMD 原生 / mmd_tools 命名
        if best.is_none() {
            if let Some(mmd) = map_mmd_direct_or_tools(raw_name) {
                best = Some((80, mmd.to_string()));
            }
        }

        // 优先级 75: Blender Human Meta-Rig
        if best.is_none() {
            if let Some(mmd) = metarig_spine_map
                .get(node_idx)
                .map(String::as_str)
                .or_else(|| map_metarig_bone(raw_name))
            {
                best = Some((75, mmd.to_string()));
            }
        }

        // 优先级 70: Mixamo / UE Mannequin / Auto-Rig Pro
        if best.is_none() {
            if let Some(mmd) = map_mixamo_ue_arp(raw_name) {
                best = Some((70, mmd.to_string()));
            }
        }

        // 优先级 65: 通用 VRM / Unity Humanoid / VRChat 归一化命名
        if best.is_none() {
            if let Some(mmd) = map_generic_humanoid(raw_name) {
                best = Some((65, mmd.to_string()));
            }
        }

        let (priority, mapped) = match best {
            Some((p, m)) => (p, Some(m)),
            None => (0, None),
        };
        candidates.push(Candidate {
            node_idx: *node_idx,
            raw_name,
            mapped,
            priority,
        });
    }

    // 按优先级降序分配规范 MMD 骨名，保证每个标准骨名至多分配一次
    let mut order: Vec<usize> = (0..candidates.len()).collect();
    order.sort_by(|&a, &b| candidates[b].priority.cmp(&candidates[a].priority));

    let mut claimed_targets: HashMap<String, usize> = HashMap::new();
    let mut names = HashMap::with_capacity(ordered_joints.len());
    let mut hips_node = None;

    for idx in order {
        let c = &candidates[idx];
        let final_name = match &c.mapped {
            Some(target) => {
                if claimed_targets.contains_key(target) {
                    c.raw_name.to_string()
                } else {
                    claimed_targets.insert(target.clone(), c.node_idx);
                    if target == "下半身" {
                        hips_node = Some(c.node_idx);
                    }
                    target.clone()
                }
            }
            None => c.raw_name.to_string(),
        };
        names.insert(c.node_idx, final_name);
    }

    ResolvedRigBones { names, hips_node }
}

/// 解析 Rigify `DEF-spine` / `DEF-spine.NNN` 链
fn resolve_rigify_spine_chain(ordered_joints: &[(usize, String)]) -> HashMap<usize, String> {
    let mut spine_nodes: Vec<(usize, u32)> = ordered_joints
        .iter()
        .filter_map(|(idx, name)| parse_indexed_spine(name, "DEF-spine").map(|n| (*idx, n)))
        .collect();
    map_spine_sequence(&mut spine_nodes)
}

/// 解析 Blender Human Meta-Rig `spine` / `spine.NNN` 链
fn resolve_metarig_spine_chain(ordered_joints: &[(usize, String)]) -> HashMap<usize, String> {
    let mut spine_nodes: Vec<(usize, u32)> = ordered_joints
        .iter()
        .filter_map(|(idx, name)| parse_indexed_spine(name, "spine").map(|n| (*idx, n)))
        .collect();
    map_spine_sequence(&mut spine_nodes)
}

fn parse_indexed_spine(name: &str, prefix: &str) -> Option<u32> {
    if name == prefix {
        return Some(0);
    }
    let rest = name.strip_prefix(prefix)?.strip_prefix('.')?;
    if rest.chars().all(|c| c.is_ascii_digit()) && !rest.is_empty() {
        rest.parse::<u32>().ok()
    } else {
        None
    }
}

fn map_spine_sequence(spine_nodes: &mut Vec<(usize, u32)>) -> HashMap<usize, String> {
    let mut out = HashMap::new();
    if spine_nodes.is_empty() {
        return out;
    }
    spine_nodes.sort_by_key(|&(_, seq)| seq);

    // 标准 7 骨（0..=6）或 6 骨（0..=5）：
    // [0] -> 下半身
    // [1] -> 上半身
    // [2] -> 上半身2
    // [3] -> 上半身3（若长度 >= 6 且后方还有颈/头）
    // 倒数第二（长度 >= 5）-> 首
    // 最后一个（长度 >= 5）-> 頭
    let len = spine_nodes.len();
    out.insert(spine_nodes[0].0, "下半身".to_string());
    if len >= 2 {
        let last_seq = spine_nodes[len - 1].1;
        if len >= 5 || last_seq >= 5 {
            out.insert(spine_nodes[len - 1].0, "頭".to_string());
            if len >= 3 {
                out.insert(spine_nodes[len - 2].0, "首".to_string());
            }
            if len >= 4 {
                out.insert(spine_nodes[1].0, "上半身".to_string());
            }
            if len >= 5 {
                out.insert(spine_nodes[2].0, "上半身2".to_string());
            }
            if len >= 6 {
                out.insert(spine_nodes[3].0, "上半身3".to_string());
            }
        } else {
            out.insert(spine_nodes[1].0, "上半身".to_string());
            if len >= 3 {
                out.insert(spine_nodes[2].0, "上半身2".to_string());
            }
            if len == 4 {
                out.insert(spine_nodes[3].0, "首".to_string());
            }
        }
    }
    out
}

fn is_non_deform_or_twist(name: &str) -> bool {
    let lower = name.to_ascii_lowercase();
    if lower.starts_with("org-")
        || lower.starts_with("mch-")
        || lower.starts_with("wgt-")
        || lower.starts_with("vis-")
        || lower.starts_with("ctrl-")
        || lower.contains("twist")
        || lower.contains("roll")
    {
        return true;
    }
    // Rigify 扭转子骨：如 DEF-upper_arm.L.001 / DEF-thigh.R.001
    if lower.starts_with("def-") {
        if let Some(dot_pos) = lower.rfind('.') {
            let suffix = &lower[dot_pos + 1..];
            if !suffix.is_empty() && suffix.chars().all(|c| c.is_ascii_digit()) {
                // 排除 DEF-spine.NNN 与手指 DEF-thumb.01.L（手指数字不在末尾）
                if !lower.starts_with("def-spine.") {
                    return true;
                }
            }
        }
    }
    false
}

/// Rigify Deform 骨骼（`DEF-*`）→ MMD 标准骨骼名
fn map_rigify_bone(name: &str) -> Option<&'static str> {
    if is_non_deform_or_twist(name) {
        return None;
    }
    let body = name.strip_prefix("DEF-")?;
    map_blender_limb_and_face(body)
}

/// Blender Human Meta-Rig 骨骼 → MMD 标准骨骼名
fn map_metarig_bone(name: &str) -> Option<&'static str> {
    if is_non_deform_or_twist(name) {
        return None;
    }
    map_blender_limb_and_face(name)
}

fn map_blender_limb_and_face(name: &str) -> Option<&'static str> {
    match name {
        "shoulder.L" => Some("左肩"),
        "upper_arm.L" => Some("左腕"),
        "forearm.L" => Some("左ひじ"),
        "hand.L" => Some("左手首"),
        "shoulder.R" => Some("右肩"),
        "upper_arm.R" => Some("右腕"),
        "forearm.R" => Some("右ひじ"),
        "hand.R" => Some("右手首"),
        "thigh.L" => Some("左足"),
        "shin.L" => Some("左ひざ"),
        "foot.L" => Some("左足首"),
        "toe.L" => Some("左つま先"),
        "thigh.R" => Some("右足"),
        "shin.R" => Some("右ひざ"),
        "foot.R" => Some("右足首"),
        "toe.R" => Some("右つま先"),
        "eye.L" => Some("左目"),
        "eye.R" => Some("右目"),
        "jaw" => Some("あご"),
        // 手指
        "thumb.01.L" => Some("左親指０"),
        "thumb.02.L" => Some("左親指１"),
        "thumb.03.L" => Some("左親指２"),
        "f_index.01.L" => Some("左人指１"),
        "f_index.02.L" => Some("左人指２"),
        "f_index.03.L" => Some("左人指３"),
        "f_middle.01.L" => Some("左中指１"),
        "f_middle.02.L" => Some("左中指２"),
        "f_middle.03.L" => Some("左中指３"),
        "f_ring.01.L" => Some("左薬指１"),
        "f_ring.02.L" => Some("左薬指２"),
        "f_ring.03.L" => Some("左薬指３"),
        "f_pinky.01.L" => Some("左小指１"),
        "f_pinky.02.L" => Some("左小指２"),
        "f_pinky.03.L" => Some("左小指３"),
        "thumb.01.R" => Some("右親指０"),
        "thumb.02.R" => Some("右親指１"),
        "thumb.03.R" => Some("右親指２"),
        "f_index.01.R" => Some("右人指１"),
        "f_index.02.R" => Some("右人指２"),
        "f_index.03.R" => Some("右人指３"),
        "f_middle.01.R" => Some("右中指１"),
        "f_middle.02.R" => Some("右中指２"),
        "f_middle.03.R" => Some("右中指３"),
        "f_ring.01.R" => Some("右薬指１"),
        "f_ring.02.R" => Some("右薬指２"),
        "f_ring.03.R" => Some("右薬指３"),
        "f_pinky.01.R" => Some("右小指１"),
        "f_pinky.02.R" => Some("右小指２"),
        "f_pinky.03.R" => Some("右小指３"),
        // 部分模型单独命名的颈/头
        "neck" => Some("首"),
        "head" => Some("頭"),
        "pelvis" | "hips" => Some("下半身"),
        _ => None,
    }
}

/// MMD 原生骨骼名与常见 `mmd_tools` 英文骨骼名
fn map_mmd_direct_or_tools(name: &str) -> Option<&'static str> {
    if bone_mapping::mmd_to_vrm_bone_name(name).is_some() {
        // 避免把真实骨骼命名为 センター 覆盖虚拟骨
        if name == "センター" {
            return Some("下半身");
        }
        return bone_mapping::mmd_to_vrm_bone_name(name)
            .map(bone_mapping::vrm_to_mmd_bone_name);
    }
    match name {
        "LowerBody" | "lower_body" => Some("下半身"),
        "UpperBody" | "upper_body" => Some("上半身"),
        "UpperBody2" | "upper_body2" => Some("上半身2"),
        "UpperBody3" | "upper_body3" => Some("上半身3"),
        "Neck" => Some("首"),
        "Head" => Some("頭"),
        "Shoulder_L" | "Shoulder.L" => Some("左肩"),
        "Arm_L" | "Arm.L" => Some("左腕"),
        "Elbow_L" | "Elbow.L" => Some("左ひじ"),
        "Wrist_L" | "Wrist.L" => Some("左手首"),
        "Shoulder_R" | "Shoulder.R" => Some("右肩"),
        "Arm_R" | "Arm.R" => Some("右腕"),
        "Elbow_R" | "Elbow.R" => Some("右ひじ"),
        "Wrist_R" | "Wrist.R" => Some("右手首"),
        "Leg_L" | "Leg.L" => Some("左足"),
        "Knee_L" | "Knee.L" => Some("左ひざ"),
        "Ankle_L" | "Ankle.L" => Some("左足首"),
        "Toe_L" | "Toe.L" => Some("左つま先"),
        "Leg_R" | "Leg.R" => Some("右足"),
        "Knee_R" | "Knee.R" => Some("右ひざ"),
        "Ankle_R" | "Ankle.R" => Some("右足首"),
        "Toe_R" | "Toe.R" => Some("右つま先"),
        "Eye_L" | "Eye.L" => Some("左目"),
        "Eye_R" | "Eye.R" => Some("右目"),
        _ => None,
    }
}

/// Mixamo / Unreal Mannequin / Auto-Rig Pro 骨骼映射
fn map_mixamo_ue_arp(name: &str) -> Option<&'static str> {
    let stripped = strip_mixamo_prefix(name);
    if let Some(mmd) = map_mixamo_bone(stripped) {
        return Some(mmd);
    }
    if let Some(mmd) = map_unreal_bone(stripped) {
        return Some(mmd);
    }
    map_autorig_pro_bone(stripped)
}

fn strip_mixamo_prefix(name: &str) -> &str {
    for prefix in ["mixamorig:", "mixamorig1:", "mixamorig_"] {
        if let Some(rest) = name.strip_prefix(prefix) {
            return rest;
        }
    }
    name
}

fn map_mixamo_bone(name: &str) -> Option<&'static str> {
    match name {
        "Hips" => Some("下半身"),
        "Spine" => Some("上半身"),
        "Spine1" => Some("上半身2"),
        "Spine2" => Some("上半身3"),
        "Neck" => Some("首"),
        "Head" => Some("頭"),
        "LeftShoulder" => Some("左肩"),
        "LeftArm" => Some("左腕"),
        "LeftForeArm" => Some("左ひじ"),
        "LeftHand" => Some("左手首"),
        "RightShoulder" => Some("右肩"),
        "RightArm" => Some("右腕"),
        "RightForeArm" => Some("右ひじ"),
        "RightHand" => Some("右手首"),
        "LeftUpLeg" => Some("左足"),
        "LeftLeg" => Some("左ひざ"),
        "LeftFoot" => Some("左足首"),
        "LeftToeBase" => Some("左つま先"),
        "RightUpLeg" => Some("右足"),
        "RightLeg" => Some("右ひざ"),
        "RightFoot" => Some("右足首"),
        "RightToeBase" => Some("右つま先"),
        "LeftHandThumb1" => Some("左親指０"),
        "LeftHandThumb2" => Some("左親指１"),
        "LeftHandThumb3" => Some("左親指２"),
        "LeftHandIndex1" => Some("左人指１"),
        "LeftHandIndex2" => Some("左人指２"),
        "LeftHandIndex3" => Some("左人指３"),
        "LeftHandMiddle1" => Some("左中指１"),
        "LeftHandMiddle2" => Some("左中指２"),
        "LeftHandMiddle3" => Some("左中指３"),
        "LeftHandRing1" => Some("左薬指１"),
        "LeftHandRing2" => Some("左薬指２"),
        "LeftHandRing3" => Some("左薬指３"),
        "LeftHandPinky1" => Some("左小指１"),
        "LeftHandPinky2" => Some("左小指２"),
        "LeftHandPinky3" => Some("左小指３"),
        "RightHandThumb1" => Some("右親指０"),
        "RightHandThumb2" => Some("右親指１"),
        "RightHandThumb3" => Some("右親指２"),
        "RightHandIndex1" => Some("右人指１"),
        "RightHandIndex2" => Some("右人指２"),
        "RightHandIndex3" => Some("右人指３"),
        "RightHandMiddle1" => Some("右中指１"),
        "RightHandMiddle2" => Some("右中指２"),
        "RightHandMiddle3" => Some("右中指３"),
        "RightHandRing1" => Some("右薬指１"),
        "RightHandRing2" => Some("右薬指２"),
        "RightHandRing3" => Some("右薬指３"),
        "RightHandPinky1" => Some("右小指１"),
        "RightHandPinky2" => Some("右小指２"),
        "RightHandPinky3" => Some("右小指３"),
        _ => None,
    }
}

fn map_unreal_bone(name: &str) -> Option<&'static str> {
    match name {
        "pelvis" => Some("下半身"),
        "spine_01" => Some("上半身"),
        "spine_02" => Some("上半身2"),
        "spine_03" => Some("上半身3"),
        "neck_01" => Some("首"),
        "head" => Some("頭"),
        "clavicle_l" => Some("左肩"),
        "upperarm_l" => Some("左腕"),
        "lowerarm_l" => Some("左ひじ"),
        "hand_l" => Some("左手首"),
        "clavicle_r" => Some("右肩"),
        "upperarm_r" => Some("右腕"),
        "lowerarm_r" => Some("右ひじ"),
        "hand_r" => Some("右手首"),
        "thigh_l" => Some("左足"),
        "calf_l" => Some("左ひざ"),
        "foot_l" => Some("左足首"),
        "ball_l" => Some("左つま先"),
        "thigh_r" => Some("右足"),
        "calf_r" => Some("右ひざ"),
        "foot_r" => Some("右足首"),
        "ball_r" => Some("右つま先"),
        "thumb_01_l" => Some("左親指０"),
        "thumb_02_l" => Some("左親指１"),
        "thumb_03_l" => Some("左親指２"),
        "index_01_l" => Some("左人指１"),
        "index_02_l" => Some("左人指２"),
        "index_03_l" => Some("左人指３"),
        "middle_01_l" => Some("左中指１"),
        "middle_02_l" => Some("左中指２"),
        "middle_03_l" => Some("左中指３"),
        "ring_01_l" => Some("左薬指１"),
        "ring_02_l" => Some("左薬指２"),
        "ring_03_l" => Some("左薬指３"),
        "pinky_01_l" => Some("左小指１"),
        "pinky_02_l" => Some("左小指２"),
        "pinky_03_l" => Some("左小指３"),
        "thumb_01_r" => Some("右親指０"),
        "thumb_02_r" => Some("右親指１"),
        "thumb_03_r" => Some("右親指２"),
        "index_01_r" => Some("右人指１"),
        "index_02_r" => Some("右人指２"),
        "index_03_r" => Some("右人指３"),
        "middle_01_r" => Some("右中指１"),
        "middle_02_r" => Some("右中指２"),
        "middle_03_r" => Some("右中指３"),
        "ring_01_r" => Some("右薬指１"),
        "ring_02_r" => Some("右薬指２"),
        "ring_03_r" => Some("右薬指３"),
        "pinky_01_r" => Some("右小指１"),
        "pinky_02_r" => Some("右小指２"),
        "pinky_03_r" => Some("右小指３"),
        _ => None,
    }
}

fn map_autorig_pro_bone(name: &str) -> Option<&'static str> {
    match name {
        "c_root_master.x" | "root.x" => Some("下半身"),
        "spine_01.x" => Some("上半身"),
        "spine_02.x" => Some("上半身2"),
        "spine_03.x" => Some("上半身3"),
        "neck.x" => Some("首"),
        "head.x" => Some("頭"),
        "shoulder.l" => Some("左肩"),
        "arm_stretch.l" | "arm.l" => Some("左腕"),
        "forearm_stretch.l" | "forearm.l" => Some("左ひじ"),
        "hand.l" => Some("左手首"),
        "shoulder.r" => Some("右肩"),
        "arm_stretch.r" | "arm.r" => Some("右腕"),
        "forearm_stretch.r" | "forearm.r" => Some("右ひじ"),
        "hand.r" => Some("右手首"),
        "thigh_stretch.l" | "thigh.l" => Some("左足"),
        "leg_stretch.l" | "leg.l" => Some("左ひざ"),
        "foot.l" => Some("左足首"),
        "toes_01.l" | "toe.l" => Some("左つま先"),
        "thigh_stretch.r" | "thigh.r" => Some("右足"),
        "leg_stretch.r" | "leg.r" => Some("右ひざ"),
        "foot.r" => Some("右足首"),
        "toes_01.r" | "toe.r" => Some("右つま先"),
        _ => None,
    }
}

/// 通用 VRM / Unity Humanoid / VRChat 骨骼归一化映射
fn map_generic_humanoid(name: &str) -> Option<&'static str> {
    if is_non_deform_or_twist(name) {
        return None;
    }
    let key: String = name
        .chars()
        .filter(|c| c.is_ascii_alphanumeric())
        .map(|c| c.to_ascii_lowercase())
        .collect();

    match key.as_str() {
        "hips" | "pelvis" | "hip" => Some("下半身"),
        "spine" | "spine1" | "torso" => Some("上半身"),
        "chest" | "spine2" => Some("上半身2"),
        "upperchest" | "spine3" => Some("上半身3"),
        "neck" => Some("首"),
        "head" => Some("頭"),
        "leftshoulder" | "shoulderl" | "lshoulder" | "claviclel" | "lclavicle" => {
            Some("左肩")
        }
        "leftupperarm" | "upperarml" | "lupperarm" | "leftarm" | "arml" | "larm" => {
            Some("左腕")
        }
        "leftlowerarm" | "lowerarml" | "llowerarm" | "leftforearm" | "forearml"
        | "leftelbow" | "elbowl" => Some("左ひじ"),
        "lefthand" | "handl" | "lhand" | "leftwrist" | "wristl" => Some("左手首"),
        "rightshoulder" | "shoulderr" | "rshoulder" | "clavicler" | "rclavicle" => {
            Some("右肩")
        }
        "rightupperarm" | "upperarmr" | "rupperarm" | "rightarm" | "armr" | "rarm" => {
            Some("右腕")
        }
        "rightlowerarm" | "lowerarmr" | "rlowerarm" | "rightforearm" | "forearmr"
        | "rightelbow" | "elbowr" => Some("右ひじ"),
        "righthand" | "handr" | "rhand" | "rightwrist" | "wristr" => Some("右手首"),
        "leftupperleg" | "upperlegl" | "lupperleg" | "leftthigh" | "thighl" | "lthigh" => {
            Some("左足")
        }
        "leftlowerleg" | "lowerlegl" | "llowerleg" | "leftcalf" | "calfl" | "leftshin"
        | "shinl" | "leftknee" | "kneel" => Some("左ひざ"),
        "leftfoot" | "footl" | "lfoot" | "leftankle" | "anklel" => Some("左足首"),
        "lefttoes" | "lefttoe" | "toel" | "toesl" | "toebasel" => Some("左つま先"),
        "rightupperleg" | "upperlegr" | "rupperleg" | "rightthigh" | "thighr" | "rthigh" => {
            Some("右足")
        }
        "rightlowerleg" | "lowerlegr" | "rlowerleg" | "rightcalf" | "calfr" | "rightshin"
        | "shinr" | "rightknee" | "kneer" => Some("右ひざ"),
        "rightfoot" | "footr" | "rfoot" | "rightankle" | "ankler" => Some("右足首"),
        "righttoes" | "righttoe" | "toer" | "toesr" | "toebaser" => Some("右つま先"),
        "lefteye" | "eyel" | "leye" => Some("左目"),
        "righteye" | "eyer" | "reye" => Some("右目"),
        "jaw" => Some("あご"),
        // 手指（VRM / Unity Humanoid）
        "leftthumbmetacarpal" | "leftthumbproximal1" => Some("左親指０"),
        "leftthumbproximal" => Some("左親指１"),
        "leftthumbdistal" => Some("左親指２"),
        "leftindexproximal" => Some("左人指１"),
        "leftindexintermediate" => Some("左人指２"),
        "leftindexdistal" => Some("左人指３"),
        "leftmiddleproximal" => Some("左中指１"),
        "leftmiddleintermediate" => Some("左中指２"),
        "leftmiddledistal" => Some("左中指３"),
        "leftringproximal" => Some("左薬指１"),
        "leftringintermediate" => Some("左薬指２"),
        "leftringdistal" => Some("左薬指３"),
        "leftlittleproximal" => Some("左小指１"),
        "leftlittleintermediate" => Some("左小指２"),
        "leftlittledistal" => Some("左小指３"),
        "rightthumbmetacarpal" | "rightthumbproximal1" => Some("右親指０"),
        "rightthumbproximal" => Some("右親指１"),
        "rightthumbdistal" => Some("右親指２"),
        "rightindexproximal" => Some("右人指１"),
        "rightindexintermediate" => Some("右人指２"),
        "rightindexdistal" => Some("右人指３"),
        "rightmiddleproximal" => Some("右中指１"),
        "rightmiddleintermediate" => Some("右中指２"),
        "rightmiddledistal" => Some("右中指３"),
        "rightringproximal" => Some("右薬指１"),
        "rightringintermediate" => Some("右薬指２"),
        "rightringdistal" => Some("右薬指３"),
        "rightlittleproximal" => Some("右小指１"),
        "rightlittleintermediate" => Some("右小指２"),
        "rightlittledistal" => Some("右小指３"),
        _ => None,
    }
}

/// ARKit / VRChat / Blender / VRM 表情名 → MMD 标准日文表情名
pub(crate) fn map_gltf_morph_to_mmd(raw_name: &str) -> Option<&'static str> {
    let key: String = raw_name
        .chars()
        .filter(|c| c.is_ascii_alphanumeric())
        .map(|c| c.to_ascii_lowercase())
        .collect();

    match key.as_str() {
        "blink" | "eyeblink" | "eyesclosed" | "fcleyeclose" | "blinkboth" => Some("まばたき"),
        "eyeblinkleft" | "blinkl" | "blinkleft" | "winkl" | "fcleyeclosel" => Some("ウィンク"),
        "eyeblinkright" | "blinkr" | "blinkright" | "winkr" | "fcleyecloser" => {
            Some("ウィンク右")
        }
        "aa" | "a" | "vrcvaa" | "visemeaa" | "fclmtha" | "mouthopen" => Some("あ"),
        "ih" | "i" | "vrcvih" | "visemeih" | "fclmthi" => Some("い"),
        "ou" | "u" | "vrcvou" | "visemeou" | "fclmthu" => Some("う"),
        "ee" | "e" | "vrcvee" | "visemeee" | "fclmthe" => Some("え"),
        "oh" | "o" | "vrcvoh" | "visemeoh" | "fclmtho" => Some("お"),
        "happy" | "joy" | "smile" | "fclalljoy" => Some("にこり"),
        "angry" | "fclallangry" => Some("怒り"),
        "sad" | "sorrow" | "fclallsorrow" => Some("悲しい"),
        "surprised" | "fun" | "fclallsurprised" => Some("びっくり"),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn resolve(names: &[&str], config: &RigAdapterConfig) -> ResolvedRigBones {
        let joints: Vec<(usize, String)> = names
            .iter()
            .enumerate()
            .map(|(i, n)| (i, (*n).to_string()))
            .collect();
        resolve_rig_bone_names(&joints, &HashMap::new(), config)
    }

    #[test]
    fn rigify_7bone_spine_and_twist_skip() {
        let res = resolve(
            &[
                "DEF-spine",
                "DEF-spine.001",
                "DEF-spine.002",
                "DEF-spine.003",
                "DEF-spine.004",
                "DEF-spine.005",
                "DEF-spine.006",
                "DEF-upper_arm.L",
                "DEF-upper_arm.L.001",
                "DEF-forearm.L",
                "DEF-hand.L",
                "ORG-upper_arm.L",
            ],
            &RigAdapterConfig::default(),
        );
        assert_eq!(res.hips_node, Some(0));
        assert_eq!(res.names[&0], "下半身");
        assert_eq!(res.names[&1], "上半身");
        assert_eq!(res.names[&2], "上半身2");
        assert_eq!(res.names[&3], "上半身3");
        assert_eq!(res.names[&5], "首");
        assert_eq!(res.names[&6], "頭");
        assert_eq!(res.names[&7], "左腕");
        assert_eq!(res.names[&8], "DEF-upper_arm.L.001");
        assert_eq!(res.names[&9], "左ひじ");
        assert_eq!(res.names[&10], "左手首");
        assert_eq!(res.names[&11], "ORG-upper_arm.L");
    }

    #[test]
    fn rigify_6bone_spine_maps_neck_and_head() {
        let res = resolve(
            &[
                "DEF-spine",
                "DEF-spine.001",
                "DEF-spine.002",
                "DEF-spine.003",
                "DEF-spine.004",
                "DEF-spine.005",
            ],
            &RigAdapterConfig::default(),
        );
        assert_eq!(res.names[&0], "下半身");
        assert_eq!(res.names[&1], "上半身");
        assert_eq!(res.names[&2], "上半身2");
        assert_eq!(res.names[&3], "上半身3");
        assert_eq!(res.names[&4], "首");
        assert_eq!(res.names[&5], "頭");
    }

    #[test]
    fn metarig_mixamo_ue_arp_and_generic_humanoid() {
        let metarig = resolve(
            &["spine", "spine.001", "upper_arm.L", "shin.R"],
            &RigAdapterConfig::default(),
        );
        assert_eq!(metarig.names[&0], "下半身");
        assert_eq!(metarig.names[&2], "左腕");
        assert_eq!(metarig.names[&3], "右ひざ");

        let mixamo = resolve(
            &["mixamorig:Hips", "mixamorig:Spine", "mixamorig:LeftArm"],
            &RigAdapterConfig::default(),
        );
        assert_eq!(mixamo.hips_node, Some(0));
        assert_eq!(mixamo.names[&0], "下半身");
        assert_eq!(mixamo.names[&1], "上半身");
        assert_eq!(mixamo.names[&2], "左腕");

        let ue = resolve(
            &["pelvis", "spine_01", "upperarm_l", "calf_r"],
            &RigAdapterConfig::default(),
        );
        assert_eq!(ue.names[&0], "下半身");
        assert_eq!(ue.names[&2], "左腕");
        assert_eq!(ue.names[&3], "右ひざ");

        let arp = resolve(
            &["c_root_master.x", "arm_stretch.l", "leg_stretch.r"],
            &RigAdapterConfig::default(),
        );
        assert_eq!(arp.names[&0], "下半身");
        assert_eq!(arp.names[&1], "左腕");
        assert_eq!(arp.names[&2], "右ひざ");

        let generic = resolve(
            &["hips", "leftUpperArm", "rightLowerLeg"],
            &RigAdapterConfig::default(),
        );
        assert_eq!(generic.names[&0], "下半身");
        assert_eq!(generic.names[&1], "左腕");
        assert_eq!(generic.names[&2], "右ひざ");
    }

    #[test]
    fn duplicate_target_collision_respects_priority() {
        let mut config = RigAdapterConfig::default();
        config
            .bones
            .insert("CustomArmL".to_string(), "leftUpperArm".to_string());
        let res = resolve(&["DEF-upper_arm.L", "CustomArmL"], &config);
        // 显式配置（100）优先于 Rigify（90），后者保留原始名避免重复键
        assert_eq!(res.names[&1], "左腕");
        assert_eq!(res.names[&0], "DEF-upper_arm.L");
    }

    #[test]
    fn morph_alias_mapping_covers_arkit_vrc_vrm() {
        assert_eq!(map_gltf_morph_to_mmd("eyeBlinkLeft"), Some("ウィンク"));
        assert_eq!(map_gltf_morph_to_mmd("blink"), Some("まばたき"));
        assert_eq!(map_gltf_morph_to_mmd("vrc.v_aa"), Some("あ"));
        assert_eq!(map_gltf_morph_to_mmd("viseme_oh"), Some("お"));
        assert_eq!(map_gltf_morph_to_mmd("Fcl_ALL_Joy"), Some("にこり"));
        assert_eq!(map_gltf_morph_to_mmd("custom_smile"), None);
    }
}
