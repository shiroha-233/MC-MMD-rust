//! JNI 原生函数实现

use jni::objects::{JByteBuffer, JClass, JFloatArray, JIntArray, JString};
use jni::sys::{jboolean, jbyte, jfloat, jint, jlong, jstring};
use jni::JNIEnv;
use once_cell::sync::Lazy;
use std::collections::HashMap;
use std::ptr;
use std::sync::{Arc, Mutex};

use super::tacz_arm_target::{
    clear_tacz_arm_diagnostics, clear_tacz_arm_targets, record_tacz_arm_apply_result,
    take_tacz_arm_targets,
};
use crate::animation::fbx_loader;
use crate::animation::{VmdAnimation, VmdFile, VpdFile};
use crate::model::{load_gltf, load_pmx, load_vrm};
use crate::texture::{load_texture, load_texture_limited};

use super::{
    register_animation, register_model, register_texture, ANIMATIONS, FBX_CACHE, MODELS, TEXTURES,
};

// JNI 原生引擎版本号
const VERSION: &str = "v1.10alpha";
const BONE_OVERRIDE_TRANSFORM_STRIDE: usize = 7;
const MAX_PREPARED_VPD: usize = 16;
static PREPARED_VPD: Lazy<Mutex<HashMap<i64, VpdFile>>> = Lazy::new(|| Mutex::new(HashMap::new()));

fn make_override_rotation(qx: f32, qy: f32, qz: f32, qw: f32) -> Option<glam::Quat> {
    if !qx.is_finite() || !qy.is_finite() || !qz.is_finite() || !qw.is_finite() {
        return None;
    }

    let rotation = glam::Quat::from_xyzw(qx, qy, qz, qw);
    if rotation.length_squared() <= f32::EPSILON {
        return None;
    }

    Some(rotation.normalize())
}

/// 获取版本号
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetVersion(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_guard!(env, {
        crate::jni_log::ensure_initialized();
        match env.new_string(VERSION) {
            Ok(s) => s.into_raw(),
            Err(_) => ptr::null_mut(),
        }
    })
}

/// 一次性获取 Rust 通用日志；级别和 target 由 Java 侧映射到 Log4j。
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_TakeRustLogs(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_guard!(env, {
        crate::jni_log::ensure_initialized();
        crate::jni_log::take_buffered_logs()
            .and_then(|message| env.new_string(message).ok())
            .map(|message| message.into_raw())
            .unwrap_or(ptr::null_mut())
    })
}

/// 读取字节
/// # Safety
/// Java 侧必须保证 data 为有效的 Rust 堆指针，pos 在数据范围内
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ReadByte(
    _env: JNIEnv,
    _class: JClass,
    data: jlong,
    pos: jlong,
) -> jbyte {
    jni_guard!(_env, {
        if data == 0 {
            return 0;
        }
        unsafe {
            let ptr = (data + pos) as *const u8;
            *ptr as jbyte
        }
    })
}

/// 复制数据到 ByteBuffer
/// # Safety
/// Java 侧必须保证 data 为有效指针且 len 不超过实际数据长度
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyDataToByteBuffer(
    env: JNIEnv,
    _class: JClass,
    buffer: JByteBuffer,
    data: jlong,
    len: jlong,
) {
    jni_guard!(env, {
        if data == 0 || len <= 0 {
            return;
        }

        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return,
        };
        let capacity = match env.get_direct_buffer_capacity(&buffer) {
            Ok(c) => c,
            Err(_) => return,
        };
        let copy_len = len as usize;
        if copy_len > capacity {
            log::error!(
                "CopyDataToByteBuffer: 长度 {} 超过缓冲区容量 {}，已阻止越界写入",
                copy_len,
                capacity
            );
            return;
        }
        unsafe {
            let src = data as *const u8;
            ptr::copy_nonoverlapping(src, dst, copy_len);
        }
    })
}

// ============================================================================
// 模型相关函数
// ============================================================================

/// 加载 PMX 模型
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_LoadModelPMX(
    env: JNIEnv,
    _class: JClass,
    filename: JString,
    _dir: JString,
    _layer_count: jlong,
) -> jlong {
    jni_guard!(env, {
        let filename_str: String = match env.get_string(&filename) {
            Ok(s) => s.into(),
            Err(_) => return 0,
        };

        match load_pmx(&filename_str) {
            Ok(mut model) => {
                // 自动初始化物理系统
                if !model.rigid_bodies.is_empty() {
                    log::info!(
                        "模型包含 {} 个刚体, {} 个关节, 自动初始化物理",
                        model.rigid_bodies.len(),
                        model.joints.len()
                    );
                    model.init_physics();
                }
                register_model(model)
            }
            Err(e) => {
                log::error!("Failed to load PMX: {}", e);
                0
            }
        }
    })
}

/// 加载 PMD 模型（暂不支持）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_LoadModelPMD(
    _env: JNIEnv,
    _class: JClass,
    _filename: JString,
    _dir: JString,
    _layer_count: jlong,
) -> jlong {
    jni_guard!(_env, {
        log::warn!("PMD format not supported yet");
        0
    })
}

/// 删除模型
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_DeleteModel(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    jni_guard!(_env, {
        clear_tacz_arm_targets(model);
        clear_tacz_arm_diagnostics(model);
        let mut models = MODELS
            .write()
            .unwrap_or_else(super::boundary::reject_poison);
        models.remove(&model);
    })
}

/// 更新模型
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_UpdateModel(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    delta_time: jfloat,
) {
    jni_guard!(_env, {
        let model_handle = model;
        let targets = take_tacz_arm_targets(model);
        let received_mask = targets.map_or(0, |value| value.valid_mask());
        let instance = MODELS
            .read()
            .unwrap_or_else(super::boundary::reject_poison)
            .get(&model)
            .cloned();
        if let Some(model_arc) = instance {
            let mut model = model_arc
                .lock()
                .unwrap_or_else(super::boundary::reject_poison);
            // 更新动画（内部已包含物理更新）
            let outcome = model.tick_animation_with_tacz_targets(delta_time, true, targets);
            record_tacz_arm_apply_result(model_handle, received_mask, outcome);
        }
    })
}

// ============================================================================
// 顶点数据函数
// ============================================================================

/// 获取顶点数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetVertexCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .map(|m| m.lock().unwrap().vertex_count() as jlong)
            .unwrap_or(0)
    })
}

/// 获取顶点位置数据指针
/// # Safety
/// 返回的裸指针仅在当前帧内有效，Java 侧必须在同一帧内完成读取
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetPoss(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .map(|m| {
                let mg = m.lock().unwrap();
                if mg.update_positions_raw.is_empty() {
                    0
                } else {
                    mg.get_positions_ptr() as jlong
                }
            })
            .unwrap_or(0)
    })
}

/// 获取法线数据指针
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetNormals(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .map(|m| {
                let mg = m.lock().unwrap();
                if mg.update_normals_raw.is_empty() {
                    0
                } else {
                    mg.get_normals_ptr() as jlong
                }
            })
            .unwrap_or(0)
    })
}

/// 获取 UV 数据指针
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetUVs(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .map(|m| {
                let mg = m.lock().unwrap();
                if mg.update_uvs_raw.is_empty() {
                    0
                } else {
                    mg.get_uvs_ptr() as jlong
                }
            })
            .unwrap_or(0)
    })
}

/// 获取每顶点描边倍率指针（PMX vertex edge_scale）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetEdgeScales(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .map(|m| {
                let mg = m.lock().unwrap();
                if mg.edge_scales.is_empty() {
                    0
                } else {
                    mg.get_edge_scales_ptr() as jlong
                }
            })
            .unwrap_or(0)
    })
}

/// 复制每顶点描边倍率到 Direct ByteBuffer（线程安全，驱动变宽描边）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyEdgeScalesToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
    vertex_count: jint,
) -> jint {
    jni_guard!(env, {
        if vertex_count <= 0 {
            return 0;
        }
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let count = (vertex_count as usize).min(model.vertices.len());
            if count == 0 {
                return 0;
            }
            let dst = match env.get_direct_buffer_address(&buffer) {
                Ok(p) => p,
                Err(_) => return 0,
            };
            let byte_size = count * std::mem::size_of::<f32>();
            let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
            if byte_size > capacity {
                log::error!(
                    "CopyEdgeScalesToBuffer: 需要 {} 字节, 容量 {}",
                    byte_size,
                    capacity
                );
                return 0;
            }
            let dst_slice = unsafe { std::slice::from_raw_parts_mut(dst as *mut f32, count) };
            let copied = model.copy_edge_scales_into(dst_slice);
            return copied as jint;
        }
        0
    })
}

// ============================================================================
// 索引数据函数
// ============================================================================

/// 获取索引元素大小
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetIndexElementSize(
    _env: JNIEnv,
    _class: JClass,
    _model: jlong,
) -> jlong {
    jni_guard!(_env, {
        4 // u32 索引
    })
}

/// 获取索引数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetIndexCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .map(|m| m.lock().unwrap().index_count() as jlong)
            .unwrap_or(0)
    })
}

/// 获取索引数据指针
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetIndices(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .map(|m| m.lock().unwrap().get_indices_ptr() as jlong)
            .unwrap_or(0)
    })
}

/// 获取第一人称专用索引数量；0 表示复用原始索引。
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetFirstPersonIndexCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .map(|m| m.lock().unwrap().first_person_index_count() as jlong)
            .unwrap_or(0)
    })
}

/// 获取第一人称专用索引数据指针。
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetFirstPersonIndices(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .map(|m| m.lock().unwrap().get_first_person_indices_ptr() as jlong)
            .unwrap_or(0)
    })
}

// ============================================================================
// 材质相关函数
// ============================================================================

/// 获取材质数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .map(|m| m.lock().unwrap().material_count() as jlong)
            .unwrap_or(0)
    })
}

/// 获取材质纹理路径
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialTex(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jstring {
    jni_guard!(env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let idx = pos as usize;
            if idx < model.materials.len() {
                let tex_idx = model.materials[idx].texture_index;
                if tex_idx >= 0 && (tex_idx as usize) < model.texture_paths.len() {
                    if let Ok(s) = env.new_string(&model.texture_paths[tex_idx as usize]) {
                        return s.into_raw();
                    }
                }
            }
        }
        env.new_string("")
            .map(|s| s.into_raw())
            .unwrap_or(ptr::null_mut())
    })
}

/// 获取材质 Sphere 纹理路径
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialSpTex(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jstring {
    jni_guard!(env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let idx = pos as usize;
            if idx < model.materials.len() {
                let env_idx = model.materials[idx].environment_index;
                if env_idx >= 0 && (env_idx as usize) < model.texture_paths.len() {
                    if let Ok(s) = env.new_string(&model.texture_paths[env_idx as usize]) {
                        return s.into_raw();
                    }
                }
            }
        }
        env.new_string("")
            .map(|s| s.into_raw())
            .unwrap_or(ptr::null_mut())
    })
}

/// 获取材质 Toon 纹理路径
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialToonTex(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jstring {
    jni_guard!(env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let idx = pos as usize;
            if idx < model.materials.len() {
                let toon_idx = model.materials[idx].toon_index;
                if toon_idx >= 0 && (toon_idx as usize) < model.texture_paths.len() {
                    if let Ok(s) = env.new_string(&model.texture_paths[toon_idx as usize]) {
                        return s.into_raw();
                    }
                }
            }
        }
        env.new_string("")
            .map(|s| s.into_raw())
            .unwrap_or(ptr::null_mut())
    })
}

// 颜色数据缓存（每种颜色独立缓冲区，避免互相覆盖）
thread_local! {
    static AMBIENT_BUFFER: std::cell::RefCell<[f32; 4]> = std::cell::RefCell::new([0.0; 4]);
    static DIFFUSE_BUFFER: std::cell::RefCell<[f32; 4]> = std::cell::RefCell::new([0.0; 4]);
    static SPECULAR_BUFFER: std::cell::RefCell<[f32; 4]> = std::cell::RefCell::new([0.0; 4]);
}

/// 获取材质环境光颜色指针
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialAmbient(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let idx = pos as usize;
            if idx < model.materials.len() {
                let ambient = model.materials[idx].ambient;
                AMBIENT_BUFFER.with(|buf| {
                    let mut b = buf.borrow_mut();
                    b[0] = ambient.x;
                    b[1] = ambient.y;
                    b[2] = ambient.z;
                    b[3] = 1.0;
                    b.as_ptr() as jlong
                })
            } else {
                0
            }
        } else {
            0
        }
    })
}

