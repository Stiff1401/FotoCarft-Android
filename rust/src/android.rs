//! The bridge to the activity (`MainActivity.kt`): start-up, input, file pickers and the screen keyboard.

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::{AtomicI32, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, OnceLock, PoisonError};

use eframe::egui;
use jni::objects::{GlobalRef, JClass, JObject, JObjectArray, JString, JValue};
use jni::sys::{jfloat, jint, jlong};
use jni::{JNIEnv, JavaVM};
use photocraft_ui_egui::OsEvent;
use winit::platform::android::activity::AndroidApp;

use crate::input::{Input, Phase, Reading, Tool};
use crate::shell::{self, Dirs, Shell};

/// What the activity's thread hands to the interface's thread.
#[derive(Default)]
struct Mailbox {
    input: Vec<Input>,
    open: Vec<String>,
    /// The time of the newest reading, on the activity's clock, and when it came in.
    clock: Option<(u64, std::time::Instant)>,
    ctx: Option<egui::Context>,
}

static MAILBOX: Mutex<Option<Mailbox>> = Mutex::new(None);
static PICKS: Mutex<Option<HashMap<i32, rfd::android::Reply>>> = Mutex::new(None);
static NEXT_PICK: AtomicI32 = AtomicI32::new(1);
static ACTIVITY: OnceLock<(JavaVM, GlobalRef)> = OnceLock::new();

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(PoisonError::into_inner)
}

fn post(f: impl FnOnce(&mut Mailbox)) {
    let ctx = {
        let mut slot = lock(&MAILBOX);
        let mailbox = slot.get_or_insert_default();
        f(mailbox);
        mailbox.ctx.clone()
    };
    if let Some(ctx) = ctx {
        ctx.request_repaint();
    }
}

/// Calls the activity. A Java exception is logged and cleared.
fn call(what: &str, f: impl FnOnce(&mut JNIEnv<'_>, &JObject<'_>) -> jni::errors::Result<()>) {
    let Some((vm, activity)) = ACTIVITY.get() else { return };
    let mut env = match vm.attach_current_thread() {
        Ok(env) => env,
        Err(e) => return log::error!("{what}: {e}"),
    };
    // Local references go when the call is done: the interface's thread stays attached for good.
    let done = env.with_local_frame(32, |env| f(env, activity.as_obj()));
    if let Err(e) = done {
        log::error!("{what}: {e}");
        let _ = env.exception_describe();
        let _ = env.exception_clear();
    }
}

fn call_with_text(method: &'static str, text: &str) {
    call(method, |env, activity| {
        let text = env.new_string(text)?;
        env.call_method(activity, method, "(Ljava/lang/String;)V", &[JValue::Object(&text)])?;
        Ok(())
    });
}

/// Shows the activity's picker; the answer comes back through `picked`.
fn pick(pick: rfd::android::Pick, reply: rfd::android::Reply) {
    use rfd::android::PickKind;
    let id = NEXT_PICK.fetch_add(1, Ordering::Relaxed);
    lock(&PICKS).get_or_insert_default().insert(id, reply);
    let kind = match pick.kind {
        PickKind::Open => 0,
        PickKind::OpenMany => 1,
        PickKind::Folder => 2,
        PickKind::Save => 3,
    };
    call("pick", |env, activity| {
        let string = env.find_class("java/lang/String")?;
        let names = env.new_object_array(pick.filters.len() as jint, &string, JObject::null())?;
        let extensions = env.new_object_array(pick.filters.len() as jint, &string, JObject::null())?;
        for (at, (name, list)) in pick.filters.iter().enumerate() {
            let (name, list) = (env.new_string(name)?, env.new_string(list.join(","))?);
            env.set_object_array_element(&names, at as jint, name)?;
            env.set_object_array_element(&extensions, at as jint, list)?;
        }
        let folder = env.new_string(pick.directory.unwrap_or_default().to_string_lossy())?;
        let file = env.new_string(pick.file_name.unwrap_or_default())?;
        env.call_method(
            activity,
            "pick",
            "(II[Ljava/lang/String;[Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V",
            &[JValue::Int(id), JValue::Int(kind), JValue::Object(&names), JValue::Object(&extensions), JValue::Object(&folder), JValue::Object(&file)],
        )?;
        Ok(())
    });
}

#[unsafe(no_mangle)]
extern "system" fn Java_de_fotocarft_Native_picked(mut env: JNIEnv, _: JClass, id: jint, paths: JObjectArray) {
    let paths = strings(&mut env, &paths);
    let reply = lock(&PICKS).get_or_insert_default().remove(&id);
    if let Some(reply) = reply {
        reply.send(paths.into_iter().map(PathBuf::from).collect());
    }
}

