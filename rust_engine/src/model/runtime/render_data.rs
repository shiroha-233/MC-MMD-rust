use super::*;

impl MmdModel {
    /// 设置模型全局变换
    pub fn set_model_transform(&mut self, transform: Mat4) {
        self.model_transform = transform;
    }

    /// 设置模型位置和朝向（用于惯性计算）
    /// x, y, z: Minecraft 世界坐标（方块）。惯性以方块/秒计算，不转换成 PMX 长度单位，
    /// 避免把配置的惯性效果额外放大 10 倍。
    pub fn set_model_position_and_yaw(&mut self, x: f32, y: f32, z: f32, yaw: f32) {
        let cos_y = yaw.cos();
        let sin_y = yaw.sin();
        self.model_transform = Mat4::from_cols(
            Vec4::new(cos_y, 0.0, sin_y, 0.0),
            Vec4::new(0.0, 1.0, 0.0, 0.0),
            Vec4::new(-sin_y, 0.0, cos_y, 0.0),
            Vec4::new(x, y, z, 1.0),
        );
    }

    /// 获取模型全局变换
    pub fn model_transform(&self) -> Mat4 {
        self.model_transform
    }

    /// 设置环境地面、方块碰撞体与双足支撑面采样数据
    pub fn set_environment_colliders(
        &mut self,
        ground_y: Option<f32>,
        model_scale: f32,
        block_aabbs: &[[f32; 6]],
    ) {
        self.env_ground_y = ground_y.filter(|y| y.is_finite());
        self.env_model_scale = if model_scale.is_finite() && model_scale > 1e-4 {
            model_scale
        } else {
            1.0
        };
        self.env_block_aabbs.clear();
        let count = block_aabbs.len().min(16);
        self.env_block_aabbs.extend_from_slice(&block_aabbs[..count]);
    }

    pub(crate) fn locomotion_input_mut(&mut self) -> &mut LocomotionInput {
        &mut self.locomotion_input
    }

    /// 设置 VRM 模型标志
    pub fn set_vrm(&mut self, is_vrm: bool) {
        self.is_vrm = is_vrm;
    }

    /// 是否为 VRM 模型
    pub fn is_vrm(&self) -> bool {
        self.is_vrm
    }

    /// 获取右手矩阵
    pub fn get_right_hand_matrix(&self) -> Mat4 {
        self.get_hand_attachment_matrix(
            "Hand_Attach_R",
            'R',
            &["右手首", "右腕", "right_hand", "RightHand"],
        )
    }

    /// 获取左手矩阵
    pub fn get_left_hand_matrix(&self) -> Mat4 {
        self.get_hand_attachment_matrix(
            "Hand_Attach_L",
            'L',
            &["左手首", "左腕", "left_hand", "LeftHand"],
        )
    }

    /// Evaluated bone global matrix, including bind translation and physics, never an inverse-bind skinning matrix.
    pub fn get_bone_attachment_matrix(&self, name: &str) -> Option<Mat4> {
        self.bone_manager.find_bone_by_name(name)
            .map(|index| self.bone_manager.get_global_transform(index))
    }