/// 获取材质漫反射颜色指针
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialDiffuse(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let idx = pos as usize;
            if idx < model.materials.len() {
                let diffuse = model.materials[idx].diffuse;
                DIFFUSE_BUFFER.with(|buf| {
                    let mut b = buf.borrow_mut();
                    b[0] = diffuse.x;
                    b[1] = diffuse.y;
                    b[2] = diffuse.z;
                    b[3] = diffuse.w;
                    b.as_ptr() as jlong
                })
            } else {
                0
            }
        } else {
            0
        }
    })
}

/// 获取材质高光颜色指针
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialSpecular(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let idx = pos as usize;
            if idx < model.materials.len() {
                let specular = model.materials[idx].specular;
                SPECULAR_BUFFER.with(|buf| {
                    let mut b = buf.borrow_mut();
                    b[0] = specular.x;
                    b[1] = specular.y;
                    b[2] = specular.z;
                    b[3] = 1.0;
                    b.as_ptr() as jlong
                })
            } else {
                0
            }
        } else {
            0
        }
    })
}

/// 获取材质高光强度
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialSpecularPower(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jfloat {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .and_then(|m| {
                let model = m.lock().unwrap();
                model
                    .materials
                    .get(pos as usize)
                    .map(|mat| mat.specular_strength)
            })
            .unwrap_or(1.0)
    })
}

/// 获取材质透明度
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialAlpha(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jfloat {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .and_then(|m| {
                let model = m.lock().unwrap();
                model.materials.get(pos as usize).map(|mat| mat.diffuse.w)
            })
            .unwrap_or(1.0)
    })
}

/// 获取纹理乘法因子指针
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialTextureMulFactor(
    _env: JNIEnv,
    _class: JClass,
    _model: jlong,
    _pos: jlong,
) -> jlong {
    jni_guard!(_env, {
        // 返回默认白色乘法因子
        static DEFAULT_MUL: [f32; 4] = [1.0, 1.0, 1.0, 1.0];
        DEFAULT_MUL.as_ptr() as jlong
    })
}

/// 获取纹理加法因子指针
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialTextureAddFactor(
    _env: JNIEnv,
    _class: JClass,
    _model: jlong,
    _pos: jlong,
) -> jlong {
    jni_guard!(_env, {
        static DEFAULT_ADD: [f32; 4] = [0.0, 0.0, 0.0, 0.0];
        DEFAULT_ADD.as_ptr() as jlong
    })
}

/// 获取 Sphere 纹理乘法因子
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialSpTextureMulFactor(
    _env: JNIEnv,
    _class: JClass,
    _model: jlong,
    _pos: jlong,
) -> jlong {
    jni_guard!(_env, {
        static DEFAULT_MUL: [f32; 4] = [1.0, 1.0, 1.0, 1.0];
        DEFAULT_MUL.as_ptr() as jlong
    })
}

/// 获取 Sphere 纹理加法因子
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialSpTextureAddFactor(
    _env: JNIEnv,
    _class: JClass,
    _model: jlong,
    _pos: jlong,
) -> jlong {
    jni_guard!(_env, {
        static DEFAULT_ADD: [f32; 4] = [0.0, 0.0, 0.0, 0.0];
        DEFAULT_ADD.as_ptr() as jlong
    })
}

/// 获取 Toon 纹理乘法因子
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialToonTextureMulFactor(
    _env: JNIEnv,
    _class: JClass,
    _model: jlong,
    _pos: jlong,
) -> jlong {
    jni_guard!(_env, {
        static DEFAULT_MUL: [f32; 4] = [1.0, 1.0, 1.0, 1.0];
        DEFAULT_MUL.as_ptr() as jlong
    })
}

/// 获取 Toon 纹理加法因子
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialToonTextureAddFactor(
    _env: JNIEnv,
    _class: JClass,
    _model: jlong,
    _pos: jlong,
) -> jlong {
    jni_guard!(_env, {
        static DEFAULT_ADD: [f32; 4] = [0.0, 0.0, 0.0, 0.0];
        DEFAULT_ADD.as_ptr() as jlong
    })
}

/// 获取材质双面标志
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialBothFace(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jboolean {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .and_then(|m| {
                let model = m.lock().unwrap();
                model
                    .materials
                    .get(pos as usize)
                    .map(|mat| mat.is_double_sided())
            })
            .map(|v| if v { 1u8 } else { 0u8 })
            .unwrap_or(0u8)
    })
}

// ============================================================================
// 子网格函数
// ============================================================================

/// 获取子网格数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetSubMeshCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .map(|m| m.lock().unwrap().submesh_count() as jlong)
            .unwrap_or(0)
    })
}

/// 获取子网格材质 ID
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetSubMeshMaterialID(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jint {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let idx = pos as usize;
            if idx < model.submeshes.len() {
                return model.submeshes[idx].material_id;
            }
        }
        0
    })
}

/// 获取子网格起始索引
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetSubMeshBeginIndex(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jint {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let idx = pos as usize;
            if idx < model.submeshes.len() {
                return model.submeshes[idx].begin_index as jint;
            }
        }
        0
    })
}

/// 获取子网格索引数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetSubMeshVertexCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jint {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let idx = pos as usize;
            if idx < model.submeshes.len() {
                return model.submeshes[idx].index_count as jint;
            }
        }
        0
    })
}

// ============================================================================
// 动画相关函数
// ============================================================================

/// 切换动画（支持多动画层）
/// layer: 动画层ID（0-3），0为基础层，1-3为叠加层
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ChangeModelAnim(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    anim: jlong,
    layer: jlong,
) {
    jni_guard!(_env, {
        // 先读取动画并释放锁，避免同时持有 MODELS+ANIMATIONS 双锁
        let anim_opt = {
            let animations = ANIMATIONS.read().unwrap();
            animations.get(&anim).cloned()
        };
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            let layer_id = layer as usize;
            model.set_layer_animation(layer_id, anim_opt);
            model.play_layer(layer_id);
        }
    })
}

/// 重置物理
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ResetModelPhysics(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.reset_physics();
        }
    })
}

/// 加载动画
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_LoadAnimation(
    env: JNIEnv,
    _class: JClass,
    model_handle: jlong,
    filename: JString,
) -> jlong {
    jni_guard!(env, {
        let filename_str: String = match env.get_string(&filename) {
            Ok(s) => s.into(),
            Err(_) => return 0,
        };

        // 支持 "path.fbx#StackName" 语法选择指定 AnimationStack
        let (file_path, stack_name) = if let Some(pos) = filename_str.rfind('#') {
            let lower = filename_str[..pos].to_ascii_lowercase();
            if lower.ends_with(".fbx") {
                (&filename_str[..pos], Some(&filename_str[pos + 1..]))
            } else {
                (filename_str.as_str(), None)
            }
        } else {
            (filename_str.as_str(), None)
        };

        let lower = file_path.to_ascii_lowercase();
        let is_fbx = lower.ends_with(".fbx");

        // FBX 手臂校正需要模型骨骼位置，先提取后释放 MODELS 锁
        let arm_positions = if is_fbx {
            let models = MODELS.read().unwrap();
            if let Some(model_arc) = models.get(&model_handle) {
                let model = model_arc.lock().unwrap();
                let mut pos = std::collections::HashMap::new();
                for name in &[
                    "左肩",
                    "左腕",
                    "左ひじ",
                    "左手首",
                    "右肩",
                    "右腕",
                    "右ひじ",
                    "右手首",
                ] {
                    if let Some(idx) = model.bone_manager.find_bone_by_name(name) {
                        if let Some(bone) = model.bone_manager.get_bone(idx) {
                            pos.insert(name.to_string(), bone.initial_position);
                        }
                    }
                }
                pos
            } else {
                std::collections::HashMap::new()
            }
        } else {
            std::collections::HashMap::new()
        };

        let result = if is_fbx {
            // 使用 FBX 缓存避免重复解析大文件
            let cache = {
                let cache_map = FBX_CACHE.read().unwrap();
                cache_map.get(file_path).cloned()
            };
            let cache = match cache {
                Some(c) => c,
                None => match fbx_loader::FbxCache::load(file_path) {
                    Ok(c) => {
                        let arc = Arc::new(c);
                        let mut cache_map = FBX_CACHE.write().unwrap();
                        cache_map.insert(file_path.to_string(), arc.clone());
                        arc
                    }
                    Err(e) => {
                        log::error!("FBX 解析失败: {}", e);
                        return 0;
                    }
                },
            };
            cache.load_animation(stack_name).map(|mut anim| {
                fbx_loader::apply_arm_retarget_correction_with_reference(
                    &mut anim,
                    &arm_positions,
                    Some(cache.arm_reference_dirs()),
                );
                register_animation(anim)
            })
        } else {
            VmdFile::load(file_path).map(|vmd| register_animation(VmdAnimation::from_vmd_file(vmd)))
        };

        match result {
            Ok(handle) => handle,
            Err(e) => {
                log::error!("Failed to load animation: {}", e);
                0
            }
        }
    })
}

/// 预加载 FBX 文件到缓存（避免首次加载动画时阻塞）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_PreloadFbxFile(
    env: JNIEnv,
    _class: JClass,
    filename: JString,
) -> jboolean {
    jni_guard!(env, {
        let path: String = match env.get_string(&filename) {
            Ok(s) => s.into(),
            Err(_) => return 0,
        };
        {
            let cache_map = FBX_CACHE.read().unwrap();
            if cache_map.contains_key(&path) {
                return 1; // 已缓存
            }
        }
        match fbx_loader::FbxCache::load(&path) {
            Ok(c) => {
                let mut cache_map = FBX_CACHE.write().unwrap();
                cache_map.insert(path, Arc::new(c));
                1
            }
            Err(e) => {
                log::error!("FBX 预加载失败: {}", e);
                0
            }
        }
    })
}

/// 列出 FBX 文件中所有 AnimationStack 名称（JSON 数组）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ListFbxStacks(
    env: JNIEnv,
    _class: JClass,
    filename: JString,
) -> jstring {
    jni_guard!(env, {
        let path: String = match env.get_string(&filename) {
            Ok(s) => s.into(),
            Err(_) => return ptr::null_mut(),
        };
        // 优先从缓存获取
        let stacks = {
            let cache_map = FBX_CACHE.read().unwrap();
            cache_map.get(&path).map(|c| c.stack_names().to_vec())
        };
        let stacks = match stacks {
            Some(s) => s,
            None => match fbx_loader::list_fbx_stacks(&path) {
                Ok(s) => s,
                Err(e) => {
                    log::error!("列出 FBX Stack 失败: {}", e);
                    return ptr::null_mut();
                }
            },
        };
        let json = serde_json::to_string(&stacks).unwrap_or_else(|_| "[]".to_string());
        match env.new_string(&json) {
            Ok(s) => s.into_raw(),
            Err(_) => ptr::null_mut(),
        }
    })
}

/// 清除 FBX 文件缓存
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ClearFbxCache(
    _env: JNIEnv,
    _class: JClass,
) {
    jni_guard!(_env, {
        let mut cache_map = FBX_CACHE.write().unwrap();
        cache_map.clear();
    })
}

/// 删除动画
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_DeleteAnimation(
    _env: JNIEnv,
    _class: JClass,
    anim: jlong,
) {
    jni_guard!(_env, {
        let mut animations = ANIMATIONS
            .write()
            .unwrap_or_else(super::boundary::reject_poison);
        animations.remove(&anim);
    })
}

/// 查询动画是否包含相机数据
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_HasCameraData(
    _env: JNIEnv,
    _class: JClass,
    anim: jlong,
) -> jboolean {
    jni_guard!(_env, {
        let animations = ANIMATIONS.read().unwrap();
        if let Some(animation) = animations.get(&anim) {
            if animation.has_camera() {
                1u8
            } else {
                0u8
            }
        } else {
            0u8
        }
    })
}