#[unsafe(no_mangle)]
extern "system" fn Java_de_fotocarft_Native_open(mut env: JNIEnv, _: JClass, paths: JObjectArray) {
    let paths = strings(&mut env, &paths);
    post(|m| m.open.extend(paths));
}

fn strings(env: &mut JNIEnv<'_>, array: &JObjectArray<'_>) -> Vec<String> {
    let count = env.get_array_length(array).unwrap_or(0);
    (0..count)
        .filter_map(|at| {
            let text = JString::from(env.get_object_array_element(array, at).ok()?);
            env.get_string(&text).ok().map(String::from)
        })
        .collect()
}

#[unsafe(no_mangle)]
#[allow(clippy::too_many_arguments)]
extern "system" fn Java_de_fotocarft_Native_pointer(
    _: JNIEnv,
    _: JClass,
    tool: jint,
    phase: jint,
    id: jint,
    x: jfloat,
    y: jfloat,
    pressure: jfloat,
    tilt: jfloat,
    orientation: jfloat,
    buttons: jint,
    time: jlong,
) {
    let tool = match tool {
        1 => Tool::Pen,
        2 => Tool::Eraser,
        3 => Tool::Mouse,
        _ => Tool::Finger,
    };
    let phase = match phase {
        0 => Phase::Down,
        1 => Phase::Move,
        2 => Phase::Up,
        4 => Phase::Hover,
        5 => Phase::HoverExit,
        _ => Phase::Cancel,
    };
    let time = time.max(0) as u64;
    let reading = Reading { tool, phase, id, x, y, pressure, tilt, orientation, secondary: buttons & 1 != 0, middle: buttons & 2 != 0, time };
    post(|m| {
        m.input.push(Input::Pointer(reading));
        m.clock = Some((time, std::time::Instant::now()));
    });
}

#[unsafe(no_mangle)]
extern "system" fn Java_de_fotocarft_Native_wheel(_: JNIEnv, _: JClass, x: jfloat, y: jfloat) {
    post(|m| m.input.push(Input::Wheel(x, y)));
}

#[unsafe(no_mangle)]
extern "system" fn Java_de_fotocarft_Native_text(mut env: JNIEnv, _: JClass, text: JString) {
    if let Ok(text) = env.get_string(&text) {
        let text = String::from(text);
        post(|m| m.input.push(Input::Text(text)));
    }
}

/// 0 Backspace, 1 Enter, 2 Escape.
#[unsafe(no_mangle)]
extern "system" fn Java_de_fotocarft_Native_key(_: JNIEnv, _: JClass, key: jint) {
    let key = match key {
        0 => egui::Key::Backspace,
        1 => egui::Key::Enter,
        _ => egui::Key::Escape,
    };
    post(|m| m.input.push(Input::Key(key)));
}

/// Exists while a start has not shown its first frames. A start that finds it draws the picture without the graphics
/// processor, so a driver that crashes cannot lock the user out.
const STARTING: &str = "starting";
/// Frames shown before a start counts as good.
const GOOD_FRAMES: u32 = 20;

#[unsafe(no_mangle)]
fn android_main(android: AndroidApp) {
    android_logger::init_once(android_logger::Config::default().with_max_level(log::LevelFilter::Info).with_tag("FotoCraft"));
    std::panic::set_hook(Box::new(|info| log::error!("internal error: {info}")));
    if let Err(e) = start(android) {
        log::error!("{e}");
        call_with_text("failed", &e);
        // The message needs the activity: it ends the app when the user has read it.
        std::thread::sleep(std::time::Duration::from_secs(600));
    }
    call("quit", |env, activity| {
        env.call_method(activity, "quit", "()V", &[])?;
        Ok(())
    });
    std::thread::sleep(std::time::Duration::from_millis(400));
    // An event loop cannot be made twice in one process, so the next start needs a new one.
    std::process::exit(0);
}

