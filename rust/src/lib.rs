//! JNI interface of the FotoCarft app (`de.fotocarft.engine.NativeEngine` in Kotlin).

mod editor;

use std::panic::{AssertUnwindSafe, catch_unwind};
use std::sync::{Mutex, MutexGuard, PoisonError};

use jni::JNIEnv;
use jni::objects::{JByteArray, JByteBuffer, JClass, JString};
use jni::sys::{jbyteArray, jfloat, jint, jlong, jstring};

pub use editor::{Adjustments, Editor, PREVIEW_SIDE, Result};

type Handle = Mutex<Editor>;

/// Runs `f`; an error or a panic becomes a Java exception and `fallback` is returned.
fn guarded<T>(env: &mut JNIEnv, fallback: T, f: impl FnOnce(&mut JNIEnv) -> Result<T>) -> T {
    let result = catch_unwind(AssertUnwindSafe(|| f(env))).unwrap_or_else(|_| Err("The image engine hit an internal error.".to_owned()));
    result.unwrap_or_else(|text| {
        if !env.exception_check().unwrap_or(false) {
            let _ = env.throw_new("de/fotocarft/engine/EngineException", text);
        }
        fallback
    })
}

fn editor<'a>(handle: jlong) -> Result<MutexGuard<'a, Editor>> {
    // SAFETY: Kotlin passes only a value `open` returned and does not use it after `close`.
    let handle = unsafe { (handle as *const Handle).as_ref() }.ok_or("No photo is open.")?;
    Ok(handle.lock().unwrap_or_else(PoisonError::into_inner))
}

fn text(e: jni::errors::Error) -> String {
    e.to_string()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_de_fotocarft_engine_NativeEngine_open(mut env: JNIEnv, _: JClass, name: JString, bytes: JByteArray) -> jlong {
    guarded(&mut env, 0, |env| {
        let name: String = env.get_string(&name).map_err(text)?.into();
        let bytes = env.convert_byte_array(&bytes).map_err(text)?;
        Ok(Box::into_raw(Box::new(Mutex::new(Editor::open(&name, &bytes)?))) as jlong)
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_de_fotocarft_engine_NativeEngine_close(mut env: JNIEnv, _: JClass, handle: jlong) {
    guarded(&mut env, (), |_| {
        if handle != 0 {
            // SAFETY: `handle` came from `open`, and Kotlin closes each one once.
            drop(unsafe { Box::from_raw(handle as *mut Handle) });
        }
        Ok(())
    });
}

/// `{"width", "height", "previewWidth", "previewHeight", "warnings"}`
#[unsafe(no_mangle)]
pub extern "system" fn Java_de_fotocarft_engine_NativeEngine_info(mut env: JNIEnv, _: JClass, handle: jlong) -> jstring {
    guarded(&mut env, std::ptr::null_mut(), |env| {
        let e = editor(handle)?;
        let ((width, height), (pw, ph)) = (e.size(), e.preview_size());
        let info = serde_json::json!({"width": width, "height": height, "previewWidth": pw, "previewHeight": ph, "warnings": e.warnings()});
        Ok(env.new_string(info.to_string()).map_err(text)?.into_raw())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_de_fotocarft_engine_NativeEngine_render(
    mut env: JNIEnv,
    _: JClass,
    handle: jlong,
    brightness: jfloat,
    contrast: jfloat,
    pixels: JByteBuffer,
) {
    guarded(&mut env, (), |env| {
        let (address, len) = (env.get_direct_buffer_address(&pixels).map_err(text)?, env.get_direct_buffer_capacity(&pixels).map_err(text)?);
        // SAFETY: a direct buffer's memory is valid for its capacity while `pixels` is referenced,
        // and Kotlin does not touch it during the call.
        let out = unsafe { std::slice::from_raw_parts_mut(address, len) };
        let mut e = editor(handle)?;
        e.adjust(Adjustments { brightness, contrast })?;
        e.render_preview(out)
    });
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_de_fotocarft_engine_NativeEngine_export(
    mut env: JNIEnv,
    _: JClass,
    handle: jlong,
    brightness: jfloat,
    contrast: jfloat,
    extension: JString,
    quality: jint,
) -> jbyteArray {
    guarded(&mut env, std::ptr::null_mut(), |env| {
        let extension: String = env.get_string(&extension).map_err(text)?.into();
        let mut e = editor(handle)?;
        e.adjust(Adjustments { brightness, contrast })?;
        let bytes = e.export(&extension, quality.clamp(1, 100) as u8)?;
        Ok(env.byte_array_from_slice(&bytes).map_err(text)?.into_raw())
    })
}