/// 获取动画最大帧数（包含相机轨道）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetAnimMaxFrame(
    _env: JNIEnv,
    _class: JClass,
    anim: jlong,
) -> jfloat {
    jni_guard!(_env, {
        let animations = ANIMATIONS.read().unwrap();
        if let Some(animation) = animations.get(&anim) {
            animation.max_frame() as jfloat
        } else {
            0.0
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetCameraEndFrame(
    _env: JNIEnv,
    _class: JClass,
    anim: jlong,
) -> jfloat {
    jni_guard!(_env, {
        ANIMATIONS
            .read()
            .unwrap()
            .get(&anim)
            .and_then(|a| a.camera_end_frame())
            .map_or(-1.0, |f| f as f32)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMotionEndFrame(
    _env: JNIEnv,
    _class: JClass,
    anim: jlong,
) -> jfloat {
    jni_guard!(_env, {
        ANIMATIONS
            .read()
            .unwrap()
            .get(&anim)
            .and_then(|a| a.motion_end_frame())
            .map_or(-1.0, |f| f as f32)
    })
}

/// 获取相机变换数据，写入 ByteBuffer
/// 布局: pos_x, pos_y, pos_z (3×f32) + rot_x, rot_y, rot_z (3×f32) + fov (f32) + is_perspective (i32) = 32 字节
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetCameraTransform(
    env: JNIEnv,
    _class: JClass,
    anim: jlong,
    frame: jfloat,
    buffer: JByteBuffer,
) {
    jni_guard!(env, {
        let animations = ANIMATIONS.read().unwrap();
        if let Some(animation) = animations.get(&anim) {
            let transform = animation.get_camera_transform(frame);

            let dst = match env.get_direct_buffer_address(&buffer) {
                Ok(p) => p,
                Err(_) => return,
            };
            let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
            if capacity < 32 {
                log::error!("GetCameraTransform: 缓冲区容量 {} < 32 字节", capacity);
                return;
            }
            unsafe {
                let ptr = dst as *mut f32;
                // position (3 × f32)
                *ptr.add(0) = transform.position.x;
                *ptr.add(1) = transform.position.y;
                *ptr.add(2) = transform.position.z;
                // rotation (3 × f32, 欧拉角弧度)
                *ptr.add(3) = transform.rotation.x;
                *ptr.add(4) = transform.rotation.y;
                *ptr.add(5) = transform.rotation.z;
                // fov (f32)
                *ptr.add(6) = transform.fov;
                // is_perspective (i32, 0/1)
                let i_ptr = ptr.add(7) as *mut i32;
                *i_ptr = if transform.is_perspective { 1 } else { 0 };
            }
        }
    })
}

/// 查询动画是否包含骨骼关键帧
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_HasBoneData(
    _env: JNIEnv,
    _class: JClass,
    anim: jlong,
) -> jboolean {
    jni_guard!(_env, {
        let animations = ANIMATIONS.read().unwrap();
        if let Some(animation) = animations.get(&anim) {
            if animation.has_bones() {
                1u8
            } else {
                0u8
            }
        } else {
            0u8
        }
    })
}

/// 查询动画是否包含表情关键帧
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_HasMorphData(
    _env: JNIEnv,
    _class: JClass,
    anim: jlong,
) -> jboolean {
    jni_guard!(_env, {
        let animations = ANIMATIONS.read().unwrap();
        if let Some(animation) = animations.get(&anim) {
            if animation.has_morphs() {
                1u8
            } else {
                0u8
            }
        } else {
            0u8
        }
    })
}

/// 将 source 动画的骨骼和 Morph 数据合并到 target 动画中
/// 实现方式：克隆 target → 合并 source → 替换回 HashMap
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_MergeAnimation(
    _env: JNIEnv,
    _class: JClass,
    target: jlong,
    source: jlong,
) {
    jni_guard!(_env, {
        // 先读取并克隆两个动画，避免借用冲突
        let (target_clone, source_ref) = {
            let animations = ANIMATIONS.read().unwrap();
            let t = animations.get(&target).cloned();
            let s = animations.get(&source).cloned();
            (t, s)
        };

        if let (Some(target_arc), Some(source_arc)) = (target_clone, source_ref) {
            let mut merged = (*target_arc).clone();
            merged.merge(&source_arc);
            // 写回 HashMap，替换原 target
            let mut animations = ANIMATIONS.write().unwrap();
            animations.insert(target, Arc::new(merged));
        }
    })
}

/// 设置模型全局变换（用于人物移动时传递位置给物理系统）
/// 传入 4x4 矩阵的 16 个 float 值（列主序）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetModelTransform(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    m00: jfloat,
    m01: jfloat,
    m02: jfloat,
    m03: jfloat,
    m10: jfloat,
    m11: jfloat,
    m12: jfloat,
    m13: jfloat,
    m20: jfloat,
    m21: jfloat,
    m22: jfloat,
    m23: jfloat,
    m30: jfloat,
    m31: jfloat,
    m32: jfloat,
    m33: jfloat,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            let transform = glam::Mat4::from_cols_array(&[
                m00, m01, m02, m03, m10, m11, m12, m13, m20, m21, m22, m23, m30, m31, m32, m33,
            ]);
            model.set_model_transform(transform);
        }
    })
}

/// Owner root is in world blocks; buffer contains attachment and render scales, never a camera matrix.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetPropPhysicsAttachment(
    env: JNIEnv,
    _class: JClass,
    prop: jlong,
    owner: jlong,
    buffer: JByteBuffer,
    byte_length: jint,
) -> jboolean {
    jni_guard!(env, {
        if byte_length != 64 {
            return 0;
        }
        if prop == owner {
            return 0;
        }
        let Ok(address) = env.get_direct_buffer_address(&buffer) else {
            return 0;
        };
        if env.get_direct_buffer_capacity(&buffer).unwrap_or(0) < 64 {
            return 0;
        }
        let bytes = unsafe { std::slice::from_raw_parts(address, 64) };
        let values: [f32; 16] = std::array::from_fn(|i| {
            f32::from_le_bytes(bytes[i * 4..i * 4 + 4].try_into().unwrap())
        });
        let owner_world = {
            let models = MODELS.read().unwrap();
            let Some(model) = models.get(&owner) else {
                return 0;
            };
            let model = model.lock().unwrap();
            model.model_transform()
        };
        let models = MODELS.read().unwrap();
        let Some(model) = models.get(&prop) else {
            return 0;
        };
        let mut model = model.lock().unwrap();
        model.set_prop_attachment_transform(owner_world * glam::Mat4::from_cols_array(&values))
            as jboolean
    })
}

fn prop_indices(env: &JNIEnv, indices: &JIntArray) -> Result<Vec<usize>, jint> {
    let count = env.get_array_length(indices).map_err(|_| -6)?;
    if !(0..=4096).contains(&count) {
        return Err(-6);
    }
    let mut values = vec![0; count as usize];
    env.get_int_array_region(indices, 0, &mut values)
        .map_err(|_| -6)?;
    values
        .into_iter()
        .map(|index| usize::try_from(index).map_err(|_| -2))
        .collect()
}

fn prop_values(env: &JNIEnv, array: &JFloatArray, count: usize) -> Result<Vec<f32>, jint> {
    if env.get_array_length(array).ok() != Some(count as jint) {
        return Err(-6);
    }
    let mut values = vec![0.0; count];
    env.get_float_array_region(array, 0, &mut values)
        .map_err(|_| -6)?;
    Ok(values)
}

/// Validates and commits both inputs under one model lock. Rejection preserves the old state.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetPropBindings(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    parent_indices: JIntArray,
    matrices: JFloatArray,
    window_indices: JIntArray,
    windows: JFloatArray,
) -> jint {
    jni_guard!(env, -7, {
        let result = (|| -> Result<(), jint> {
            let indices = prop_indices(&env, &parent_indices)?;
            let values = prop_values(&env, &matrices, indices.len() * 16)?;
            let parents: Vec<_> = indices
                .into_iter()
                .zip(values.chunks_exact(16))
                .map(|(index, values)| {
                    let matrix = std::array::from_fn(|i| values[i]);
                    (index, glam::Mat4::from_cols_array(&matrix))
                })
                .collect();
            let indices = prop_indices(&env, &window_indices)?;
            let values = prop_values(&env, &windows, indices.len() * 2)?;
            let frame = |value: f32| -> Result<u32, jint> {
                if !value.is_finite()
                    || value < 0.0
                    || value as f64 > u32::MAX as f64
                    || (value - value.round()).abs() > 1e-3
                {
                    Err(-5)
                } else {
                    Ok(value.round() as u32)
                }
            };
            let mut parsed = Vec::with_capacity(indices.len());
            for (index, values) in indices.into_iter().zip(values.chunks_exact(2)) {
                parsed.push((
                    index,
                    crate::animation::OutsideParentWindow {
                        previous: frame(values[0])?,
                        next: frame(values[1])?,
                    },
                ));
            }
            let models = MODELS.read().unwrap_or_else(super::boundary::reject_poison);
            let model = models.get(&handle).ok_or(-1)?;
            let mut model = model.lock().unwrap_or_else(super::boundary::reject_poison);
            model
                .set_prop_bindings(&parents, &parsed)
                .map_err(|error| error as jint)
        })();
        result.err().unwrap_or(0)
    })
}

/// Fixed global/local/rest packet. Returns matrix count (3), or a binding error code.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetPropBonePosePacket(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    index: jint,
    buffer: JByteBuffer,
    byte_length: jint,
) -> jint {
    jni_guard!(env, -7, {
        if byte_length != 192 || env.get_direct_buffer_capacity(&buffer).unwrap_or(0) < 192 {
            return -6;
        }
        let Ok(index) = usize::try_from(index) else {
            return -2;
        };
        let Ok(address) = env.get_direct_buffer_address(&buffer) else {
            return -6;
        };
        let models = MODELS.read().unwrap_or_else(super::boundary::reject_poison);
        let Some(model) = models.get(&handle) else {
            return -1;
        };
        let model = model.lock().unwrap_or_else(super::boundary::reject_poison);
        let Some((global, local)) = model.prop_bone_pose(index) else {
            return -2;
        };
        let Some(origin) = model.prop_bone_origin(index) else {
            return -2;
        };
        let bytes = unsafe { std::slice::from_raw_parts_mut(address, 192) };
        for (i, value) in global
            .to_cols_array()
            .into_iter()
            .chain(local.to_cols_array())
            .chain(origin.to_cols_array())
            .enumerate()
        {
            bytes[i * 4..i * 4 + 4].copy_from_slice(&value.to_le_bytes());
        }
        3
    })
}

/// Legacy split input; production callers use SetPropBindings.
/// Replaces the complete prop external-parent input before its regular animation/physics update.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetPropBoneParents(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    indices: JIntArray,
    matrices: JFloatArray,
) -> jboolean {
    jni_guard!(env, {
        let Ok(count) = env.get_array_length(&indices) else {
            return 0;
        };
        if !(0..=4096).contains(&count) || env.get_array_length(&matrices).ok() != Some(count * 16)
        {
            return 0;
        }
        let mut names = vec![0; count as usize];
        let mut values = vec![0.0; count as usize * 16];
        if env.get_int_array_region(&indices, 0, &mut names).is_err()
            || env
                .get_float_array_region(&matrices, 0, &mut values)
                .is_err()
        {
            return 0;
        }
        let mut parents = Vec::with_capacity(names.len());
        for (index, data) in names.into_iter().zip(values.chunks_exact(16)) {
            let Ok(index) = usize::try_from(index) else {
                return 0;
            };
            let columns: [f32; 16] = data.try_into().unwrap();
            parents.push((index, glam::Mat4::from_cols_array(&columns)));
        }
        let models = MODELS.read().unwrap();
        let Some(model) = models.get(&handle) else {
            return 0;
        };
        let result = model.lock().unwrap().set_prop_bone_parents(&parents);
        result as jboolean
    })
}

/// Replaces each prop bone's VMD outside-parent switch window.
/// `windows` stores two f32 values per index: previous frame and next frame.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetPropBoneWindows(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    indices: JIntArray,
    windows: JFloatArray,
) -> jboolean {
    jni_guard!(env, {
        let Ok(count) = env.get_array_length(&indices) else {
            return 0;
        };
        if !(0..=4096).contains(&count) || env.get_array_length(&windows).ok() != Some(count * 2) {
            return 0;
        }
        let mut names = vec![0; count as usize];
        let mut values = vec![0.0; count as usize * 2];
        if env.get_int_array_region(&indices, 0, &mut names).is_err()
            || env
                .get_float_array_region(&windows, 0, &mut values)
                .is_err()
        {
            return 0;
        }
        let frame = |value: f32| -> Option<u32> {
            if !value.is_finite()
                || value < 0.0
                || value > u32::MAX as f32
                || (value - value.round()).abs() > 1e-3
            {
                None
            } else {
                Some(value.round() as u32)
            }
        };
        let mut parsed = Vec::with_capacity(names.len());
        for (index, window) in names.into_iter().zip(values.chunks_exact(2)) {
            let Ok(index) = usize::try_from(index) else {
                return 0;
            };
            let Some(previous) = frame(window[0]) else {
                return 0;
            };
            let Some(next) = frame(window[1]) else {
                return 0;
            };
            if next != 0 && previous >= next {
                return 0;
            }
            parsed.push((
                index,
                crate::animation::OutsideParentWindow { previous, next },
            ));
        }
        let models = MODELS.read().unwrap();
        let Some(model) = models.get(&handle) else {
            return 0;
        };
        let result = model.lock().unwrap().set_prop_bone_windows(&parsed);
        result as jboolean
    })
}