fn start(android: AndroidApp) -> Result<(), String> {
    // SAFETY: android-activity hands out this process's VM and the running activity, both valid until this function
    // returns; the activity is kept through a global reference.
    let vm = unsafe { JavaVM::from_raw(android.vm_as_ptr().cast()) }.map_err(|e| e.to_string())?;
    let activity = {
        let env = vm.attach_current_thread_permanently().map_err(|e| e.to_string())?;
        // SAFETY: as above; the raw reference stays android-activity's.
        let activity = unsafe { JObject::from_raw(android.activity_as_ptr().cast()) };
        let global = env.new_global_ref(&activity).map_err(|e| e.to_string())?;
        std::mem::forget(activity);
        global
    };
    let _ = ACTIVITY.set((vm, activity));

    let files = android.internal_data_path().ok_or("no folder for the app's files")?;
    let dirs = Dirs { config: files.join("PhotoCraft"), recovery: files.join("Recovery") };
    for dir in [&dirs.config, &dirs.recovery] {
        std::fs::create_dir_all(dir).map_err(|e| format!("{}: {e}", dir.display()))?;
    }
    // SAFETY: no other thread of this library runs yet, and nothing in it reads the environment before this.
    unsafe {
        std::env::set_var("HOME", &files);
        std::env::set_var("PHOTOCRAFT_CONFIG_DIR", &dirs.config);
        std::env::set_var("TMPDIR", files.join("tmp"));
    }
    let _ = std::fs::create_dir_all(files.join("tmp"));
    photocraft_engine::installed_profiles::set_user_dir(Some(dirs.config.join("Profiles")));
    photocraft_ui_egui::type_tool::warm_fonts();
    rfd::android::set_picker(pick);

    let marker = dirs.config.join(STARTING);
    let crashed = marker.exists();
    let _ = std::fs::write(&marker, "");

    let mut options = eframe::NativeOptions { android_app: Some(android), persistence_path: Some(dirs.config.join("ui.ron")), ..Default::default() };
    options.system_font_fallback = false;
    photocraft_ui_egui::gpu_canvas::use_adapter_limits(&mut options.wgpu_options.wgpu_setup);
    let result = eframe::run_native(
        "FotoCraft",
        options,
        Box::new(move |cc| {
            let ctx = &cc.egui_ctx;
            post(|m| m.ctx = Some(ctx.clone()));
            let services = shell::services(&dirs, ctx, Arc::new(|path| call_with_text("written", path)));
            let mut app = shell::app(ctx, &dirs, services, craft::ui::shell::embed::listed_monitors(cc));
            app.services.open_url = Some(Box::new(|url: &str| {
                call_with_text("openUrl", url);
                Ok(())
            }));
            app.services.os_events = Some(Box::new(|| {
                let open = std::mem::take(&mut lock(&MAILBOX).get_or_insert_default().open);
                if open.is_empty() { Vec::new() } else { vec![OsEvent::Open(open)] }
            }));
            shell::connect_input(&mut app, || {
                let mut slot = lock(&MAILBOX);
                let mailbox = slot.get_or_insert_default();
                let now = mailbox.clock.map_or(0, |(time, at)| time + at.elapsed().as_millis() as u64);
                (std::mem::take(&mut mailbox.input), now)
            });
            if let Some(state) = cc.wgpu_render_state.clone() {
                let info = state.adapter.get_info();
                log::info!("graphics: {} ({:?})", info.name, info.backend);
                app.perf.gpu_info.set_adapter(&info);
                photocraft_ui_egui::texel_guard::install(ctx, &info);
                if crashed {
                    log::warn!("the last start did not finish: the picture is drawn without the graphics processor");
                    app.watch_window_device(&state.device);
                } else {
                    app.set_wgpu(state);
                    app.start_compositor(ctx);
                }
            }
            let shell = Shell::new(app, |show| {
                call("keyboard", |env, activity| {
                    env.call_method(activity, "keyboard", "(Z)V", &[JValue::Bool(show.into())])?;
                    Ok(())
                });
            });
            Ok(Box::new(Started { shell, marker: Some((marker, 0)) }))
        }),
    );
    result.map_err(|e| e.to_string())
}

/// Removes the start marker once the first frames are on the screen.
struct Started {
    shell: Shell,
    marker: Option<(PathBuf, u32)>,
}

impl eframe::App for Started {
    fn on_exit(&mut self) {
        self.shell.on_exit();
    }

    fn save(&mut self, storage: &mut dyn eframe::Storage) {
        self.shell.save(storage);
    }

    fn logic(&mut self, ctx: &egui::Context, frame: &mut eframe::Frame) {
        self.shell.logic(ctx, frame);
    }

    fn raw_input_hook(&mut self, ctx: &egui::Context, raw_input: &mut egui::RawInput) {
        self.shell.raw_input_hook(ctx, raw_input);
    }

    fn ui(&mut self, ui: &mut egui::Ui, frame: &mut eframe::Frame) {
        self.shell.ui(ui, frame);
        if let Some((path, frames)) = &mut self.marker {
            *frames += 1;
            if *frames >= GOOD_FRAMES {
                let _ = std::fs::remove_file(path);
                self.marker = None;
                call("ready", |env, activity| {
                    env.call_method(activity, "ready", "()V", &[])?;
                    Ok(())
                });
            } else {
                ui.ctx().request_repaint();
            }
        }
    }
}
