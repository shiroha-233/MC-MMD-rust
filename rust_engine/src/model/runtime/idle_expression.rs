use super::*;

// 带前缀的动作辅助轨随基础层淡入淡出。前八项共用表情占用判定，
// 左右裙摆各自让位于显式输入，换表情不会同时撤掉服装修正。
const FACE_CHANNELS: usize = 8;
const CHANNELS: [&str; FACE_CHANNELS + 2] = [
    "mmd:口角上げ",
    "mmd:にこり",
    "mmd:真面目",
    "mmd:にやり",
    "mmd:あ",
    "mmd:え",
    "mmd:びっくり",
    "mmd:じと目",
    "mmd:裾調整左",
    "mmd:裾調整右",
];
type Weights = [f32; CHANNELS.len()];

pub(super) struct IdleExpression {
    indices: [Option<usize>; CHANNELS.len()],
    controls: Vec<usize>,
    blink: Option<usize>,
    from: Weights,
    current: Weights,
    applied: Weights,
}

impl IdleExpression {
    fn new(manager: &MorphManager) -> Self {
        let indices =
            CHANNELS.map(|name| manager.find_morph_by_name(name.trim_start_matches("mmd:")));
        // 只检查表情控制。材质切换、发型和裙摆修正不占用面部。
        let mut controls: Vec<_> = indices[..FACE_CHANNELS].iter().flatten().copied().collect();
        controls.extend(
            [
                "困る",
                "上",
                "下",
                "怒り",
                "笑い",
                "ウィンク",
                "ウィンク２",
                "ウィンク右",
                "ウィンク右２",
                "い",
                "う",
                "お",
                "ん",
                "口角下げ",
                "にっこり",
            ]
            .iter()
            .filter_map(|name| manager.find_morph_by_name(name)),
        );
        Self {
            indices,
            controls,
            blink: manager.find_morph_by_name("まばたき"),
            from: Weights::default(),
            current: Weights::default(),
            applied: Weights::default(),
        }
    }

    pub(super) fn capture(&mut self) {
        self.from = self.current;
    }

    pub(super) fn release(&mut self, index: usize) {
        if let Some(i) = self.indices.iter().position(|idx| *idx == Some(index)) {
            self.applied[i] = 0.0;
        }
    }
}

impl MmdModel {
    // 在下一帧采样前只撤销自己写入且未被外部修改的值。
    pub(super) fn clear_idle_expression(&mut self) {
        if let Some(face) = &mut self.idle_expression {
            for (idx, weight) in face.indices.iter().zip(&mut face.applied) {
                if let Some(i) = *idx {
                    if *weight != 0.0 && self.morph_manager.get_morph_weight(i) == *weight {
                        self.morph_manager.set_morph_weight(i, 0.0);
                    }
                }
                *weight = 0.0;
            }
        }
    }

    pub(super) fn apply_idle_expression(&mut self) {
        let layers = &self.animation_layer_manager;
        let base = layers
            .get_layer(0)
            .filter(|l| l.is_enabled() && l.effective_weight() > 0.001);
        let motion = base.and_then(|l| {
            let clip = l.clip()?;
            clip.contains_morph_track(CHANNELS[0]).then_some((
                clip,
                l.current_frame(),
                l.effective_weight(),
            ))
        });
        if self.is_vrm || (motion.is_none() && !self.is_transitioning) {
            self.idle_expression = None;
            return;
        }
        if motion.is_none() && self.idle_expression.is_none() {
            return;
        }
        let manager = &mut self.morph_manager;
        let face = self
            .idle_expression
            .get_or_insert_with(|| IdleExpression::new(manager));
        // 显式的零值也属于 VPD 或上层表情，不能被站姿重新顶起。
        let occupied = |controls: &[usize]| {
            controls.iter().any(|&i| {
                manager.get_morph_weight(i) != 0.0 || self.vpd_morph_overrides.contains_key(&i)
            }) || (0..layers.layer_count()).any(|i| {
                layers.get_layer(i).is_some_and(|l| {
                    l.is_enabled()
                        && l.effective_weight() > 0.001
                        && l.clip().is_some_and(|c| {
                            c.has_morphs()
                                && controls.iter().any(|&j| {
                                    manager
                                        .get_morph(j)
                                        .is_some_and(|m| c.contains_morph_track(&m.name))
                                })
                        })
                })
            })
        };
        let mut blocked = [occupied(&face.controls); CHANNELS.len()];
        for (index, blocked) in face.indices[FACE_CHANNELS..]
            .iter()
            .zip(&mut blocked[FACE_CHANNELS..])
        {
            *blocked = index.is_some_and(|index| occupied(&[index]));
        }

        let t = if self.is_transitioning {
            self.transition_progress
        } else {
            1.0
        };
        let blend = t * t * (3.0 - 2.0 * t);
        let blink = self
            .blink_morph_index
            .or(face.blink)
            .map_or(0.0, |i| manager.get_morph_weight(i).clamp(0.0, 1.0));
        for (i, channel) in CHANNELS.into_iter().enumerate() {
            let Some(idx) = face.indices[i] else { continue };
            if blocked[i] {
                face.from[i] = 0.0;
                face.current[i] = 0.0;
                continue;
            }
            let target = motion.map_or(0.0, |(clip, frame, weight)| {
                let value = clip.get_morph_weight(channel, frame as u32, frame.fract()) * weight;
                if value.is_finite() {
                    value.clamp(0.0, 1.0)
                } else {
                    0.0
                }
            });
            let value = face.from[i] * (1.0 - blend) + target * blend;
            face.current[i] = value;
            let eyelid = matches!(channel, "mmd:びっくり" | "mmd:じと目");
            face.applied[i] = if eyelid { value * (1.0 - blink) } else { value };
            manager.set_morph_weight(idx, face.applied[i]);
        }
    }
}