/// Global/local matrices, plus local rest origin when the buffer has at least 192 bytes.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetPropBonePose(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    index: jint,
    buffer: JByteBuffer,
) -> jboolean {
    jni_guard!(env, {
        let Ok(index) = usize::try_from(index) else {
            return 0;
        };
        let Ok(address) = env.get_direct_buffer_address(&buffer) else {
            return 0;
        };
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if capacity < 128 {
            return 0;
        }
        let models = MODELS.read().unwrap();
        let Some(model) = models.get(&handle) else {
            return 0;
        };
        let model = model.lock().unwrap();
        let Some((global, local)) = model.prop_bone_pose(index) else {
            return 0;
        };
        let bytes = unsafe { std::slice::from_raw_parts_mut(address, 128) };
        for (i, value) in global
            .to_cols_array()
            .into_iter()
            .chain(local.to_cols_array())
            .enumerate()
        {
            bytes[i * 4..i * 4 + 4].copy_from_slice(&value.to_le_bytes());
        }
        if capacity >= 192 {
            let Some(origin) = model.prop_bone_origin(index) else {
                return 0;
            };
            let bytes = unsafe { std::slice::from_raw_parts_mut(address.add(128), 64) };
            for (i, value) in origin.to_cols_array().into_iter().enumerate() {
                bytes[i * 4..i * 4 + 4].copy_from_slice(&value.to_le_bytes());
            }
        }
        1
    })
}

/// Preview-only zero-time pose evaluation. No Bullet step or CPU/GPU skinning is performed.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_EvaluatePropPose(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jboolean {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        let Some(model) = models.get(&handle) else {
            return 0;
        };
        model.lock().unwrap().tick_animation_no_skinning(0.0);
        1
    })
}

/// 设置模型位置和朝向（简化版，用于惯性计算）
/// pos_x, pos_y, pos_z: 模型位置（已缩放）
/// yaw: 人物朝向角度（弧度）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetModelPositionAndYaw(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos_x: jfloat,
    pos_y: jfloat,
    pos_z: jfloat,
    yaw: jfloat,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.set_model_position_and_yaw(pos_x, pos_y, pos_z, yaw);
        }
    })
}

/// 设置头部角度
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetHeadAngle(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    head_x: jfloat,
    head_y: jfloat,
    head_z: jfloat,
    _is_head_in_sync: jboolean,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.set_head_angle(head_x, head_y, head_z);
        }
    })
}

/// 设置眼球追踪角度（眼睛看向摄像头）
/// eye_x: 上下看的角度（弧度，正值向上）
/// eye_y: 左右看的角度（弧度，正值向左）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetEyeAngle(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    eye_x: jfloat,
    eye_y: jfloat,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.set_eye_angle(eye_x, eye_y);
        }
    })
}

/// 设置眼球最大转动角度
/// max_angle: 最大角度（弧度），默认 0.35（约 20 度）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetEyeMaxAngle(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    max_angle: jfloat,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.set_eye_max_angle(max_angle);
        }
    })
}

/// 启用/禁用眼球追踪
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetEyeTrackingEnabled(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    enabled: jboolean,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.set_eye_tracking_enabled(enabled != 0);
        }
    })
}

/// 获取眼球追踪是否启用
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsEyeTrackingEnabled(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .map(|m| {
                let model = m.lock().unwrap();
                if model.is_eye_tracking_enabled() {
                    1u8
                } else {
                    0u8
                }
            })
            .unwrap_or(0u8)
    })
}

/// 启用/禁用自动眨眼
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetAutoBlinkEnabled(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    enabled: jboolean,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.set_auto_blink_enabled(enabled != 0);
        }
    })
}

/// 获取自动眨眼是否启用
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsAutoBlinkEnabled(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .map(|m| {
                let model = m.lock().unwrap();
                if model.is_auto_blink_enabled() {
                    1u8
                } else {
                    0u8
                }
            })
            .unwrap_or(0u8)
    })
}

/// 设置眨眼参数
/// interval: 眨眼间隔（秒），默认 4.0
/// duration: 眨眼持续时间（秒），默认 0.15
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetBlinkParams(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    interval: jfloat,
    duration: jfloat,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.set_blink_params(interval, duration);
        }
    })
}

// ============================================================================
// 动画层控制函数（新增）
// ============================================================================

/// 设置动画层权重
/// layer: 动画层ID（0-3）
/// weight: 权重值（0.0 - 1.0）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetLayerWeight(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
    weight: jfloat,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.set_layer_weight(layer as usize, weight);
        }
    })
}

/// 设置动画层播放速度
/// layer: 动画层ID（0-3）
/// speed: 速度倍率（0.0+，1.0为正常速度）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetLayerSpeed(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
    speed: jfloat,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.set_layer_speed(layer as usize, speed);
        }
    })
}

/// 跳转到指定帧
/// layer: 动画层ID（0-3）
/// frame: 目标帧号
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SeekLayer(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
    frame: jfloat,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.seek_layer(layer as usize, frame);
        }
    })
}

/// 带过渡地切换指定层的动画（姿态缓存过渡）
///
/// 从当前骨骼姿态平滑过渡到新动画，避免动作切换时的突兀感。
///
/// # 参数
/// - model: 模型句柄
/// - layer: 动画层ID（0-3）
/// - animation: 动画句柄（0表示清除动画）
/// - transition_time: 过渡时间（秒），推荐 0.2 ~ 0.5 秒
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_TransitionLayerTo(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
    animation: jlong,
    transition_time: jfloat,
) {
    jni_guard!(_env, {
        let anim = if animation != 0 {
            let animations = ANIMATIONS.read().unwrap();
            animations.get(&animation).cloned()
        } else {
            None
        };
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.transition_layer_to(layer as usize, anim, transition_time);
        }
    })
}

/// 检测层动画是否播放完毕（非循环动画到达末帧）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsLayerAnimationFinished(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
) -> jboolean {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            if model.is_layer_finished(layer as usize) {
                1
            } else {
                0
            }
        } else {
            1 // 无模型视为已完成
        }
    })
}

/// 设置层骨骼遮罩（按根骨骼名，仅影响该骨骼及其子孙）
/// bone_name 为 null 时清除遮罩
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetLayerBoneMask(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
    bone_name: JString,
) -> jboolean {
    jni_guard!(env, {
        let name_opt: Option<String> = if bone_name.is_null() {
            None
        } else {
            match env.get_string(&bone_name) {
                Ok(s) => Some(s.into()),
                Err(_) => return 0,
            }
        };

        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            let ok = model.set_layer_bone_mask_by_name(layer as usize, name_opt.as_deref());
            if ok {
                1
            } else {
                0
            }
        } else {
            0
        }
    })
}

/// 设置层骨骼排除集（按根骨骼名，该骨骼及其子孙不受动画影响）
/// bone_name 为 null 时清除排除
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetLayerBoneExclude(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
    bone_name: JString,
) -> jboolean {
    jni_guard!(env, {
        let name_opt: Option<String> = if bone_name.is_null() {
            None
        } else {
            match env.get_string(&bone_name) {
                Ok(s) => Some(s.into()),
                Err(_) => return 0,
            }
        };

        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            let ok = model.set_layer_bone_exclude_by_name(layer as usize, name_opt.as_deref());
            if ok {
                1
            } else {
                0
            }
        } else {
            0
        }
    })
}

/// 设置动画层是否循环播放
/// loop_play: true=循环，false=播放到尾帧后停留
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetLayerLoop(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
    loop_play: jboolean,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.set_layer_loop(layer as usize, loop_play != 0);
        }
    })
}

// ============================================================================
// 纹理相关函数
// ============================================================================

/// 加载纹理
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_LoadTexture(
    env: JNIEnv,
    _class: JClass,
    filename: JString,
) -> jlong {
    jni_guard!(env, {
        let filename_str: String = match env.get_string(&filename) {
            Ok(s) => s.into(),
            Err(_) => return 0,
        };

        match load_texture(&filename_str) {
            Ok(texture) => register_texture(texture),
            Err(e) => {
                log::error!("Failed to load texture: {}", e);
                0
            }
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_LoadTextureLimited(
    env: JNIEnv, _class: JClass, filename: JString, pixel_limit: jint,
) -> jlong {
    jni_guard!(env, {
        if !(1..=4096 * 4096).contains(&pixel_limit) { return 0; }
        let Ok(filename) = env.get_string(&filename) else { return 0 };
        let filename: String = filename.into();
        match load_texture_limited(std::path::Path::new(&filename), pixel_limit as u32) {
            Ok(texture) => register_texture(texture),
            Err(error) => {
                log::warn!("[FX] {}", error);
                0
            }
        }
    })
}

/// 删除纹理
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_DeleteTexture(
    _env: JNIEnv,
    _class: JClass,
    tex: jlong,
) {
    jni_guard!(_env, {
        let mut textures = TEXTURES
            .write()
            .unwrap_or_else(super::boundary::reject_poison);
        textures.remove(&tex);
    })
}

/// 获取纹理宽度
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetTextureX(
    _env: JNIEnv,
    _class: JClass,
    tex: jlong,
) -> jint {
    jni_guard!(_env, {
        let textures = TEXTURES.read().unwrap();
        textures.get(&tex).map(|t| t.width as jint).unwrap_or(0)
    })
}

/// 获取纹理高度
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetTextureY(
    _env: JNIEnv,
    _class: JClass,
    tex: jlong,
) -> jint {
    jni_guard!(_env, {
        let textures = TEXTURES.read().unwrap();
        textures.get(&tex).map(|t| t.height as jint).unwrap_or(0)
    })
}

/// 获取纹理数据指针
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetTextureData(
    _env: JNIEnv,
    _class: JClass,
    tex: jlong,
) -> jlong {
    jni_guard!(_env, {
        let textures = TEXTURES.read().unwrap();
        textures
            .get(&tex)
            .map(|t| t.data.as_ptr() as jlong)
            .unwrap_or(0)
    })
}

/// 检查纹理是否有透明通道
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_TextureHasAlpha(
    _env: JNIEnv,
    _class: JClass,
    tex: jlong,
) -> jboolean {
    jni_guard!(_env, {
        let textures = TEXTURES.read().unwrap();
        textures
            .get(&tex)
            .map(|t| if t.has_alpha { 1u8 } else { 0u8 })
            .unwrap_or(0u8)
    })
}

// ============================================================================
// 矩阵相关函数
// ============================================================================

/// 矩阵存储（使用 HashMap + ID，避免 Vec 扩容导致指针失效）
static MATRICES: Lazy<Mutex<std::collections::HashMap<i64, glam::Mat4>>> =
    Lazy::new(|| Mutex::new(std::collections::HashMap::new()));

/// 矩阵 ID 计数器
fn next_matrix_id() -> i64 {
    use std::sync::atomic::{AtomicI64, Ordering};
    static MAT_COUNTER: AtomicI64 = AtomicI64::new(1);
    MAT_COUNTER.fetch_add(1, Ordering::SeqCst)
}

/// 创建矩阵
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CreateMat(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    jni_guard!(_env, {
        let id = next_matrix_id();
        let mut matrices = MATRICES.lock().unwrap();
        matrices.insert(id, glam::Mat4::IDENTITY);
        id
    })
}

/// 删除矩阵
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_DeleteMat(
    _env: JNIEnv,
    _class: JClass,
    mat: jlong,
) {
    jni_guard!(_env, {
        let mut matrices = MATRICES
            .lock()
            .unwrap_or_else(super::boundary::reject_poison);
        matrices.remove(&mat);
    })
}

/// 将矩阵数据复制到 ByteBuffer（64 字节 = 16 floats）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyMatToBuffer(
    env: JNIEnv,
    _class: JClass,
    mat: jlong,
    buffer: JByteBuffer,
) -> jboolean {
    jni_guard!(env, {
        let matrices = MATRICES.lock().unwrap();
        if let Some(m) = matrices.get(&mat) {
            let dst = match env.get_direct_buffer_address(&buffer) {
                Ok(p) => p,
                Err(_) => return 0,
            };
            let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
            if capacity < 64 {
                log::error!("CopyMatToBuffer: 缓冲区容量 {} < 64 字节", capacity);
                return 0;
            }
            unsafe {
                let src = m as *const glam::Mat4 as *const u8;
                ptr::copy_nonoverlapping(src, dst, 64);
            }
            return 1;
        }
        0
    })
}

/// Read an evaluated attachment bone, retaining the hand-matrix fallback on missing bones.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetBoneMatByName(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    mat: jlong,
    name: JString,
) -> jboolean {
    jni_guard!(env, {
        let name: String = match env.get_string(&name) {
            Ok(value) => value.into(),
            Err(_) => return 0,
        };
        let value = {
            let models = MODELS.read().unwrap();
            let Some(model) = models.get(&model) else {
                return 0;
            };
            let model = model.lock().unwrap();
            model.get_bone_attachment_matrix(&name)
        };
        let Some(value) = value else {
            return 0;
        };
        let mut matrices = MATRICES.lock().unwrap();
        let Some(target) = matrices.get_mut(&mat) else {
            return 0;
        };
        *target = value;
        1
    })
}

/// 获取右手矩阵
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetRightHandMat(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    mat: jlong,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model_guard = model_arc.lock().unwrap();
            let hand_mat = model_guard.get_right_hand_matrix();
            drop(model_guard);
            drop(models);
            let mut matrices = MATRICES.lock().unwrap();
            if let Some(m) = matrices.get_mut(&mat) {
                *m = hand_mat;
            }
        }
    })
}

