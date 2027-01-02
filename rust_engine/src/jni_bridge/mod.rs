//! JNI 绑定层 - 与 Java 代码交互

macro_rules! jni_guard {
    ($env:ident, $body:block) => {{
        let mut __jni_env = $env;
        crate::jni_bridge::boundary::guard(&mut __jni_env, Default::default(), |$env| $body)
    }};
    ($env:ident, $default:expr, $body:block) => {{
        let mut __jni_env = $env;
        crate::jni_bridge::boundary::guard(&mut __jni_env, $default, |$env| $body)
    }};
}

mod animation_handle;
mod boundary;
mod evaluation_profile;
mod issue_diagnostics;
mod material_sphere;
mod model_handle;
mod native_func;
mod render_view;
mod solver_quality;
pub(crate) mod tacz_arm_target;
mod tail_options;
mod vfx_pose;

#[cfg(test)]
mod resource_lifecycle_tests;

pub use animation_handle::AnimationHandle;
pub use model_handle::ModelHandle;
pub use native_func::*;

use once_cell::sync::Lazy;
use std::collections::HashMap;
use std::sync::{Arc, Mutex, RwLock};

use crate::animation::fbx_loader::FbxCache;
use crate::animation::VmdAnimation;
use crate::model::MmdModel;
use crate::texture::Texture;

/// FBX 文件解析缓存（避免重复解析大文件）
pub static FBX_CACHE: Lazy<RwLock<HashMap<String, Arc<FbxCache>>>> =
    Lazy::new(|| RwLock::new(HashMap::new()));

/// 全局模型存储
pub static MODELS: Lazy<RwLock<HashMap<i64, Arc<Mutex<MmdModel>>>>> =
    Lazy::new(|| RwLock::new(HashMap::new()));

/// 全局动画存储
pub static ANIMATIONS: Lazy<RwLock<HashMap<i64, Arc<VmdAnimation>>>> =
    Lazy::new(|| RwLock::new(HashMap::new()));

/// 全局纹理存储
pub static TEXTURES: Lazy<RwLock<HashMap<i64, Arc<Texture>>>> =
    Lazy::new(|| RwLock::new(HashMap::new()));

/// 生成唯一句柄 ID
fn next_handle_id() -> i64 {
    use std::sync::atomic::{AtomicI64, Ordering};
    static COUNTER: AtomicI64 = AtomicI64::new(1);
    COUNTER.fetch_add(1, Ordering::SeqCst)
}

/// 注册模型并返回句柄
pub fn register_model(model: MmdModel) -> i64 {
    let id = next_handle_id();
    let Ok(mut models) = MODELS.write() else {
        log::error!("JNI model registry lock poisoned while registering model");
        return 0;
    };
    models.insert(id, Arc::new(Mutex::new(model)));
    id
}

/// 注册动画并返回句柄
pub fn register_animation(animation: VmdAnimation) -> i64 {
    let id = next_handle_id();
    let Ok(mut animations) = ANIMATIONS.write() else {
        log::error!("JNI animation registry lock poisoned while registering animation");
        return 0;
    };
    animations.insert(id, Arc::new(animation));
    id
}

/// 注册纹理并返回句柄
pub fn register_texture(texture: Texture) -> i64 {
    let id = next_handle_id();
    let Ok(mut textures) = TEXTURES.write() else {
        log::error!("JNI texture registry lock poisoned while registering texture");
        return 0;
    };
    textures.insert(id, Arc::new(texture));
    id
}
