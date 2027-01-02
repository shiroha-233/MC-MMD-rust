//! PMX 的眼窝内壁有时与脸共用材质，反向外扩会沿眼白画出一整圈线。
use super::MmdModel;
use glam::Vec3;

pub(super) fn suppress_socket_edges(model: &mut MmdModel) {
    let Some(face) = model.materials.iter().position(|m| {
        matches!(
            m.name.trim().to_ascii_lowercase().as_str(),
            "face" | "顔" | "顏" | "脸" | "臉"
        )
    }) else {
        return;
    };
    let Some(iris) = model.materials.iter().position(|m| {
        matches!(
            m.name.trim().to_ascii_lowercase().as_str(),
            "iris" | "瞳" | "虹彩"
        )
    }) else {
        return;
    };

    // PMX loader 在合批前按材质顺序生成一一对应的子网格。
    let range = |id: usize| {
        let mesh = model.submeshes.get(id)?;
        let start = mesh.begin_index as usize;
        let end = start.checked_add(mesh.index_count as usize)?;
        (end <= model.indices.len()).then_some(start..end)
    };
    let (Some(face), Some(iris)) = (range(face), range(iris)) else {
        return;
    };
    let mut bounds = [(Vec3::splat(f32::INFINITY), Vec3::splat(f32::NEG_INFINITY)); 2];
    for &id in &model.indices[iris] {
        let Some(v) = model.vertices.get(id as usize) else {
            return;
        };
        let p = v.position;
        if !p.is_finite() {
            return;
        }
        let (lo, hi) = &mut bounds[usize::from(p.x > 0.0)];
        *lo = lo.min(p);
        *hi = hi.max(p);
    }
    let [(left, l), (right, r)] = bounds.map(|(lo, hi)| ((lo + hi) * 0.5, hi - lo));
    let h = (l.y + r.y) * 0.5;
    // 只接受两片大小相近、左右分离的薄虹膜，避免把整颗眼球或混合材质当作定位点。
    if !(h > 0.0
        && h.is_finite()
        && left.x < -0.8 * h
        && right.x > 0.8 * h
        && (left.y - right.y).abs() < 0.25 * h
        && (left.z - right.z).abs() < 0.25 * h
        && [l, r]
            .iter()
            .all(|s| s.x > 0.3 * h && s.x < 1.5 * h && s.z < 0.6 * h && (s.y - h).abs() < 0.2 * h))
    {
        return;
    }

    let mut selected = vec![false; model.vertices.len()];
    let near = |p: Vec3| {
        let center = if p.x > 0.0 { right } else { left };
        (p - center)
            .abs()
            .cmplt(Vec3::new(0.90, 0.65, 0.48) * h)
            .all()
    };
    for tri in model.indices[face.clone()].chunks_exact(3) {
        // 引擎坐标下正脸朝 +Z。仅覆盖带有向后法线的眼窝三角形，包含法线过渡处的相邻顶点。
        if tri.iter().any(|&i| {
            model
                .vertices
                .get(i as usize)
                .is_some_and(|v| v.normal.z < 0.0 && near(v.position))
        }) {
            for &i in tri {
                if let Some(v) = model.vertices.get(i as usize) {
                    if near(v.position) {
                        selected[i as usize] = true;
                    }
                }
            }
        }
    }
    // 共享顶点的描边倍率也会作用于其他材质，保留其原值。
    for &i in model.indices[..face.start]
        .iter()
        .chain(&model.indices[face.end..])
    {
        if let Some(flag) = selected.get_mut(i as usize) {
            *flag = false;
        }
    }
    for (scale, suppress) in model.edge_scales.iter_mut().zip(selected) {
        if suppress {
            *scale = 0.0;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::{MmdMaterial, RuntimeVertex, SubMesh};

    fn fixture() -> MmdModel {
        let mut model = MmdModel::new();
        for name in ["Face", "Iris", "Hair"] {
            model.materials.push(MmdMaterial {
                name: name.into(),
                ..Default::default()
            });
        }
        // 0..2 眼窝，3..5 同区域正向面，6..8 嘴部，9..14 双侧虹膜。2 与头发共用。
        for (x, y, z) in [
            (1., 0., -1.),
            (1.2, 0., 1.),
            (1., 0.2, 1.),
            (1., 0.1, 1.),
            (1.1, 0., 1.),
            (1.1, 0.1, 1.),
            (0., -1., -1.),
            (0.1, -1., 1.),
            (0., -1.1, 1.),
            (-1.3, -0.5, 1.),
            (-0.7, -0.5, 1.),
            (-1., 0.5, 1.),
            (0.7, -0.5, 1.),
            (1.3, -0.5, 1.),
            (1., 0.5, 1.),
        ] {
            model.vertices.push(RuntimeVertex {
                position: Vec3::new(x, y, 0.),
                normal: Vec3::Z * z,
                uv: Default::default(),
                edge_scale: 0.75,
            });
        }
        model.indices = (0..15).chain([2, 9, 10]).collect();
        model.submeshes = vec![
            SubMesh::new(0, 9, 0),
            SubMesh::new(9, 6, 1),
            SubMesh::new(15, 3, 2),
        ];
        model.edge_scales = vec![0.75; 15];
        model
    }

    #[test]
    fn only_socket_vertices_exclusive_to_face_change() {
        let mut model = fixture();
        suppress_socket_edges(&mut model);
        assert_eq!(&model.edge_scales[..2], &[0., 0.]);
        assert_eq!(&model.edge_scales[2..], &[0.75; 13]);
        assert!(model.vertices.iter().all(|v| v.edge_scale == 0.75));
    }

    #[test]
    fn ambiguous_or_missing_iris_keeps_original_weights() {
        let mut model = fixture();
        model.submeshes[1].index_count = 3;
        suppress_socket_edges(&mut model);
        assert_eq!(model.edge_scales, [0.75; 15]);
        model.submeshes[1].index_count = 6;
        model.materials[1].name = "EyeShadow".into();
        suppress_socket_edges(&mut model);
        assert_eq!(model.edge_scales, [0.75; 15]);
    }
}