/// 获取左手矩阵
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetLeftHandMat(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    mat: jlong,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model_guard = model_arc.lock().unwrap();
            let hand_mat = model_guard.get_left_hand_matrix();
            drop(model_guard);
            drop(models);
            let mut matrices = MATRICES.lock().unwrap();
            if let Some(m) = matrices.get_mut(&mat) {
                *m = hand_mat;
            }
        }
    })
}

// ============================================================================
// 物理系统相关函数
// ============================================================================

/// 初始化模型物理系统
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_InitPhysics(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            if model.init_physics() {
                return 1;
            }
        }
        0
    })
}

/// 重置物理系统
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ResetPhysics(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.reset_physics();
        }
    })
}

/// 启用/禁用物理
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetPhysicsEnabled(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    enabled: jboolean,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.set_physics_enabled(enabled != 0);
        }
    })
}

/// 获取物理是否启用
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsPhysicsEnabled(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            if model.is_physics_enabled() {
                return 1;
            }
        }
        0
    })
}

/// 获取物理是否已初始化
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_HasPhysics(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            if model.has_physics() {
                return 1;
            }
        }
        0
    })
}

/// 获取物理调试信息（返回 JSON 字符串）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetPhysicsDebugInfo(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jstring {
    jni_guard!(env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let debug_info = model.get_physics_debug_info();
            if let Ok(s) = env.new_string(&debug_info) {
                return s.into_raw();
            }
        }
        env.new_string("{}")
            .map(|s| s.into_raw())
            .unwrap_or(ptr::null_mut())
    })
}

/// 一次性获取聚合物理诊断；无新窗口时返回 null，避免无意义的 Java 字符串分配。
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_TakePhysicsDebugDiagnostic(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jstring {
    jni_guard!(env, {
        let models = MODELS.read().unwrap_or_else(super::boundary::reject_poison);
        let Some(model_arc) = models.get(&model) else {
            return ptr::null_mut();
        };
        let mut model = model_arc
            .lock()
            .unwrap_or_else(super::boundary::reject_poison);
        model
            .take_physics_debug_diagnostic()
            .and_then(|message| env.new_string(message).ok())
            .map(|message| message.into_raw())
            .unwrap_or(ptr::null_mut())
    })
}

// ============================================================================
// 材质可见性控制（用于脱外套等功能）
// ============================================================================

/// 获取材质是否可见
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsMaterialVisible(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    index: jint,
) -> jboolean {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            if model.is_material_visible(index as usize) {
                1
            } else {
                0
            }
        } else {
            1 // 默认可见
        }
    })
}

/// 设置材质可见性
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetMaterialVisible(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    index: jint,
    visible: jboolean,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.set_material_visible(index as usize, visible != 0);
        }
    })
}

/// 根据材质名称设置可见性（支持部分匹配，返回匹配的材质数量）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetMaterialVisibleByName(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    name: JString,
    visible: jboolean,
) -> jint {
    jni_guard!(env, {
        let name_str: String = match env.get_string(&name) {
            Ok(s) => s.into(),
            Err(_) => return 0,
        };
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.set_material_visible_by_name(&name_str, visible != 0) as jint
        } else {
            0
        }
    })
}

/// 设置所有材质可见性
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetAllMaterialsVisible(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    visible: jboolean,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.set_all_materials_visible(visible != 0);
        }
    })
}

/// 获取材质名称
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialName(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    index: jint,
) -> jstring {
    jni_guard!(env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            if let Some(name) = model.get_material_name(index as usize) {
                if let Ok(s) = env.new_string(name) {
                    return s.into_raw();
                }
            }
        }
        env.new_string("")
            .map(|s| s.into_raw())
            .unwrap_or(ptr::null_mut())
    })
}

/// 获取所有材质名称（JSON 数组格式）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialNames(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jstring {
    jni_guard!(env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let names = model.get_material_names();
            // 构建简单的 JSON 数组
            let json = format!(
                "[{}]",
                names
                    .iter()
                    .map(|n| format!("\"{}\"", n.replace('"', "\\\"")))
                    .collect::<Vec<_>>()
                    .join(",")
            );
            if let Ok(s) = env.new_string(&json) {
                return s.into_raw();
            }
        }
        env.new_string("[]")
            .map(|s| s.into_raw())
            .unwrap_or(ptr::null_mut())
    })
}

// ============================================================================
// GPU 蒙皮相关函数
// ============================================================================

/// 获取骨骼数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetBoneCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jint {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .map(|m| m.lock().unwrap().bone_manager.bone_count() as jint)
            .unwrap_or(0)
    })
}

/// 获取蒙皮矩阵数据指针（用于 GPU 蒙皮）
/// 返回所有骨骼的蒙皮矩阵（skinning matrix = global * inverse_bind）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetSkinningMatrices(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let matrices = model.bone_manager.get_skinning_matrices();
            if !matrices.is_empty() {
                return matrices.as_ptr() as jlong;
            }
        }
        0
    })
}

/// 复制蒙皮矩阵到 ByteBuffer（线程安全，用于 GPU 蒙皮）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopySkinningMatricesToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jint {
    jni_guard!(env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let matrices = model.bone_manager.get_skinning_matrices();
            if matrices.is_empty() {
                return 0;
            }

            let dst = match env.get_direct_buffer_address(&buffer) {
                Ok(p) => p,
                Err(_) => return 0,
            };
            let bone_count = matrices.len();
            let byte_size = bone_count * 64; // 每个 Mat4 = 16 floats * 4 bytes
            let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
            if byte_size > capacity {
                log::error!(
                    "CopySkinningMatricesToBuffer: 需要 {} 字节, 容量 {}",
                    byte_size,
                    capacity
                );
                return 0;
            }
            unsafe {
                let src = matrices.as_ptr() as *const u8;
                ptr::copy_nonoverlapping(src, dst, byte_size);
            }
            return bone_count as jint;
        }
        0
    })
}

/// 获取顶点骨骼索引数据指针（ivec4 格式，用于 GPU 蒙皮）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetBoneIndices(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let ptr = model.get_bone_indices_ptr();
            if ptr.is_null() {
                return 0;
            }
            return ptr as jlong;
        }
        0
    })
}

/// 复制骨骼索引到 ByteBuffer（线程安全）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyBoneIndicesToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
    vertex_count: jint,
) -> jint {
    jni_guard!(env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let ptr = model.get_bone_indices_ptr();
            if ptr.is_null() {
                return 0;
            }

            let dst = match env.get_direct_buffer_address(&buffer) {
                Ok(p) => p,
                Err(_) => return 0,
            };
            let byte_size = (vertex_count as usize) * 16; // 4 int * 4 bytes
            let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
            if byte_size > capacity {
                log::error!(
                    "CopyBoneIndicesToBuffer: 需要 {} 字节, 容量 {}",
                    byte_size,
                    capacity
                );
                return 0;
            }
            unsafe {
                let src = ptr as *const u8;
                ptr::copy_nonoverlapping(src, dst, byte_size);
            }
            return vertex_count;
        }
        0
    })
}

/// 获取顶点骨骼权重数据指针（vec4 格式，用于 GPU 蒙皮）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetBoneWeights(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let ptr = model.get_bone_weights_ptr();
            if ptr.is_null() {
                return 0;
            }
            return ptr as jlong;
        }
        0
    })
}

/// 复制骨骼权重到 ByteBuffer（线程安全）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyBoneWeightsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
    vertex_count: jint,
) -> jint {
    jni_guard!(env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let ptr = model.get_bone_weights_ptr();
            if ptr.is_null() {
                return 0;
            }

            let dst = match env.get_direct_buffer_address(&buffer) {
                Ok(p) => p,
                Err(_) => return 0,
            };
            let byte_size = (vertex_count as usize) * 16; // 4 float * 4 bytes
            let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
            if byte_size > capacity {
                log::error!(
                    "CopyBoneWeightsToBuffer: 需要 {} 字节, 容量 {}",
                    byte_size,
                    capacity
                );
                return 0;
            }
            unsafe {
                let src = ptr as *const u8;
                ptr::copy_nonoverlapping(src, dst, byte_size);
            }
            return vertex_count;
        }
        0
    })
}

/// 获取原始顶点位置数据指针（未蒙皮，用于 GPU 蒙皮）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetOriginalPositions(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let ptr = model.get_original_positions_ptr();
            if ptr.is_null() {
                return 0;
            }
            return ptr as jlong;
        }
        0
    })
}

/// 复制原始顶点位置到 ByteBuffer（线程安全）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyOriginalPositionsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
    vertex_count: jint,
) -> jint {
    jni_guard!(env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let ptr = model.get_original_positions_ptr();
            if ptr.is_null() {
                return 0;
            }

            let dst = match env.get_direct_buffer_address(&buffer) {
                Ok(p) => p,
                Err(_) => return 0,
            };
            let byte_size = (vertex_count as usize) * 12; // 3 float * 4 bytes
            let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
            if byte_size > capacity {
                log::error!(
                    "CopyOriginalPositionsToBuffer: 需要 {} 字节, 容量 {}",
                    byte_size,
                    capacity
                );
                return 0;
            }
            unsafe {
                let src = ptr as *const u8;
                ptr::copy_nonoverlapping(src, dst, byte_size);
            }
            return vertex_count;
        }
        0
    })
}

/// 获取原始法线数据指针（未蒙皮，用于 GPU 蒙皮）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetOriginalNormals(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let ptr = model.get_original_normals_ptr();
            if ptr.is_null() {
                return 0;
            }
            return ptr as jlong;
        }
        0
    })
}

/// 复制原始法线到 ByteBuffer（线程安全）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyOriginalNormalsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
    vertex_count: jint,
) -> jint {
    jni_guard!(env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let ptr = model.get_original_normals_ptr();
            if ptr.is_null() {
                return 0;
            }

            let dst = match env.get_direct_buffer_address(&buffer) {
                Ok(p) => p,
                Err(_) => return 0,
            };
            let byte_size = (vertex_count as usize) * 12; // 3 float * 4 bytes
            let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
            if byte_size > capacity {
                log::error!(
                    "CopyOriginalNormalsToBuffer: 需要 {} 字节, 容量 {}",
                    byte_size,
                    capacity
                );
                return 0;
            }
            unsafe {
                let src = ptr as *const u8;
                ptr::copy_nonoverlapping(src, dst, byte_size);
            }
            return vertex_count;
        }
        0
    })
}

/// 获取 GPU 蒙皮调试信息（返回 JSON 字符串）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetGpuSkinningDebugInfo<'a>(
    env: JNIEnv<'a>,
    _class: JClass,
    model: jlong,
) -> jstring {
    jni_guard!(env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();

            let vertex_count = model.vertices.len();
            let bone_count = model.bone_manager.bone_count();
            let bone_indices = model.get_bone_indices();
            let bone_weights = model.get_bone_weights();

            // 统计信息
            let mut max_bone_idx = -1i32;
            let mut invalid_idx_count = 0usize;
            let mut zero_weight_count = 0usize;
            let mut bdef1_count = 0usize;
            let mut bdef2_count = 0usize;
            let mut bdef4_count = 0usize;

            for i in 0..vertex_count {
                let base = i * 4;
                let mut total_weight = 0.0f32;
                let mut valid_bones = 0;
                let mut used_slots = 0;

                for j in 0..4 {
                    let idx = bone_indices[base + j];
                    let weight = bone_weights[base + j];

                    if idx > max_bone_idx {
                        max_bone_idx = idx;
                    }
                    if idx >= 0 {
                        used_slots += 1;
                        if idx < bone_count as i32 {
                            valid_bones += 1;
                            total_weight += weight;
                        } else {
                            invalid_idx_count += 1;
                        }
                    }
                }

                if valid_bones > 0 && total_weight < 0.001 {
                    zero_weight_count += 1;
                }

                // 统计权重类型
                match used_slots {
                    1 => bdef1_count += 1,
                    2 => bdef2_count += 1,
                    _ => bdef4_count += 1,
                }
            }

            // 物理信息
            let physics_enabled = model.is_physics_enabled();
            let dynamic_bones = model.get_dynamic_bone_count();

            let info = format!(
            "顶点:{}, 骨骼:{}, 最大索引:{}, 无效索引:{}, 零权重:{}, BDEF1:{}, BDEF2:{}, BDEF4+:{}, 物理:{}, 动态骨骼:{}",
            vertex_count, bone_count, max_bone_idx, invalid_idx_count, zero_weight_count,
            bdef1_count, bdef2_count, bdef4_count, physics_enabled, dynamic_bones
        );

            if let Ok(s) = env.new_string(&info) {
                return s.into_raw();
            }
        }

        ptr::null_mut()
    })
}