    fn get_hand_attachment_matrix(
        &self,
        explicit_name: &str,
        dummy_side: char,
        fallback_names: &[&str],
    ) -> Mat4 {
        // 显式挂点优先于录制时期存在多种分隔符的 MMD Dummy 命名。
        if let Some(index) = find_hand_attachment(&self.bone_manager, explicit_name, dummy_side) {
            return self.bone_manager.get_global_transform(index);
        }
        for name in fallback_names {
            if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                return self.bone_manager.get_global_transform(idx);
            }
        }
        Mat4::IDENTITY
    }

    /// 获取更新后的顶点位置数据指针
    pub fn get_positions_ptr(&self) -> *const f32 {
        self.update_positions_raw.as_ptr()
    }

    /// 获取更新后的法线数据指针
    pub fn get_normals_ptr(&self) -> *const f32 {
        self.update_normals_raw.as_ptr()
    }

    /// 获取 UV 数据指针
    pub fn get_uvs_ptr(&self) -> *const f32 {
        self.update_uvs_raw.as_ptr()
    }

    /// 获取每顶点描边倍率指针
    pub fn get_edge_scales_ptr(&self) -> *const f32 {
        self.edge_scales.as_ptr()
    }

    /// 获取每顶点描边倍率切片（长度不足时自动回退至顶点列表）
    pub fn copy_edge_scales_into(&self, dst: &mut [f32]) -> usize {
        let count = self.vertices.len().min(dst.len());
        if self.edge_scales.len() >= count {
            dst[..count].copy_from_slice(&self.edge_scales[..count]);
        } else {
            for (slot, vertex) in dst[..count].iter_mut().zip(&self.vertices[..count]) {
                *slot = vertex.edge_scale;
            }
        }
        count
    }

    /// 获取索引数据指针
    pub fn get_indices_ptr(&self) -> *const u32 {
        self.indices.as_ptr()
    }

    /// 获取第一人称索引指针；无专用布局时返回空指针。
    pub fn get_first_person_indices_ptr(&mut self) -> *const u32 {
        self.ensure_first_person_mesh();
        self.first_person_mesh
            .as_ref()
            .map_or(std::ptr::null(), |mesh| mesh.indices.as_ptr())
    }

    // ========== 批量子网格元数据（G3 优化）==========

    /// 批量获取所有子网格的渲染元数据，避免 Java 侧逐子网格 JNI 调用
    ///
    /// 输出布局（每子网格 20 字节）：
    /// - offset  0: i32 materialID
    /// - offset  4: i32 beginIndex
    /// - offset  8: i32 vertexCount
    /// - offset 12: f32 alpha（基础材质 alpha，Java 侧再叠加 morph）
    /// - offset 16: u8  isVisible (0/1)
    /// - offset 17: u8  bothFace  (0/1)
    /// - offset 18: u8  hasEdge   (0/1)
    /// - offset 19: u8  padding
    ///
    /// 返回写入的子网格数量
    pub fn batch_get_sub_mesh_data(&self, output: &mut [u8]) -> usize {
        self.write_sub_mesh_data(output, &self.submeshes)
    }

    /// 按单次 Draw 的视图选择原始或第一人称子网格范围。
    pub fn batch_get_sub_mesh_data_for_view(
        &mut self,
        output: &mut [u8],
        first_person_view: bool,
    ) -> usize {
        if first_person_view {
            self.ensure_first_person_mesh();
        }
        let submeshes = if first_person_view {
            self.first_person_mesh
                .as_ref()
                .map_or(self.submeshes.as_slice(), |mesh| mesh.submeshes.as_slice())
        } else {
            self.submeshes.as_slice()
        };
        self.write_sub_mesh_data(output, submeshes)
    }

    fn write_sub_mesh_data(&self, output: &mut [u8], submeshes: &[SubMesh]) -> usize {
        const STRIDE: usize = 20;
        let count = submeshes.len();
        if output.len() < count * STRIDE {
            return 0;
        }

        for (i, submesh) in submeshes.iter().enumerate() {
            let mat_id = submesh.material_id as i32;
            let begin = submesh.begin_index as i32;
            let vert_count = submesh.index_count as i32;
            let alpha = self
                .materials
                .get(submesh.material_id as usize)
                .map(|m| m.diffuse.w)
                .unwrap_or(1.0f32);
            let visible: u8 = if self.is_material_visible(submesh.material_id as usize) {
                1
            } else {
                0
            };
            let mat = self.materials.get(submesh.material_id as usize);
            let both_face: u8 = mat
                .map(|m| if m.is_double_sided() { 1u8 } else { 0u8 })
                .unwrap_or(0u8);
            let has_edge: u8 = mat
                .map(|m| if m.has_edge() { 1u8 } else { 0u8 })
                .unwrap_or(0u8);

            unsafe {
                let p = output.as_mut_ptr().add(i * STRIDE);
                (p as *mut i32).write_unaligned(mat_id);
                (p.add(4) as *mut i32).write_unaligned(begin);
                (p.add(8) as *mut i32).write_unaligned(vert_count);
                (p.add(12) as *mut f32).write_unaligned(alpha);
                *p.add(16) = visible;
                *p.add(17) = both_face;
                *p.add(18) = has_edge;
            }
        }

        count
    }

    /// 按单次 Draw 的视图与 LOD 等级选择子网格范围。
    pub fn batch_get_sub_mesh_data_for_lod(
        &mut self,
        output: &mut [u8],
        lod_level: usize,
        first_person_view: bool,
    ) -> usize {
        if first_person_view {
            return self.batch_get_sub_mesh_data_for_view(output, true);
        }
        let submeshes = if lod_level > 0 {
            self.lod_meshes
                .get(lod_level - 1)
                .map_or(self.submeshes.as_slice(), |lod| lod.submeshes.as_slice())
        } else {
            self.submeshes.as_slice()
        };
        self.write_sub_mesh_data(output, submeshes)
    }

    // ========== 多级 LOD 构建与查询 ==========

    /// 为高面数模型执行基础压缩（>45k 顶点）并构建多级 LOD（>15k 顶点）。
    pub fn build_lod_meshes(&mut self) {
        crate::model::lod::prepare_model_lods(self);
    }

    /// 可用 LOD 层级数（含 LOD0）。
    pub fn lod_level_count(&self) -> usize {
        1 + self.lod_meshes.len()
    }

    /// 指定 LOD 层级的索引数量（越界回退到 LOD0）。
    pub fn lod_index_count(&self, lod_level: usize) -> usize {
        self.lod_indices(lod_level).len()
    }

    /// 指定 LOD 层级的索引切片（越界回退到 LOD0）。
    pub fn lod_indices(&self, lod_level: usize) -> &[u32] {
        if lod_level == 0 {
            &self.indices
        } else {
            self.lod_meshes
                .get(lod_level - 1)
                .map_or(self.indices.as_slice(), |lod| lod.indices.as_slice())
        }
    }

    /// 指定 LOD 层级的活跃顶点数量（LOD0 返回总顶点数）。
    pub fn lod_active_vertex_count(&self, lod_level: usize) -> usize {
        if lod_level == 0 {
            self.vertices.len()
        } else {
            self.lod_meshes
                .get(lod_level - 1)
                .map_or(self.vertices.len(), |lod| lod.active_vertices.len())
        }
    }

    /// 指定 LOD 层级的活跃顶点索引切片（LOD0 为空，表示全量顶点）。
    pub fn lod_active_vertices(&self, lod_level: usize) -> &[u32] {
        if lod_level == 0 {
            &[]
        } else {
            self.lod_meshes
                .get(lod_level - 1)
                .map_or(&[], |lod| lod.active_vertices.as_slice())
        }
    }

    // ========== GPU 蒙皮相关方法 ==========

    /// 初始化 GPU 蒙皮数据（模型加载后调用）
    pub fn init_gpu_skinning_data(&mut self) {
        let vertex_count = self.vertices.len();

        // 初始化骨骼索引和权重缓冲区（每顶点 4 个）
        self.bone_indices = vec![-1; vertex_count * 4];
        self.bone_weights = vec![0.0; vertex_count * 4];

        // 从权重数据填充
        for (i, weight) in self.weights.iter().enumerate() {
            let base = i * 4;
            match weight {
                VertexWeight::Bdef1 { bone } => {
                    self.bone_indices[base] = *bone;
                    self.bone_weights[base] = 1.0;
                }
                VertexWeight::Bdef2 { bones, weight } => {
                    self.bone_indices[base] = bones[0];
                    self.bone_indices[base + 1] = bones[1];
                    self.bone_weights[base] = *weight;
                    self.bone_weights[base + 1] = 1.0 - *weight;
                }
                VertexWeight::Bdef4 { bones, weights } => {
                    for j in 0..4 {
                        self.bone_indices[base + j] = bones[j];
                        self.bone_weights[base + j] = weights[j];
                    }
                }
                VertexWeight::Sdef { bones, weight, .. } => {
                    // SDEF 退化为 BDEF2
                    self.bone_indices[base] = bones[0];
                    self.bone_indices[base + 1] = bones[1];
                    self.bone_weights[base] = *weight;
                    self.bone_weights[base + 1] = 1.0 - *weight;
                }
                VertexWeight::Qdef { bones, weights } => {
                    for j in 0..4 {
                        self.bone_indices[base + j] = bones[j];
                        self.bone_weights[base + j] = weights[j];
                    }
                }
            }
        }

        // 初始化原始顶点数据（未蒙皮）
        self.original_positions = Vec::with_capacity(vertex_count * 3);
        self.original_normals = Vec::with_capacity(vertex_count * 3);

        for vertex in &self.vertices {
            self.original_positions.push(vertex.position.x);
            self.original_positions.push(vertex.position.y);
            self.original_positions.push(vertex.position.z);
            self.original_normals.push(vertex.normal.x);
            self.original_normals.push(vertex.normal.y);
            self.original_normals.push(vertex.normal.z);
        }

        // 调试：检查骨骼索引范围和权重
        let bone_count = self.bone_manager.bone_count();
        let mut max_bone_idx = -1i32;
        let mut invalid_idx_count = 0usize;
        let mut zero_weight_count = 0usize;

        for i in 0..vertex_count {
            let base = i * 4;
            let mut total_weight = 0.0f32;
            let mut valid_bones = 0;

            for j in 0..4 {
                let idx = self.bone_indices[base + j];
                let weight = self.bone_weights[base + j];

                if idx > max_bone_idx {
                    max_bone_idx = idx;
                }
                if idx >= 0 && idx < bone_count as i32 {
                    valid_bones += 1;
                    total_weight += weight;
                } else if idx >= bone_count as i32 {
                    invalid_idx_count += 1;
                }
            }

            if valid_bones > 0 && total_weight < 0.001 {
                zero_weight_count += 1;
            }
        }

        if invalid_idx_count > 0 {
            log::warn!(
                "GPU 蒙皮: 发现 {} 个无效骨骼索引 (>= {})",
                invalid_idx_count,
                bone_count
            );
        }
        if zero_weight_count > 0 {
            log::warn!("GPU 蒙皮: 发现 {} 个顶点权重为0", zero_weight_count);
        }

        log::info!(
            "GPU 蒙皮数据初始化完成: {} 顶点, {} 骨骼, 最大骨骼索引: {}",
            vertex_count,
            bone_count,
            max_bone_idx
        );
    }

    /// 获取骨骼索引数据指针
    pub fn get_bone_indices_ptr(&self) -> *const i32 {
        self.bone_indices.as_ptr()
    }

    /// 获取骨骼索引数据引用
    pub fn get_bone_indices(&self) -> &[i32] {
        &self.bone_indices
    }

    /// 获取骨骼权重数据指针
    pub fn get_bone_weights_ptr(&self) -> *const f32 {
        self.bone_weights.as_ptr()
    }

    /// 获取骨骼权重数据引用
    pub fn get_bone_weights(&self) -> &[f32] {
        &self.bone_weights
    }

    /// 获取物理系统动态骨骼数量
    pub fn get_dynamic_bone_count(&self) -> usize {
        if let Some(ref physics) = self.physics {
            physics.get_dynamic_bone_indices().len()
        } else {
            0
        }
    }

    /// 获取原始顶点位置数据指针
    pub fn get_original_positions_ptr(&self) -> *const f32 {
        self.original_positions.as_ptr()
    }

    /// 获取原始法线数据指针
    pub fn get_original_normals_ptr(&self) -> *const f32 {
        self.original_normals.as_ptr()
    }

    // ========== GPU Morph ==========

    /// 初始化 GPU 顶点 Morph 数据（CSR 稀疏格式）
    ///
    /// 布局：`[ranges: u32 * (vertex_count + 1), entries: (morph_idx, dx_bits, dy_bits, dz_bits) * E]`
    pub fn init_gpu_morph_data(&mut self) {
        if self.gpu_morph_initialized {
            return;
        }

        let vertex_count = self.vertices.len();

        // 收集所有顶点类型的 Morph 索引
        self.vertex_morph_indices = (0..self.morph_manager.morph_count())
            .filter_map(|i| {
                let morph = self.morph_manager.get_morph(i)?;
                if morph.morph_type == crate::morph::MorphType::Vertex
                    && !morph.vertex_offsets.is_empty()
                {
                    Some(i)
                } else {
                    None
                }
            })
            .collect();

        self.vertex_morph_count = self.vertex_morph_indices.len();

        if self.vertex_morph_count == 0 || vertex_count == 0 {
            self.gpu_morph_offsets.clear();
            self.gpu_morph_weights.clear();
            self.gpu_morph_initialized = true;
            return;
        }

        let mut per_vertex: Vec<Vec<(u32, Vec3)>> = vec![Vec::new(); vertex_count];
        for (morph_idx, &global_morph_idx) in self.vertex_morph_indices.iter().enumerate() {
            if let Some(morph) = self.morph_manager.get_morph(global_morph_idx) {
                let m = morph_idx as u32;
                for offset in &morph.vertex_offsets {
                    let vid = offset.vertex_index as usize;
                    if vid >= vertex_count {
                        continue;
                    }
                    let bucket = &mut per_vertex[vid];
                    if let Some((_, existing)) = bucket.iter_mut().find(|(id, _)| *id == m) {
                        *existing += offset.offset;
                    } else {
                        bucket.push((m, offset.offset));
                    }
                }
            }
        }

        let mut total_entries = 0usize;
        for bucket in &mut per_vertex {
            bucket.retain(|(_, delta)| delta.length_squared() > 1e-12);
            total_entries += bucket.len();
        }

        let header_len = vertex_count + 1;
        self.gpu_morph_offsets.clear();
        self.gpu_morph_offsets.reserve(header_len + total_entries * 4);
        self.gpu_morph_offsets.resize(header_len, 0);
        self.gpu_morph_weights = vec![0.0f32; self.vertex_morph_count];

        let mut cursor = 0u32;
        for (vid, bucket) in per_vertex.into_iter().enumerate() {
            self.gpu_morph_offsets[vid] = cursor;
            for (morph_idx, delta) in bucket {
                self.gpu_morph_offsets.push(morph_idx);
                self.gpu_morph_offsets.push(delta.x.to_bits());
                self.gpu_morph_offsets.push(delta.y.to_bits());
                self.gpu_morph_offsets.push(delta.z.to_bits());
                cursor += 1;
            }
        }
        self.gpu_morph_offsets[vertex_count] = cursor;

        self.gpu_morph_initialized = true;
        log::info!(
            "GPU Morph CSR 初始化完成: {} 个顶点 Morph, {} 条稀疏偏移, 数据大小 {:.2} MB",
            self.vertex_morph_count,
            total_entries,
            (self.gpu_morph_offsets.len() * 4) as f64 / 1024.0 / 1024.0
        );
    }

    pub(crate) fn bump_pose_eval_generation(&mut self) {
        self.pose_eval_generation = self.pose_eval_generation.wrapping_add(1).max(1);
    }

    /// 计算并缓存所有 Morph 的有效权重（递归展开 Group/Flip）
    pub(super) fn compute_and_cache_effective_weights(&mut self) {
        let morph_count = self.morph_manager.morph_count();
        if morph_count == 0 {
            self.effective_weights_buf.clear();
            self.effective_weights_generation = self.pose_eval_generation;
            return;
        }
        self.effective_weights_buf.resize(morph_count, 0.0);
        self.effective_weights_buf.fill(0.0);
        self.morph_manager
            .compute_effective_weights_into(&mut self.effective_weights_buf);
        self.effective_weights_generation = self.pose_eval_generation;
    }

    /// 单次锁定读取同一姿态的骨骼全局矩阵与 raw/effective Morph 权重；不触发物理步进。
    pub fn copy_vfx_pose(
        &mut self,
        bone_indices: &[usize],
        raw_morph_indices: &[usize],
        effective_morph_indices: &[usize],
        out_floats: &mut [f32],
    ) -> Result<usize, i32> {
        if bone_indices.len() > 32 || raw_morph_indices.len() + effective_morph_indices.len() > 64 {
            return Err(-3);
        }
        let needed = bone_indices
            .len()
            .checked_mul(16)
            .and_then(|n| n.checked_add(raw_morph_indices.len()))
            .and_then(|n| n.checked_add(effective_morph_indices.len()))
            .ok_or(-6)?;
        if out_floats.len() < needed {
            return Err(-6);
        }

        let bone_count = self.bone_manager.bone_count();
        let morph_count = self.morph_manager.morph_count();

        if !effective_morph_indices.is_empty()
            && (self.effective_weights_generation != self.pose_eval_generation
                || self.effective_weights_buf.len() != morph_count)
        {
            self.compute_and_cache_effective_weights();
        }

        let mut cursor = 0usize;
        for &idx in bone_indices {
            if idx >= bone_count {
                return Err(-2);
            }
            let mat = self.bone_manager.get_global_transform(idx).to_cols_array();
            for v in mat {
                if !v.is_finite() {
                    return Err(-4);
                }
                out_floats[cursor] = v;
                cursor += 1;
            }
        }
        for &idx in raw_morph_indices {
            let Some(morph) = self.morph_manager.get_morph(idx) else {
                return Err(-2);
            };
            if !morph.weight.is_finite() {
                return Err(-4);
            }
            out_floats[cursor] = morph.weight;
            cursor += 1;
        }
        for &idx in effective_morph_indices {
            if idx >= morph_count {
                return Err(-2);
            }
            let weight = self.effective_weights_buf.get(idx).copied().unwrap_or(0.0);
            if !weight.is_finite() {
                return Err(-4);
            }
            out_floats[cursor] = weight;
            cursor += 1;
        }
        Ok(cursor)
    }

    /// 同步 GPU Morph 权重（公共接口，供 JNI 调用）
    pub fn sync_gpu_morph_weights(&mut self) {
        self.compute_and_cache_effective_weights();
        self.sync_gpu_morph_weights_from_cache();
        self.sync_gpu_uv_morph_weights_from_cache();
    }

    /// 同步 GPU 顶点 Morph 有效权重（从已缓存的有效权重读取）
    pub(super) fn sync_gpu_morph_weights_from_cache(&mut self) {
        if !self.gpu_morph_initialized || self.vertex_morph_count == 0 {
            return;
        }
        for (gpu_idx, &morph_idx) in self.vertex_morph_indices.iter().enumerate() {
            if gpu_idx < self.gpu_morph_weights.len()
                && morph_idx < self.effective_weights_buf.len()
            {
                self.gpu_morph_weights[gpu_idx] = self.effective_weights_buf[morph_idx];
            }
        }
    }

    pub fn get_vertex_morph_count(&self) -> usize {
        self.vertex_morph_count
    }

    pub fn get_gpu_morph_offsets_ptr(&self) -> *const u32 {
        self.gpu_morph_offsets.as_ptr()
    }

    pub fn get_gpu_morph_offsets_size(&self) -> usize {
        self.gpu_morph_offsets.len() * 4
    }

    pub fn get_gpu_morph_weights_ptr(&self) -> *const f32 {
        self.gpu_morph_weights.as_ptr()
    }

    pub fn is_gpu_morph_initialized(&self) -> bool {
        self.gpu_morph_initialized
    }

    // ========== GPU UV Morph ==========

    /// 初始化 GPU UV Morph 数据（CSR 稀疏格式）
    ///
    /// 布局：`[ranges: u32 * (vertex_count + 1), entries: (uv_morph_idx, du_bits, dv_bits) * E]`
    pub fn init_gpu_uv_morph_data(&mut self) {
        if self.gpu_uv_morph_initialized {
            return;
        }

        let vertex_count = self.vertices.len();

        // 收集所有 UV 类型的 Morph 索引
        self.uv_morph_indices = (0..self.morph_manager.morph_count())
            .filter_map(|i| {
                let morph = self.morph_manager.get_morph(i)?;
                if (morph.morph_type == crate::morph::MorphType::Uv
                    || morph.morph_type == crate::morph::MorphType::AdditionalUv1)
                    && !morph.uv_offsets.is_empty()
                {
                    Some(i)
                } else {
                    None
                }
            })
            .collect();

        self.uv_morph_count = self.uv_morph_indices.len();

        if self.uv_morph_count == 0 || vertex_count == 0 {
            self.gpu_uv_morph_offsets.clear();
            self.gpu_uv_morph_weights.clear();
            self.gpu_uv_morph_initialized = true;
            return;
        }

        let mut per_vertex: Vec<Vec<(u32, Vec2)>> = vec![Vec::new(); vertex_count];
        for (morph_idx, &global_morph_idx) in self.uv_morph_indices.iter().enumerate() {
            if let Some(morph) = self.morph_manager.get_morph(global_morph_idx) {
                let m = morph_idx as u32;
                for offset in &morph.uv_offsets {
                    let vid = offset.vertex_index as usize;
                    if vid >= vertex_count {
                        continue;
                    }
                    let delta = Vec2::new(offset.offset.x, offset.offset.y);
                    let bucket = &mut per_vertex[vid];
                    if let Some((_, existing)) = bucket.iter_mut().find(|(id, _)| *id == m) {
                        *existing += delta;
                    } else {
                        bucket.push((m, delta));
                    }
                }
            }
        }

        let mut total_entries = 0usize;
        for bucket in &mut per_vertex {
            bucket.retain(|(_, delta)| delta.length_squared() > 1e-12);
            total_entries += bucket.len();
        }

        let header_len = vertex_count + 1;
        self.gpu_uv_morph_offsets.clear();
        self.gpu_uv_morph_offsets.reserve(header_len + total_entries * 3);
        self.gpu_uv_morph_offsets.resize(header_len, 0);
        self.gpu_uv_morph_weights = vec![0.0f32; self.uv_morph_count];

        let mut cursor = 0u32;
        for (vid, bucket) in per_vertex.into_iter().enumerate() {
            self.gpu_uv_morph_offsets[vid] = cursor;
            for (morph_idx, delta) in bucket {
                self.gpu_uv_morph_offsets.push(morph_idx);
                self.gpu_uv_morph_offsets.push(delta.x.to_bits());
                self.gpu_uv_morph_offsets.push(delta.y.to_bits());
                cursor += 1;
            }
        }
        self.gpu_uv_morph_offsets[vertex_count] = cursor;

        self.gpu_uv_morph_initialized = true;
        log::info!(
            "GPU UV Morph CSR 初始化完成: {} 个 UV Morph, {} 条稀疏偏移, 数据大小 {:.2} KB",
            self.uv_morph_count,
            total_entries,
            (self.gpu_uv_morph_offsets.len() * 4) as f64 / 1024.0
        );
    }

    /// 同步 GPU UV Morph 有效权重（从已缓存的有效权重读取）
    pub(super) fn sync_gpu_uv_morph_weights_from_cache(&mut self) {
        if !self.gpu_uv_morph_initialized || self.uv_morph_count == 0 {
            return;
        }
        for (gpu_idx, &morph_idx) in self.uv_morph_indices.iter().enumerate() {
            if gpu_idx < self.gpu_uv_morph_weights.len()
                && morph_idx < self.effective_weights_buf.len()
            {
                self.gpu_uv_morph_weights[gpu_idx] = self.effective_weights_buf[morph_idx];
            }
        }
    }

    /// 获取 UV Morph 数量
    pub fn get_uv_morph_count(&self) -> usize {
        self.uv_morph_count
    }

    /// 获取 GPU UV Morph 偏移数据指针
    pub fn get_gpu_uv_morph_offsets_ptr(&self) -> *const u32 {
        self.gpu_uv_morph_offsets.as_ptr()
    }

    /// 获取 GPU UV Morph 偏移数据大小（字节）
    pub fn get_gpu_uv_morph_offsets_size(&self) -> usize {
        self.gpu_uv_morph_offsets.len() * 4
    }

    /// 获取 GPU UV Morph 权重数据指针
    pub fn get_gpu_uv_morph_weights_ptr(&self) -> *const f32 {
        self.gpu_uv_morph_weights.as_ptr()
    }

    /// GPU UV Morph 是否已初始化
    pub fn is_gpu_uv_morph_initialized(&self) -> bool {
        self.gpu_uv_morph_initialized
    }

    // ========== 材质 Morph 结果访问 ==========

    /// 获取材质 Morph 结果数量
    pub fn get_material_morph_result_count(&self) -> usize {
        self.morph_manager.get_material_morph_results().len()
    }

    /// 获取材质 Morph 结果展平数据（每材质 56 个 float）
    /// 布局：mul[diffuse(4) + specular(3) + specular_strength(1) +
    ///        ambient(3) + edge_color(4) + edge_size(1) + texture_tint(4) +
    ///        environment_tint(4) + toon_tint(4)] = 28 floats
    ///     + add[同上布局] = 28 floats
    /// 渲染时：final = base * mul + add
    pub fn get_material_morph_results_flat(&mut self) -> &[f32] {
        let results = self.morph_manager.get_material_morph_results();
        let expected_len = results.len() * 56;
        self.material_morph_results_flat_cache.clear();
        self.material_morph_results_flat_cache.reserve(expected_len);
        for r in results {
            // 乘算部分 (28 floats)
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.mul.diffuse.x,
                r.mul.diffuse.y,
                r.mul.diffuse.z,
                r.mul.diffuse.w,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.mul.specular.x,
                r.mul.specular.y,
                r.mul.specular.z,
            ]);
            self.material_morph_results_flat_cache
                .push(r.mul.specular_strength);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.mul.ambient.x,
                r.mul.ambient.y,
                r.mul.ambient.z,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.mul.edge_color.x,
                r.mul.edge_color.y,
                r.mul.edge_color.z,
                r.mul.edge_color.w,
            ]);
            self.material_morph_results_flat_cache.push(r.mul.edge_size);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.mul.texture_tint.x,
                r.mul.texture_tint.y,
                r.mul.texture_tint.z,
                r.mul.texture_tint.w,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.mul.environment_tint.x,
                r.mul.environment_tint.y,
                r.mul.environment_tint.z,
                r.mul.environment_tint.w,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.mul.toon_tint.x,
                r.mul.toon_tint.y,
                r.mul.toon_tint.z,
                r.mul.toon_tint.w,
            ]);
            // 加算部分 (28 floats)
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.add.diffuse.x,
                r.add.diffuse.y,
                r.add.diffuse.z,
                r.add.diffuse.w,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.add.specular.x,
                r.add.specular.y,
                r.add.specular.z,
            ]);
            self.material_morph_results_flat_cache
                .push(r.add.specular_strength);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.add.ambient.x,
                r.add.ambient.y,
                r.add.ambient.z,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.add.edge_color.x,
                r.add.edge_color.y,
                r.add.edge_color.z,
                r.add.edge_color.w,
            ]);
            self.material_morph_results_flat_cache.push(r.add.edge_size);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.add.texture_tint.x,
                r.add.texture_tint.y,
                r.add.texture_tint.z,
                r.add.texture_tint.w,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.add.environment_tint.x,
                r.add.environment_tint.y,
                r.add.environment_tint.z,
                r.add.environment_tint.w,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.add.toon_tint.x,
                r.add.toon_tint.y,
                r.add.toon_tint.z,
                r.add.toon_tint.w,
            ]);
        }
        &self.material_morph_results_flat_cache
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn named_attachment_uses_final_bone_global_transform_not_skinning_offset() {
        let mut model = MmdModel::new();
        let mut bone = crate::skeleton::BoneLink::new("head".into());
        bone.initial_position = Vec3::new(1.0, 2.0, 3.0);
        model.bone_manager.add_bone(bone);
        model.bone_manager.build_hierarchy();
        model.bone_manager.update_transforms(false);
        let bind = model.get_bone_attachment_matrix("head").unwrap();
        assert_eq!(bind.w_axis.truncate(), Vec3::new(1.0, 2.0, 3.0));
        assert!(!bind.abs_diff_eq(model.bone_manager.get_skinning_matrices()[0], 1e-5));
        let evaluated = Mat4::from_rotation_translation(Quat::from_rotation_y(0.6), Vec3::new(3.0, 8.0, -4.0));
        model.bone_manager.set_global_transform_physics(0, evaluated);
        assert!(model.get_bone_attachment_matrix("head").unwrap().abs_diff_eq(evaluated, 1e-5));
        assert!(model.get_bone_attachment_matrix("missing").is_none());
    }

    #[test]
    fn model_world_position_for_inertia_stays_in_minecraft_blocks() {
        let mut model = MmdModel::new();
        model.set_model_position_and_yaw(3.0, 4.0, 5.0, 0.0);

        assert_eq!(
            model.model_transform().w_axis.truncate(),
            Vec3::new(3.0, 4.0, 5.0)
        );
    }

    #[test]
    fn copy_edge_scales_preserves_per_vertex_pmx_weights() {
        let mut model = MmdModel::new();
        model.vertices = vec![
            RuntimeVertex { position: Vec3::ZERO, normal: Vec3::Z, uv: Vec2::ZERO, edge_scale: 0.0 },
            RuntimeVertex { position: Vec3::ONE, normal: Vec3::Z, uv: Vec2::ZERO, edge_scale: 1.75 },
        ];
        model.edge_scales = vec![0.0, 1.75];
        let mut out = [0.0f32; 2];
        assert_eq!(model.copy_edge_scales_into(&mut out), 2);
        assert_eq!(out, [0.0, 1.75]);
    }

    #[test]
    fn copy_vfx_pose_matches_c5_group_flip_idempotent_cpu_gpu_and_error_codes() {
        use crate::morph::{GroupMorphOffset, Morph, MorphType};

        let mut model = MmdModel::new();
        let mut bone = crate::skeleton::BoneLink::new("chest".into());
        bone.initial_position = Vec3::new(1.0, 2.0, 3.0);
        model.bone_manager.add_bone(bone);
        model.bone_manager.build_hierarchy();
        model.bone_manager.update_transforms(false);

        // Morph 0: leaf "发光" (raw=0.2)
        // Morph 1: Group "发光组" (weight=0.5, influence=0.6 -> +0.3 to leaf => effective=0.5!)
        // Morph 2: Flip "发光翻页" (weight=0.0 when testing group)
        let leaf = Morph::new("发光".into(), MorphType::Material);
        let mut group = Morph::new("发光组".into(), MorphType::Group);
        group.group_offsets.push(GroupMorphOffset { morph_index: 0, influence: 0.6 });
        let mut flip = Morph::new("发光翻页".into(), MorphType::Flip);
        flip.group_offsets.push(GroupMorphOffset { morph_index: 0, influence: 0.4 });
        flip.group_offsets.push(GroupMorphOffset { morph_index: 0, influence: 0.8 });

        model.morph_manager.add_morph(leaf);
        model.morph_manager.add_morph(group);
        model.morph_manager.add_morph(flip);

        // Test both CPU and GPU paths produce identical raw/effective results.
        for cpu in [true, false] {
            model.set_user_morph_weight(0, 0.2);
            model.set_user_morph_weight(1, 0.5);
            model.set_user_morph_weight(2, 0.0);
            if cpu {
                model.tick_animation(0.0);
            } else {
                model.tick_animation_no_skinning(0.0);
            }
            let mut out = [0.0f32; 32];
            let n = model.copy_vfx_pose(&[0], &[0, 1], &[0], &mut out).unwrap();
            assert_eq!(n, 16 + 2 + 1);
            assert!((out[12] - 1.0).abs() < 1e-5);
            assert!((out[13] - 2.0).abs() < 1e-5);
            assert!((out[14] - 3.0).abs() < 1e-5);
            assert!((out[16] - 0.2).abs() < 1e-5, "leaf raw must be 0.2");
            assert!((out[17] - 0.5).abs() < 1e-5, "group raw must be 0.5");
            assert!((out[18] - 0.5).abs() < 1e-5, "leaf effective must be 0.2 + 0.5*0.6 = 0.5");

            // Double-read in same frame MUST be idempotent (never double-accumulate!).
            let mut out2 = [0.0f32; 32];
            assert_eq!(model.copy_vfx_pose(&[0], &[0, 1], &[0], &mut out2).unwrap(), n);
            assert_eq!(&out[..n], &out2[..n]);
        }

        // Flip morph selects slot 1 (influence=0.8) when weight=0.75.
        model.set_user_morph_weight(0, 0.0);
        model.set_user_morph_weight(1, 0.0);
        model.set_user_morph_weight(2, 0.75);
        let mut out_flip = [0.0f32; 8];
        assert_eq!(model.copy_vfx_pose(&[], &[2], &[0], &mut out_flip).unwrap(), 2);
        assert!((out_flip[0] - 0.75).abs() < 1e-5);
        assert!((out_flip[1] - 0.8).abs() < 1e-5);

        // Error codes: OOB index (-2), over budget (-3), short buffer (-6).
        let mut small = [0.0f32; 1];
        assert_eq!(model.copy_vfx_pose(&[99], &[], &[], &mut [0.0; 16]), Err(-2));
        assert_eq!(model.copy_vfx_pose(&[], &[99], &[], &mut small), Err(-2));
        assert_eq!(model.copy_vfx_pose(&[], &[], &[99], &mut small), Err(-2));
        assert_eq!(model.copy_vfx_pose(&[0; 33], &[], &[], &mut [0.0; 600]), Err(-3));
        assert_eq!(model.copy_vfx_pose(&[], &[0; 40], &[0; 25], &mut [0.0; 65]), Err(-3));
        assert_eq!(model.copy_vfx_pose(&[0], &[], &[], &mut small), Err(-6));
    }
}
