//! JNI interface of the FotoCarft app (`de.fotocarft.engine.NativeEngine` in Kotlin).

mod editor;
pub mod edits;
pub mod info;
pub mod steps;

use std::panic::{AssertUnwindSafe, catch_unwind};
use std::sync::{Mutex, MutexGuard, PoisonError};

use jni::JNIEnv;
use jni::objects::{JByteArray, JClass, JIntArray, JString};
use jni::sys::{jboolean, jbyteArray, jdoubleArray, jint, jlong, jstring};

pub use editor::{Applied, Coverage, DRAFT_SIDE, Editor, PREVIEW_SIDE, Picture, Result};
use edits::Edits;
use steps::Step;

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

fn parsed<T: serde::de::DeserializeOwned>(env: &mut JNIEnv, json: &JString) -> Result<T> {
    let json: String = env.get_string(json).map_err(text)?.into();
    serde_json::from_str(&json).map_err(|e| e.to_string())
}

fn json_string(env: &mut JNIEnv, value: &serde_json::Value) -> Result<jstring> {
    Ok(env.new_string(value.to_string()).map_err(text)?.into_raw())
}

/// [`info::Info`] and `"firstLayer"`, `"warnings"`
#[unsafe(no_mangle)]
pub extern "system" fn Java_de_fotocarft_engine_NativeEngine_info(mut env: JNIEnv, _: JClass, handle: jlong, revision: jint) -> jstring {
    guarded(&mut env, std::ptr::null_mut(), |env| {
        let e = editor(handle)?;
        let revision = revision as u32;
        let mut info = serde_json::to_value(e.info(revision)?).map_err(|e| e.to_string())?;
        if revision == 0 {
            info["firstLayer"] = e.first_layer()?.into();
            info["warnings"] = e.warnings().into();
        }
        json_string(env, &info)
    })
}

/// Takes a step for good. `keep` lists the revisions still needed for undoing.
/// `{"revision", "layer", "copied": [[from, to]], "baked": [id]}`
#[unsafe(no_mangle)]
pub extern "system" fn Java_de_fotocarft_engine_NativeEngine_apply(
    mut env: JNIEnv,
    _: JClass,
    handle: jlong,
    edits: JString,
    step: JString,
    keep: JIntArray,
) -> jstring {
    guarded(&mut env, std::ptr::null_mut(), |env| {
        let edits: Edits = parsed(env, &edits)?;
        let step: Step = parsed(env, &step)?;
        let mut kept = vec![0; env.get_array_length(&keep).map_err(text)? as usize];
        env.get_int_array_region(&keep, 0, &mut kept).map_err(text)?;
        let kept: Vec<u32> = kept.into_iter().map(|r| r as u32).collect();
        let done = editor(handle)?.apply(&edits, &step, &kept)?;
        json_string(env, &serde_json::json!({"revision": done.revision, "layer": done.layer, "copied": done.copied, "baked": done.baked}))
    })
}

/// One byte for each pixel: how far it is selected, or shown by the mask of `layer` if that is not
/// 0. Null without a selection or mask.
#[unsafe(no_mangle)]
pub extern "system" fn Java_de_fotocarft_engine_NativeEngine_coverage(
    mut env: JNIEnv,
    _: JClass,
    handle: jlong,
    revision: jint,
    layer: jlong,
    size: JIntArray,
) -> jbyteArray {
    guarded(&mut env, std::ptr::null_mut(), |env| {
        let Some(coverage) = editor(handle)?.coverage(revision as u32, (layer != 0).then_some(layer as u64))? else {
            return Ok(std::ptr::null_mut());
        };
        env.set_int_array_region(&size, 0, &[coverage.width as jint, coverage.height as jint]).map_err(text)?;
        Ok(env.byte_array_from_slice(&coverage.values).map_err(text)?.into_raw())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_de_fotocarft_engine_NativeEngine_thumbnail(
    mut env: JNIEnv,
    _: JClass,
    handle: jlong,
    revision: jint,
    layer: jlong,
    side: jint,
    size: JIntArray,
) -> jbyteArray {
    guarded(&mut env, std::ptr::null_mut(), |env| {
        let picture = editor(handle)?.thumbnail(revision as u32, layer as u64, side.clamp(1, 1024) as u32)?;
        env.set_int_array_region(&size, 0, &[picture.width as jint, picture.height as jint]).map_err(text)?;
        Ok(env.byte_array_from_slice(&picture.pixels).map_err(text)?.into_raw())
    })
}

/// Left, top, right and bottom of a layer's pixels in fractions of the photo; null if it has none.
#[unsafe(no_mangle)]
pub extern "system" fn Java_de_fotocarft_engine_NativeEngine_bounds(mut env: JNIEnv, _: JClass, handle: jlong, revision: jint, layer: jlong) -> jdoubleArray {
    guarded(&mut env, std::ptr::null_mut(), |env| {
        let Some(bounds) = editor(handle)?.bounds(revision as u32, layer as u64)? else { return Ok(std::ptr::null_mut()) };
        let array = env.new_double_array(4).map_err(text)?;
        env.set_double_array_region(&array, 0, &bounds).map_err(text)?;
        Ok(array.into_raw())
    })
}

/// A JSON list of the font names text can use.
#[unsafe(no_mangle)]
pub extern "system" fn Java_de_fotocarft_engine_NativeEngine_fonts(mut env: JNIEnv, _: JClass) -> jstring {
    guarded(&mut env, std::ptr::null_mut(), |env| json_string(env, &info::fonts()?.into()))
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
        let edits: Edits = parsed(env, &json)?;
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
        let edits: Edits = parsed(env, &json)?;
        let extension: String = env.get_string(&extension).map_err(text)?.into();
        let bytes = editor(handle)?.export(&edits, &extension, quality.clamp(1, 100) as u8)?;
        Ok(env.byte_array_from_slice(&bytes).map_err(text)?.into_raw())
    })
}