/// 仅更新动画（不执行 CPU 蒙皮，用于 GPU 蒙皮模式）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_UpdateAnimationOnly(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    delta_time: jfloat,
) {
    jni_guard!(_env, {
        let model_handle = model;
        let targets = take_tacz_arm_targets(model);
        let received_mask = targets.map_or(0, |value| value.valid_mask());
        let instance = MODELS
            .read()
            .unwrap_or_else(super::boundary::reject_poison)
            .get(&model)
            .cloned();
        if let Some(model_arc) = instance {
            let mut model = model_arc
                .lock()
                .unwrap_or_else(super::boundary::reject_poison);
            let outcome = model.tick_animation_with_tacz_targets(delta_time, false, targets);
            record_tacz_arm_apply_result(model_handle, received_mask, outcome);
        }
    })
}

/// 初始化 GPU 蒙皮数据
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_InitGpuSkinningData(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.init_gpu_skinning_data();
        }
    })
}

// ============================================================================
// GPU Morph 相关函数
// ============================================================================

/// 初始化 GPU Morph 数据
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_InitGpuMorphData(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.init_gpu_morph_data();
        }
    })
}

/// 获取顶点 Morph 数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetVertexMorphCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jint {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .map(|m| m.lock().unwrap().get_vertex_morph_count() as jint)
            .unwrap_or(0)
    })
}

/// 获取 GPU Morph 偏移数据指针
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetGpuMorphOffsets(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            return model.get_gpu_morph_offsets_ptr() as jlong;
        }
        0
    })
}

/// 获取 GPU Morph 偏移数据大小（字节）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetGpuMorphOffsetsSize(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .map(|m| m.lock().unwrap().get_gpu_morph_offsets_size() as jlong)
            .unwrap_or(0)
    })
}

/// 获取 GPU Morph 权重数据指针
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetGpuMorphWeights(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            return model.get_gpu_morph_weights_ptr() as jlong;
        }
        0
    })
}

/// 同步 GPU Morph 权重（从 MorphManager 更新到 GPU 缓冲区）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SyncGpuMorphWeights(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.sync_gpu_morph_weights();
        }
    })
}

/// 复制 GPU Morph 偏移数据到 ByteBuffer
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyGpuMorphOffsetsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jlong {
    jni_guard!(env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let size = model.get_gpu_morph_offsets_size();
            if size == 0 {
                return 0;
            }

            let dst = match env.get_direct_buffer_address(&buffer) {
                Ok(p) => p,
                Err(_) => return 0,
            };
            let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
            if size > capacity {
                log::error!(
                    "CopyGpuMorphOffsetsToBuffer: 需要 {} 字节, 容量 {}",
                    size,
                    capacity
                );
                return 0;
            }
            unsafe {
                let src = model.get_gpu_morph_offsets_ptr() as *const u8;
                ptr::copy_nonoverlapping(src, dst, size);
            }
            return size as jlong;
        }
        0
    })
}

/// 复制 GPU Morph 权重数据到 ByteBuffer
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyGpuMorphWeightsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jint {
    jni_guard!(env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let morph_count = model.get_vertex_morph_count();
            if morph_count == 0 {
                return 0;
            }

            let byte_size = morph_count * 4; // float = 4 bytes
            let dst = match env.get_direct_buffer_address(&buffer) {
                Ok(p) => p,
                Err(_) => return 0,
            };
            let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
            if byte_size > capacity {
                log::error!(
                    "CopyGpuMorphWeightsToBuffer: 需要 {} 字节, 容量 {}",
                    byte_size,
                    capacity
                );
                return 0;
            }
            unsafe {
                let src = model.get_gpu_morph_weights_ptr() as *const u8;
                ptr::copy_nonoverlapping(src, dst, byte_size);
            }
            return morph_count as jint;
        }
        0
    })
}

/// 获取 GPU Morph 是否已初始化
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsGpuMorphInitialized(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            if model.is_gpu_morph_initialized() {
                return 1;
            }
        }
        0
    })
}

// ============================================================================
// VPD 表情预设相关函数
// ============================================================================

/// 加载 VPD 表情预设并应用到模型
///
/// VPD 文件可以同时包含骨骼姿势（Bone）和表情权重（Morph）数据，此函数会同时应用两者。
///
/// 返回值编码: 高16位为骨骼匹配数，低16位为 Morph 匹配数
/// - 成功: (bone_count << 16) | morph_count
/// - -1: 文件加载失败
/// - -2: 模型不存在
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ApplyVpdMorph(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    filename: JString,
) -> jint {
    jni_guard!(env, -1, {
        let filename_str: String = match env.get_string(&filename) {
            Ok(s) => s.into(),
            Err(_) => return -1,
        };
        if !MODELS.read().unwrap().contains_key(&model) {
            return -2;
        }

        match VpdFile::load(&filename_str) {
            Ok(pose) => apply_parsed_vpd(model, &pose),
            Err(error) => {
                log::warn!("[VPD] Failed to load {}: {}", filename_str, error);
                -1
            }
        }
    })
}

fn apply_parsed_vpd(model: jlong, pose: &VpdFile) -> jint {
    let model = MODELS.read().unwrap().get(&model).cloned();
    let Some(model) = model else { return -2 };
    let (bones, morphs) = model.lock().unwrap().apply_vpd_pose(pose);
    ((bones << 16) | morphs) as jint
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_PrepareVpdPose(
    env: JNIEnv, _class: JClass, filename: JString,
) -> jlong {
    jni_guard!(env, {
        let Ok(filename) = env.get_string(&filename) else { return 0 };
        let filename: String = filename.into();
        let Ok(pose) = VpdFile::load(filename) else { return 0 };
        let mut poses = PREPARED_VPD.lock().unwrap();
        if poses.len() >= MAX_PREPARED_VPD { return 0; }
        let handle = super::next_handle_id();
        poses.insert(handle, pose);
        handle
    })
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ApplyPreparedVpdPose(
    _env: JNIEnv, _class: JClass, model: jlong, pose: jlong,
) -> jint {
    jni_guard!(_env, -1, {
        let pose = PREPARED_VPD.lock().unwrap().remove(&pose);
        pose.map_or(-1, |pose| apply_parsed_vpd(model, &pose))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_DeletePreparedVpdPose(
    _env: JNIEnv, _class: JClass, pose: jlong,
) {
    jni_guard!(_env, { PREPARED_VPD.lock().unwrap().remove(&pose); })
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ClearVpdPose(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model) = models.get(&model) {
            let mut model = model.lock().unwrap();
            model.clear_vpd_bone_overrides();
            model.reset_physics();
        }
    })
}

/// 设置单个外部骨骼姿态覆盖。
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetBoneOverride(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    bone_index: jint,
    tx: jfloat,
    ty: jfloat,
    tz: jfloat,
    qx: jfloat,
    qy: jfloat,
    qz: jfloat,
    qw: jfloat,
) -> jboolean {
    jni_guard!(_env, {
        if bone_index < 0 {
            return 0;
        }
        let Some(rotation) = make_override_rotation(qx, qy, qz, qw) else {
            return 0;
        };

        let models = MODELS.read().unwrap();
        let Some(model_arc) = models.get(&model) else {
            return 0;
        };

        let mut model = model_arc.lock().unwrap();
        let bone_index = bone_index as usize;
        if bone_index >= model.bone_manager.bone_count() {
            return 0;
        }

        model.set_external_bone_override(bone_index, glam::Vec3::new(tx, ty, tz), rotation);
        1
    })
}

/// 通过骨骼名设置外部骨骼姿态覆盖。
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetBoneOverrideByName(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    bone_name: JString,
    tx: jfloat,
    ty: jfloat,
    tz: jfloat,
    qx: jfloat,
    qy: jfloat,
    qz: jfloat,
    qw: jfloat,
) -> jboolean {
    jni_guard!(env, {
        let Some(rotation) = make_override_rotation(qx, qy, qz, qw) else {
            return 0;
        };

        let bone_name: String = match env.get_string(&bone_name) {
            Ok(s) => s.into(),
            Err(_) => return 0,
        };

        let models = MODELS.read().unwrap();
        let Some(model_arc) = models.get(&model) else {
            return 0;
        };

        let mut model = model_arc.lock().unwrap();
        let Some(bone_index) = model.bone_manager.find_bone_by_name(&bone_name) else {
            return 0;
        };

        model.set_external_bone_override(bone_index, glam::Vec3::new(tx, ty, tz), rotation);
        1
    })
}

/// 清除所有外部骨骼姿态覆盖。
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ClearBoneOverrides(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.clear_external_bone_overrides();
        }
    })
}

/// 批量设置外部骨骼姿态覆盖。transforms 的布局为 [tx, ty, tz, qx, qy, qz, qw]。
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetBoneOverrideBatch(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    bone_indices: JIntArray,
    transforms: JFloatArray,
) -> jint {
    jni_guard!(env, {
        let index_len = match env.get_array_length(&bone_indices) {
            Ok(len) if len > 0 => len as usize,
            _ => return 0,
        };
        let transform_len = match env.get_array_length(&transforms) {
            Ok(len) if len > 0 => len as usize,
            _ => return 0,
        };
        let count = index_len.min(transform_len / BONE_OVERRIDE_TRANSFORM_STRIDE);
        if count == 0 {
            return 0;
        }

        let mut indices = vec![0i32; count];
        if env
            .get_int_array_region(&bone_indices, 0, &mut indices)
            .is_err()
        {
            return 0;
        }

        let mut transform_values = vec![0.0f32; count * BONE_OVERRIDE_TRANSFORM_STRIDE];
        if env
            .get_float_array_region(&transforms, 0, &mut transform_values)
            .is_err()
        {
            return 0;
        }

        let models = MODELS.read().unwrap();
        let Some(model_arc) = models.get(&model) else {
            return -1;
        };

        let mut model = model_arc.lock().unwrap();
        let bone_count = model.bone_manager.bone_count();
        let mut applied = 0i32;

        for (i, &bone_index) in indices.iter().enumerate() {
            if bone_index < 0 {
                continue;
            }

            let bone_index = bone_index as usize;
            if bone_index >= bone_count {
                continue;
            }

            let off = i * BONE_OVERRIDE_TRANSFORM_STRIDE;
            let Some(rotation) = make_override_rotation(
                transform_values[off + 3],
                transform_values[off + 4],
                transform_values[off + 5],
                transform_values[off + 6],
            ) else {
                continue;
            };

            model.set_external_bone_override(
                bone_index,
                glam::Vec3::new(
                    transform_values[off],
                    transform_values[off + 1],
                    transform_values[off + 2],
                ),
                rotation,
            );
            applied += 1;
        }

        applied
    })
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetExternalIkOverride(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    ik_name: JString,
    enabled: jboolean,
) {
    jni_guard!(env, {
        let ik_name: String = match env.get_string(&ik_name) {
            Ok(s) => s.into(),
            Err(_) => return,
        };

        let models = MODELS.read().unwrap();
        let Some(model_arc) = models.get(&model) else {
            return;
        };

        let mut model = model_arc.lock().unwrap();
        model.set_external_ik_override(ik_name, enabled != 0);
    })
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ClearExternalIkOverrides(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        let Some(model_arc) = models.get(&model) else {
            return;
        };

        let mut model = model_arc.lock().unwrap();
        model.clear_external_ik_overrides();
    })
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ResetAllMorphs(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.morph_manager.reset_all_weights();
            model.bump_pose_eval_generation();
            model.clear_vpd_morphs();
            model.clear_vpd_bone_overrides();
            model.reset_physics();
            model.sync_gpu_morph_weights();
        }
    })
}

/// 设置单个 Morph 权重（通过名称）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetMorphWeightByName(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    morph_name: JString,
    weight: jfloat,
) -> jboolean {
    jni_guard!(env, {
        let name_str: String = match env.get_string(&morph_name) {
            Ok(s) => s.into(),
            Err(_) => return 0,
        };

        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            if let Some(idx) = model.morph_manager.find_morph_by_name(&name_str) {
                model.set_user_morph_weight(idx, weight);
                model.sync_gpu_morph_weights();
                return 1;
            }
        }
        0
    })
}

/// 获取 Morph 数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMorphCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            return model.morph_manager.morph_count() as jlong;
        }
        0
    })
}

/// 获取 Morph 名称（通过索引）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMorphName(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    index: jint,
) -> jstring {
    jni_guard!(env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            if let Some(morph) = model.morph_manager.get_morph(index as usize) {
                if let Ok(s) = env.new_string(&morph.name) {
                    return s.into_raw();
                }
            }
        }
        env.new_string("")
            .map(|s| s.into_raw())
            .unwrap_or(ptr::null_mut())
    })
}

