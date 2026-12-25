//! JNI interface of the FotoCarft app (`de.fotocarft.engine.NativeEngine` in Kotlin).

mod editor;
pub mod edits;

use std::panic::{AssertUnwindSafe, catch_unwind};
use std::sync::{Mutex, MutexGuard, PoisonError};

use jni::JNIEnv;
use jni::objects::{JByteArray, JClass, JIntArray, JString};
use jni::sys::{jboolean, jbyteArray, jint, jlong, jstring};

pub use editor::{DRAFT_SIDE, Editor, PREVIEW_SIDE, Picture, Result};
use edits::Edits;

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

fn edits(env: &mut JNIEnv, json: &JString) -> Result<Edits> {
    let json: String = env.get_string(json).map_err(text)?.into();
    serde_json::from_str(&json).map_err(|e| e.to_string())
}

/// `{"width", "height", "warnings"}`
#[unsafe(no_mangle)]
pub extern "system" fn Java_de_fotocarft_engine_NativeEngine_info(mut env: JNIEnv, _: JClass, handle: jlong) -> jstring {
    guarded(&mut env, std::ptr::null_mut(), |env| {
        let e = editor(handle)?;
        let (width, height) = e.size();
        let info = serde_json::json!({"width": width, "height": height, "warnings": e.warnings()});
        Ok(env.new_string(info.to_string()).map_err(text)?.into_raw())
    })
}

/// Returns the pixels and fills `size` with the width and height, `histogram` with 256 counts each
/// of red, green and blue.
#[unsafe(no_mangle)]
pub extern "system" fn Java_de_fotocarft_engine_NativeEngine_draw(
    mut env: JNIEnv,
    _: JClass,
    handle: jlong,
    json: JString,
    draft: jboolean,
    size: JIntArray,
    histogram: JIntArray,
) -> jbyteArray {
    guarded(&mut env, std::ptr::null_mut(), |env| {
        let edits = edits(env, &json)?;
        let picture = editor(handle)?.draw(&edits, draft != 0)?;
        env.set_int_array_region(&size, 0, &[picture.width as jint, picture.height as jint]).map_err(text)?;
        env.set_int_array_region(&histogram, 0, &picture.histogram()).map_err(text)?;
        Ok(env.byte_array_from_slice(&picture.pixels).map_err(text)?.into_raw())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_de_fotocarft_engine_NativeEngine_export(
    mut env: JNIEnv,
    _: JClass,
    handle: jlong,
    json: JString,
    extension: JString,
    quality: jint,
) -> jbyteArray {
    guarded(&mut env, std::ptr::null_mut(), |env| {
        let edits = edits(env, &json)?;
        let extension: String = env.get_string(&extension).map_err(text)?.into();
        let bytes = editor(handle)?.export(&edits, &extension, quality.clamp(1, 100) as u8)?;
        Ok(env.byte_array_from_slice(&bytes).map_err(text)?.into_raw())
    })
}
