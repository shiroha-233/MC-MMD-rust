use super::MODELS;
use jni::objects::{JByteBuffer, JClass, JIntArray};
use jni::sys::{jint, jlong};
use jni::JNIEnv;

pub(crate) const MAX_VFX_BONES: usize = 32;
pub(crate) const MAX_VFX_MORPHS: usize = 64;
const MAX_VFX_FLOATS: usize = MAX_VFX_BONES * 16 + MAX_VFX_MORPHS;

fn read_indices_into(
    env: &JNIEnv,
    array: &JIntArray,
    dst: &mut [usize],
    max_len: usize,
) -> Result<usize, jint> {
    if array.is_null() {
        return Ok(0);
    }
    let raw_len = env.get_array_length(array).map_err(|_| -6)?;
    if raw_len < 0 {
        return Err(-6);
    }
    let len = raw_len as usize;
    if len > max_len {
        return Err(-3);
    }
    if len == 0 {
        return Ok(0);
    }
    let mut temp = [0i32; MAX_VFX_MORPHS];
    env.get_int_array_region(array, 0, &mut temp[..len])
        .map_err(|_| -6)?;
    for i in 0..len {
        let v = temp[i];
        if v < 0 {
            return Err(-2);
        }
        dst[i] = v as usize;
    }
    Ok(len)
}

/// Atomically samples evaluated bone globals and raw/effective morph weights into a direct LE buffer.
/// Never steps physics and never writes partial bytes on error.
///
/// Error codes:
/// - `-1`: invalid model handle
/// - `-2`: out-of-bounds or negative bone/morph index
/// - `-3`: index count exceeds packet budget (`B <= 32`, `R + E <= 64`)
/// - `-4`: non-finite output float encountered
/// - `-6`: invalid buffer, capacity, or byteLength mismatch
/// - `-7`: panic or poisoned lock
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyVfxPose(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    bone_indices: JIntArray,
    raw_morph_indices: JIntArray,
    effective_morph_indices: JIntArray,
    out: JByteBuffer,
    byte_length: jint,
) -> jint {
    jni_guard!(env, -7, {
        if byte_length < 0 {
            return -6;
        }
        let mut bone_idx_buf = [0usize; MAX_VFX_BONES];
        let mut raw_idx_buf = [0usize; MAX_VFX_MORPHS];
        let mut eff_idx_buf = [0usize; MAX_VFX_MORPHS];

        let bone_count = match read_indices_into(&env, &bone_indices, &mut bone_idx_buf, MAX_VFX_BONES) {
            Ok(n) => n,
            Err(code) => return code,
        };
        let raw_count = match read_indices_into(&env, &raw_morph_indices, &mut raw_idx_buf, MAX_VFX_MORPHS) {
            Ok(n) => n,
            Err(code) => return code,
        };
        let eff_count = match read_indices_into(&env, &effective_morph_indices, &mut eff_idx_buf, MAX_VFX_MORPHS) {
            Ok(n) => n,
            Err(code) => return code,
        };

        let Some(total_morphs) = raw_count.checked_add(eff_count) else {
            return -3;
        };
        if total_morphs > MAX_VFX_MORPHS {
            return -3;
        }

        let Some(bone_bytes) = bone_count.checked_mul(64) else {
            return -6;
        };
        let Some(morph_bytes) = total_morphs.checked_mul(4) else {
            return -6;
        };
        let Some(expected_bytes) = bone_bytes.checked_add(morph_bytes) else {
            return -6;
        };
        if expected_bytes != byte_length as usize {
            return -6;
        }
        if expected_bytes == 0 {
            return 0;
        }
        if out.is_null() {
            return -6;
        }
        let Ok(capacity) = env.get_direct_buffer_capacity(&out) else {
            return -6;
        };
        if capacity < expected_bytes {
            return -6;
        }
        let Ok(address) = env.get_direct_buffer_address(&out) else {
            return -6;
        };
        if address.is_null() {
            return -6;
        }

        // Lock order: clone Arc under MODELS read lock, release read lock, then lock model once.
        let model_arc = MODELS
            .read()
            .unwrap_or_else(super::boundary::reject_poison)
            .get(&model)
            .cloned();
        let Some(model_arc) = model_arc else {
            return -1;
        };

        let mut staged = [0.0f32; MAX_VFX_FLOATS];
        let float_count = {
            let mut model = model_arc
                .lock()
                .unwrap_or_else(super::boundary::reject_poison);
            match model.copy_vfx_pose(
                &bone_idx_buf[..bone_count],
                &raw_idx_buf[..raw_count],
                &eff_idx_buf[..eff_count],
                &mut staged,
            ) {
                Ok(n) => n,
                Err(code) => return code,
            }
        };

        if float_count * 4 != expected_bytes {
            return -6;
        }
        let bytes = unsafe { std::slice::from_raw_parts_mut(address, expected_bytes) };
        for (i, &val) in staged[..float_count].iter().enumerate() {
            bytes[i * 4..i * 4 + 4].copy_from_slice(&val.to_le_bytes());
        }
        expected_bytes as jint
    })
}