/// 获取 Morph 权重（通过索引）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMorphWeight(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    index: jint,
) -> jfloat {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            if let Some(morph) = model.morph_manager.get_morph(index as usize) {
                return morph.weight;
            }
        }
        0.0
    })
}

/// 设置 Morph 权重（通过索引）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetMorphWeight(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    index: jint,
    weight: jfloat,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.set_user_morph_weight(index as usize, weight);
        }
    })
}

// ====================================================================
// GPU UV Morph 相关函数
// ====================================================================

/// 初始化 GPU UV Morph 数据
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_InitGpuUvMorphData(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.init_gpu_uv_morph_data();
        }
    })
}

/// 获取 UV Morph 数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetUvMorphCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jint {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .map(|m| m.lock().unwrap().get_uv_morph_count() as jint)
            .unwrap_or(0)
    })
}

/// 获取 GPU UV Morph 偏移数据大小（字节）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetGpuUvMorphOffsetsSize(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .map(|m| m.lock().unwrap().get_gpu_uv_morph_offsets_size() as jlong)
            .unwrap_or(0)
    })
}

/// 复制 GPU UV Morph 偏移数据到 ByteBuffer
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyGpuUvMorphOffsetsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jlong {
    jni_guard!(env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let size = model.get_gpu_uv_morph_offsets_size();
            if size == 0 {
                return 0;
            }

            let dst = match env.get_direct_buffer_address(&buffer) {
                Ok(p) => p,
                Err(_) => return 0,
            };
            let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
            if size > capacity {
                log::error!(
                    "CopyGpuUvMorphOffsetsToBuffer: 需要 {} 字节, 容量 {}",
                    size,
                    capacity
                );
                return 0;
            }
            unsafe {
                let src = model.get_gpu_uv_morph_offsets_ptr() as *const u8;
                ptr::copy_nonoverlapping(src, dst, size);
            }
            return size as jlong;
        }
        0
    })
}

/// 复制 GPU UV Morph 权重数据到 ByteBuffer
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyGpuUvMorphWeightsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jint {
    jni_guard!(env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let morph_count = model.get_uv_morph_count();
            if morph_count == 0 {
                return 0;
            }

            let byte_size = morph_count * 4;
            let dst = match env.get_direct_buffer_address(&buffer) {
                Ok(p) => p,
                Err(_) => return 0,
            };
            let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
            if byte_size > capacity {
                log::error!(
                    "CopyGpuUvMorphWeightsToBuffer: 需要 {} 字节, 容量 {}",
                    byte_size,
                    capacity
                );
                return 0;
            }
            unsafe {
                let src = model.get_gpu_uv_morph_weights_ptr() as *const u8;
                ptr::copy_nonoverlapping(src, dst, byte_size);
            }
            return morph_count as jint;
        }
        0
    })
}

// ====================================================================
// 材质 Morph 结果相关函数
// ====================================================================

/// 获取材质 Morph 结果数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialMorphResultCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jint {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            return model.get_material_morph_result_count() as jint;
        }
        0
    })
}

/// 复制材质 Morph 结果到 ByteBuffer
/// 每个材质 56 个 float:
/// mul[diffuse(4) + specular(3) + specular_strength(1) + ambient(3) +
///     edge_color(4) + edge_size(1) + texture_tint(4) + environment_tint(4) + toon_tint(4)] = 28
/// + add[同上布局] = 28
/// 渲染时：final = base * mul + add
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyMaterialMorphResultsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jint {
    jni_guard!(env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            let result_count = model.get_material_morph_result_count();
            let flat = model.get_material_morph_results_flat();
            if flat.is_empty() {
                return 0;
            }

            let byte_size = flat.len() * 4;
            let dst = match env.get_direct_buffer_address(&buffer) {
                Ok(p) => p,
                Err(_) => return 0,
            };
            let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
            if byte_size > capacity {
                log::error!(
                    "CopyMaterialMorphResultsToBuffer: 需要 {} 字节, 容量 {}",
                    byte_size,
                    capacity
                );
                return 0;
            }
            unsafe {
                let src = flat.as_ptr() as *const u8;
                ptr::copy_nonoverlapping(src, dst, byte_size);
            }
            return result_count as jint;
        }
        0
    })
}

// ==================== 物理配置相关 ====================

/// 设置全局物理配置（Bullet3，实时调整）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetPhysicsConfig(
    _env: JNIEnv,
    _class: JClass,
    enabled: jboolean,
    gravity_y: jfloat,
    physics_fps: jfloat,
    max_substep_count: jint,
    inertia_strength: jfloat,
    max_linear_velocity: jfloat,
    max_angular_velocity: jfloat,
    joints_enabled: jboolean,
    kinematic_filter: jboolean,
    collision_enabled: jboolean,
    collision_stability_mode: jint,
    static_collider_scale: jfloat,
    debug_log: jboolean,
) {
    jni_guard!(_env, {
        use crate::physics::config::{get_config, set_config, PhysicsConfig};
        use crate::physics::CollisionStabilityMode;

        let previous = get_config();
        // Java 之外的旧调用方若传入未知值，也统一回退到默认 Stable。
        let collision_stability_mode = CollisionStabilityMode::from_i32(collision_stability_mode);
        let clamped_scale = static_collider_scale.clamp(0.1, 1.5);
        let config = PhysicsConfig {
            enabled: enabled != 0,
            gravity_y,
            physics_fps,
            max_substep_count: max_substep_count as i32,
            inertia_strength,
            max_linear_velocity,
            max_angular_velocity,
            joints_enabled: joints_enabled != 0,
            collision_enabled: collision_enabled != 0,
            collision_stability_mode,
            kinematic_filter: kinematic_filter != 0,
            static_collider_scale: clamped_scale,
            auto_upper_body_colliders: previous.auto_upper_body_colliders,
            auto_lower_body_colliders: previous.auto_lower_body_colliders,
            ground_collision_enabled: previous.ground_collision_enabled,
            block_collision_enabled: previous.block_collision_enabled,
            foot_ik_enabled: previous.foot_ik_enabled,
            debug_log: debug_log != 0,
        };

        // 这些参数在 Bullet 世界或 MMDPhysics 构造时缓存，变化后需重建现有模型物理。
        let rebuild_required = previous.gravity_y != config.gravity_y
            || previous.physics_fps != config.physics_fps
            || previous.max_substep_count != config.max_substep_count
            || previous.joints_enabled != config.joints_enabled
            || previous.collision_enabled != config.collision_enabled
            || previous.collision_stability_mode != config.collision_stability_mode
            || previous.kinematic_filter != config.kinematic_filter
            || (previous.static_collider_scale - config.static_collider_scale).abs() > 1e-4;

        set_config(config);

        if rebuild_required {
            let models = MODELS.read().unwrap_or_else(super::boundary::reject_poison);
            for model_arc in models.values() {
                let mut model = model_arc
                    .lock()
                    .unwrap_or_else(super::boundary::reject_poison);
                model.request_physics_rebuild();
            }
        }

        if debug_log != 0 {
            log::info!(
                "[Bullet3 物理配置] 重力={}, FPS={}, 惯性={}, 碰撞稳定模式={}, 身体碰撞体缩放={}",
                gravity_y,
                physics_fps,
                inertia_strength,
                collision_stability_mode.as_str(),
                clamped_scale
            );
        }
    })
}

/// 分别设置上、下半身补充刚体，保留原 SetPhysicsConfig 的 JNI 参数布局。
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetBodyColliderFillConfig(
    _env: JNIEnv,
    _class: JClass,
    upper_enabled: jboolean,
    lower_enabled: jboolean,
) {
    jni_guard!(_env, {
        let mut config = crate::physics::config::get_config();
        let upper_enabled = upper_enabled != 0;
        let lower_enabled = lower_enabled != 0;
        if config.auto_upper_body_colliders == upper_enabled
            && config.auto_lower_body_colliders == lower_enabled
        {
            return;
        }
        config.auto_upper_body_colliders = upper_enabled;
        config.auto_lower_body_colliders = lower_enabled;
        crate::physics::config::set_config(config);
        let models = MODELS.read().unwrap_or_else(super::boundary::reject_poison);
        for model in models.values() {
            model
                .lock()
                .unwrap_or_else(super::boundary::reject_poison)
                .request_physics_rebuild();
        }
    })
}

/// 设置环境碰撞与台阶双足自适应 IK 开关（不触发物理世界重建）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetEnvironmentCollisionConfig(
    _env: JNIEnv,
    _class: JClass,
    ground_enabled: jboolean,
    block_enabled: jboolean,
    foot_ik_enabled: jboolean,
) {
    jni_guard!(_env, {
        let mut config = crate::physics::config::get_config();
        config.ground_collision_enabled = ground_enabled != 0;
        config.block_collision_enabled = block_enabled != 0;
        config.foot_ik_enabled = foot_ik_enabled != 0;
        crate::physics::config::set_config(config);
    })
}

/// 设置单模型的环境地面、方块 AABB（DirectByteBuffer，最多 16 块）与双足支撑面高度
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetModelEnvironmentColliders(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    ground_y: jfloat,
    model_scale: jfloat,
    _allow_foot_ik: jboolean,
    _left_foot_y: jfloat,
    _right_foot_y: jfloat,
    block_aabbs: JByteBuffer,
    block_count: jint,
) {
    jni_guard!(env, {
        let mut aabbs = [[0.0f32; 6]; 16];
        let requested = (block_count.max(0) as usize).min(16);
        let mut count = 0usize;

        if requested > 0 && !block_aabbs.is_null() {
            if let (Ok(addr), Ok(cap)) = (
                env.get_direct_buffer_address(&block_aabbs),
                env.get_direct_buffer_capacity(&block_aabbs),
            ) {
                const STRIDE_BYTES: usize = 24;
                count = requested.min(cap / STRIDE_BYTES);
                if count > 0 {
                    let bytes =
                        unsafe { std::slice::from_raw_parts(addr as *const u8, count * STRIDE_BYTES) };
                    for (i, dst) in aabbs[..count].iter_mut().enumerate() {
                        let base = i * STRIDE_BYTES;
                        for j in 0..6 {
                            let off = base + j * 4;
                            dst[j] = f32::from_le_bytes([
                                bytes[off],
                                bytes[off + 1],
                                bytes[off + 2],
                                bytes[off + 3],
                            ]);
                        }
                    }
                }
            }
        }

        let ground_y = ground_y.is_finite().then_some(ground_y);

        let models = MODELS.read().unwrap_or_else(super::boundary::reject_poison);
        if let Some(model_arc) = models.get(&model) {
            let mut m = model_arc
                .lock()
                .unwrap_or_else(super::boundary::reject_poison);
            m.set_environment_colliders(
                ground_y,
                model_scale,
                &aabbs[..count],
            );
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetModelLocomotion(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    mode: jint,
    grounded: jboolean,
    terrain: jboolean,
    tick: jlong,
    frame: jlong,
    world: jint,
    block_x: jint,
    block_y: jint,
    block_z: jint,
    yaw: jfloat,
    x: jfloat,
    y: jfloat,
    z: jfloat,
    entity_x: jfloat,
    entity_y: jfloat,
    entity_z: jfloat,
    dx: jfloat,
    dy: jfloat,
    dz: jfloat,
    scale: jfloat,
    surfaces: JByteBuffer,
    surface_count: jint,
) {
    jni_guard!(env, {
        use crate::model::{LocomotionInput, MAX_LOCOMOTION_SURFACES};
        use glam::IVec3;

        let models = MODELS.read().unwrap_or_else(super::boundary::reject_poison);
        let Some(model) = models.get(&handle) else { return };
        let mut model = model.lock().unwrap_or_else(super::boundary::reject_poison);
        let input = model.locomotion_input_mut();
        let mut boxes = std::mem::take(&mut input.surfaces);
        boxes.clear();
        if terrain != 0 && surface_count > 0 && !surfaces.is_null() {
            if let (Ok(addr), Ok(cap)) = (
                env.get_direct_buffer_address(&surfaces),
                env.get_direct_buffer_capacity(&surfaces),
            ) {
                const STRIDE: usize = 6 * std::mem::size_of::<f32>();
                let count = (surface_count as usize).min(cap / STRIDE).min(MAX_LOCOMOTION_SURFACES);
                // The render thread owns the direct buffer and keeps it unchanged for this call.
                let bytes = unsafe { std::slice::from_raw_parts(addr.cast_const(), count * STRIDE) };
                for chunk in bytes.chunks_exact(STRIDE) {
                    let bounds = std::array::from_fn(|i| {
                        let offset = i * 4;
                        f32::from_le_bytes(chunk[offset..offset + 4].try_into().unwrap())
                    });
                    if bounds.iter().all(|value| f32::is_finite(*value))
                        && bounds[0] < bounds[3] && bounds[1] < bounds[4] && bounds[2] < bounds[5]
                    {
                        boxes.push(bounds);
                    }
                }
            }
        }
        *input = LocomotionInput {
            mode: if (0..=3).contains(&mode) { mode } else { 0 },
            grounded: grounded != 0,
            terrain: terrain != 0,
            tick,
            frame,
            world,
            block: IVec3::new(block_x, block_y, block_z),
            origin: glam::Vec3::new(x, y, z),
            entity: glam::Vec3::new(entity_x, entity_y, entity_z),
            movement: glam::Vec3::new(dx, dy, dz),
            yaw,
            scale,
            surfaces: boxes,
        };
    })
}

// ========== 第一人称模式相关 ==========

/// 设置第一人称模式（启用时自动隐藏头部子网格，禁用时恢复）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetFirstPersonMode(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    enabled: jboolean,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.set_first_person_mode(enabled != 0);
        }
    })
}

/// 获取第一人称模式是否启用
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsFirstPersonMode(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            if model.is_first_person_enabled() {
                1
            } else {
                0
            }
        } else {
            0
        }
    })
}

/// 获取头部骨骼的静态 Y 坐标（模型局部空间，用于相机高度计算）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetHeadBonePositionY(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jfloat {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            model.get_head_bone_rest_position_y()
        } else {
            0.0
        }
    })
}

/// 获取眼睛骨骼的当前动画位置（模型局部空间）。
/// 每帧调用，返回经过动画/物理更新后的实时 [x, y, z]。
/// 如果传入的 out 数组长度 < 3 则不写入
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetEyeBonePosition(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    out: jni::objects::JFloatArray,
) {
    jni_guard!(env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            let pos = model.get_eye_bone_animated_position();
            let buf: [f32; 3] = [pos.x, pos.y, pos.z];
            let _ = env.set_float_array_region(&out, 0, &buf);
        }
    })
}

/// 获取动画后左右眼世界位置中点作为桌面第一人称相机锚点。
/// 缺少双眼骨骼时由模型运行时沿用单眼或无眼回退。
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetFirstPersonCameraAnchorPosition(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    out: jni::objects::JFloatArray,
) {
    jni_guard!(env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut model = model_arc.lock().unwrap();
            let pos = model.get_first_person_camera_anchor_position();
            let buf: [f32; 3] = [pos.x, pos.y, pos.z];
            let _ = env.set_float_array_region(&out, 0, &buf);
        }
    })
}

// ============================================================================
// 批量子网格元数据（G3 优化）
// ============================================================================

// ============================================================================
// 公共 API 相关
// ============================================================================

/// 获取所有骨骼名称（JSON 数组格式）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetBoneNames(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jstring {
    jni_guard!(env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let bone_count = model.bone_manager.bone_count();
            let mut names = Vec::with_capacity(bone_count);
            for i in 0..bone_count {
                if let Some(bone) = model.bone_manager.get_bone(i) {
                    names.push(bone.name.clone());
                }
            }
            let json = serde_json::to_string(&names).unwrap_or_else(|_| "[]".to_string());
            if let Ok(s) = env.new_string(&json) {
                return s.into_raw();
            }
        }
        env.new_string("[]")
            .map(|s| s.into_raw())
            .unwrap_or(ptr::null_mut())
    })
}

/// 复制所有骨骼的实时世界位置到 ByteBuffer
/// 每个骨骼 3 个 float (x, y, z)，共 boneCount * 12 字节
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyBonePositionsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jint {
    jni_guard!(env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let bone_count = model.bone_manager.bone_count();
            if bone_count == 0 {
                return 0;
            }

            let byte_size = bone_count * 12; // 3 floats * 4 bytes
            let dst = match env.get_direct_buffer_address(&buffer) {
                Ok(p) => p,
                Err(_) => return 0,
            };
            let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
            if byte_size > capacity {
                log::error!(
                    "CopyBonePositionsToBuffer: 需要 {} 字节, 容量 {}",
                    byte_size,
                    capacity
                );
                return 0;
            }

            // 逐骨骼写入位置
            let dst_floats =
                unsafe { std::slice::from_raw_parts_mut(dst as *mut f32, bone_count * 3) };
            for i in 0..bone_count {
                if let Some(bone) = model.bone_manager.get_bone(i) {
                    let pos = bone.position();
                    dst_floats[i * 3] = pos.x;
                    dst_floats[i * 3 + 1] = pos.y;
                    dst_floats[i * 3 + 2] = pos.z;
                }
            }
            return bone_count as jint;
        }
        0
    })
}

/// 复制实时 UV 数据到 ByteBuffer（经过 UV Morph 变形后）
/// 每个顶点 2 个 float (u, v)，共 vertexCount * 8 字节
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyRealtimeUVsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jint {
    jni_guard!(env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let model = model_arc.lock().unwrap();
            let uv_raw = &model.update_uvs_raw;
            if uv_raw.is_empty() {
                return 0;
            }

            let vertex_count = uv_raw.len() / 2;
            let byte_size = uv_raw.len() * 4; // f32 = 4 bytes
            let dst = match env.get_direct_buffer_address(&buffer) {
                Ok(p) => p,
                Err(_) => return 0,
            };
            let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
            if byte_size > capacity {
                log::error!(
                    "CopyRealtimeUVsToBuffer: 需要 {} 字节, 容量 {}",
                    byte_size,
                    capacity
                );
                return 0;
            }

            unsafe {
                let src = uv_raw.as_ptr() as *const u8;
                ptr::copy_nonoverlapping(src, dst, byte_size);
            }
            return vertex_count as jint;
        }
        0
    })
}

// ============================================================================
// 内存统计
// ============================================================================

/// 获取模型在 Rust 堆上的内存占用（字节）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetModelMemoryUsage(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let m = model_arc.lock().unwrap();
            m.memory_usage() as jlong
        } else {
            0
        }
    })
}

// ============================================================================
// VR 联动
// ============================================================================

/// 批量设置 VR 追踪数据（3 追踪点 × 7 float = 21）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetVRTrackingData(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    tracking_data: jni::objects::JFloatArray,
) {
    jni_guard!(env, {
        let mut buf = [0.0f32; 21];
        if env
            .get_float_array_region(&tracking_data, 0, &mut buf)
            .is_err()
        {
            return;
        }
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut m = model_arc.lock().unwrap();
            m.set_vr_tracking_data(&buf);
        }
    })
}

/// 启用/禁用 VR 模式
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ApplyVRTrackingInput(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    tracking_data: jni::objects::JFloatArray,
) {
    jni_guard!(env, {
        let mut buf = [0.0f32; 21];
        if env
            .get_float_array_region(&tracking_data, 0, &mut buf)
            .is_err()
        {
            return;
        }

        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut m = model_arc.lock().unwrap();
            m.apply_java_vr_tracking_input_packet(&buf);
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetVREnabled(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    enabled: jboolean,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut m = model_arc.lock().unwrap();
            m.set_vr_enabled(enabled != 0);
        }
    })
}

/// 设置 VR IK 参数
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetVRIKParams(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    arm_ik_strength: jfloat,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut m = model_arc.lock().unwrap();
            m.set_vr_ik_strength(arm_ik_strength);
        }
    })
}

/// 设置舞台模式腿部 IK 是否启用。
/// 设置 VR 手部渲染模式（0=全身, 1=仅左手, 2=仅右手）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetVRHandMode(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    mode: jint,
) {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model) {
            let mut m = model_arc.lock().unwrap();
            m.set_vr_hand_mode(mode as u8);
        }
    })
}

/// 加载 VRM 模型
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_LoadModelVRM(
    env: JNIEnv,
    _class: JClass,
    filename: JString,
    _dir: JString,
    _layer_count: jlong,
) -> jlong {
    jni_guard!(env, {
        let filename_str: String = match env.get_string(&filename) {
            Ok(s) => s.into(),
            Err(_) => return 0,
        };

        match load_vrm(&filename_str) {
            Ok(model) => register_model(model),
            Err(e) => {
                log::error!("Failed to load VRM: {}", e);
                0
            }
        }
    })
}

/// 加载 glTF / GLB 模型
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_LoadModelGLTF(
    env: JNIEnv,
    _class: JClass,
    filename: JString,
    _dir: JString,
    _layer_count: jlong,
) -> jlong {
    jni_guard!(env, {
        let filename_str: String = match env.get_string(&filename) {
            Ok(s) => s.into(),
            Err(_) => return 0,
        };

        match load_gltf(&filename_str) {
            Ok(model) => register_model(model),
            Err(e) => {
                log::error!("Failed to load glTF/GLB: {}", e);
                0
            }
        }
    })
}

/// 查询模型是否为 VRM 格式
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsVrmModel(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        if let Some(m) = models.get(&model) {
            let m = m.lock().unwrap();
            if m.is_vrm() {
                1
            } else {
                0
            }
        } else {
            0
        }
    })
}

/// 获取模型可用 LOD 层级数量（含 LOD0）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetLodLevelCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jint {
    jni_guard!(_env, {
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .map(|m| m.lock().unwrap().lod_level_count() as jint)
            .unwrap_or(1)
    })
}

/// 获取指定 LOD 层级的索引数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetLodIndexCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    lod_level: jint,
) -> jint {
    jni_guard!(_env, {
        if lod_level < 0 {
            return 0;
        }
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .map(|m| m.lock().unwrap().lod_index_count(lod_level as usize) as jint)
            .unwrap_or(0)
    })
}

/// 复制指定 LOD 层级的 32 位索引数组到 DirectByteBuffer，返回写入的索引数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyLodIndicesToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    lod_level: jint,
    buffer: JByteBuffer,
) -> jint {
    jni_guard!(env, {
        if lod_level < 0 {
            return 0;
        }
        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);

        let models = MODELS.read().unwrap();
        let Some(model_arc) = models.get(&model) else {
            return 0;
        };
        let model = model_arc.lock().unwrap();
        let indices = model.lod_indices(lod_level as usize);
        let byte_size = indices.len().saturating_mul(4);
        if byte_size == 0 || byte_size > capacity {
            return 0;
        }
        unsafe {
            ptr::copy_nonoverlapping(indices.as_ptr() as *const u8, dst, byte_size);
        }
        indices.len() as jint
    })
}

/// 获取指定 LOD 层级的活跃顶点数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetLodActiveVertexCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    lod_level: jint,
) -> jint {
    jni_guard!(_env, {
        if lod_level < 0 {
            return 0;
        }
        let models = MODELS.read().unwrap();
        models
            .get(&model)
            .map(|m| m.lock().unwrap().lod_active_vertex_count(lod_level as usize) as jint)
            .unwrap_or(0)
    })
}

/// 复制指定 LOD 层级的活跃顶点索引数组（u32）到 DirectByteBuffer，返回写入的数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyLodActiveVerticesToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    lod_level: jint,
    buffer: JByteBuffer,
) -> jint {
    jni_guard!(env, {
        if lod_level < 0 {
            return 0;
        }
        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);

        let models = MODELS.read().unwrap();
        let Some(model_arc) = models.get(&model) else {
            return 0;
        };
        let model = model_arc.lock().unwrap();
        let verts = model.lod_active_vertices(lod_level as usize);
        let byte_size = verts.len().saturating_mul(4);
        if byte_size == 0 || byte_size > capacity {
            return 0;
        }
        unsafe {
            ptr::copy_nonoverlapping(verts.as_ptr() as *const u8, dst, byte_size);
        }
        verts.len() as jint
    })
}

/// 按 LOD 等级与第一人称视图批量获取子网格渲染元数据
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_BatchGetSubMeshDataForLod(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
    lod_level: jint,
    first_person_view: jboolean,
) -> jint {
    jni_guard!(env, {
        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if capacity == 0 {
            return 0;
        }
        let models = MODELS.read().unwrap();
        let Some(model_arc) = models.get(&model) else {
            return 0;
        };
        let mut model = model_arc.lock().unwrap();
        let slice = unsafe { std::slice::from_raw_parts_mut(dst, capacity) };
        let level = if lod_level < 0 { 0 } else { lod_level as usize };
        model.batch_get_sub_mesh_data_for_lod(slice, level, first_person_view != 0) as jint
    })
}

/// 设置高面数模型 LOD 磁盘缓存目录（传空字符串或 null 禁用）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetLodCacheDir(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
) {
    jni_guard!(env, {
        if dir.is_null() {
            crate::model::set_lod_cache_dir(None);
            return;
        }
        let path_opt = env
            .get_string(&dir)
            .ok()
            .map(String::from)
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .map(std::path::PathBuf::from);
        crate::model::set_lod_cache_dir(path_opt);
    })
}
