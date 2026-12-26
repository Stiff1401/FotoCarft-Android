//! The app around PhotoCraft's interface: its services (files, saving, crash recovery) and a small bar with the keys a
//! tablet has no keyboard for.

use std::cell::RefCell;
use std::path::{Path, PathBuf};
use std::rc::Rc;
use std::sync::Arc;

use eframe::egui;
use photocraft_doc::Document;
use photocraft_engine::Session;
use photocraft_format::RecoveryStore;
use photocraft_ui_egui::window_policy::{self, Backend, TitleBarPref};
use photocraft_ui_egui::{ExportSettings, FileStamp, PhotocraftApp, Prefix, Recoverable, Services, i18n, jobs_ui::SaveCtl};
use serde_json::json;

use crate::input::{Input, Translator};

/// The folders the app keeps its own files in.
#[derive(Clone, Debug)]
pub struct Dirs {
    pub config: PathBuf,
    pub recovery: PathBuf,
}

/// Called with every file the app wrote, so the gallery shows it.
pub type Written = Arc<dyn Fn(&str) + Send + Sync>;

/// Runs `f`; a panic inside it becomes an error, so the open documents stay in place.
fn guard<T>(what: &str, f: impl FnOnce() -> Result<T, String>) -> Result<T, String> {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(f))
        .unwrap_or_else(|_| Err(format!("{what} failed with an internal error; your open documents are unchanged")))
}

/// How much of a save's progress is encoding; the rest is writing.
const ENCODE_SHARE: f32 = 0.85;

fn save_file(doc: &Document, path: &str, settings: &ExportSettings, ctl: &SaveCtl) -> Result<Vec<String>, String> {
    ctl.progress(0.0, "Encoding");
    let cancelled = || ctl.check().is_err();
    let progress = |f: f32| ctl.progress(f * ENCODE_SHARE, "");
    let interrupt = photocraft_raster::Interrupt::new(&cancelled, &progress);
    let done = guard("Save", || photocraft_io::encode_with(doc, path, &settings.io_options(), &interrupt).map_err(|e| e.to_string()))?;
    ctl.commit()?;
    ctl.progress(ENCODE_SHARE, "Writing");
    let writing = |f: f32| ctl.progress(ENCODE_SHARE + (0.99 - ENCODE_SHARE) * f, "");
    let target = Path::new(path);
    match &done.encoded {
        photocraft_io::Encoded::Bytes(bytes) => photocraft_format::atomic_write_progress(target, bytes, &writing),
        photocraft_io::Encoded::Psd(_) => {
            let len = done.encoded.encoded_len().unwrap_or(0);
            photocraft_format::atomic_write_stream_progress(target, len, &writing, &mut |w| done.encoded.write_to(w))
        }
    }
    .map_err(|e| e.to_string())?;
    ctl.progress(1.0, "");
    Ok(done.warnings)
}

fn same_file(a: &str, b: &str) -> bool {
    match (std::fs::canonicalize(a), std::fs::canonicalize(b)) {
        (Ok(a), Ok(b)) => a == b,
        _ => false,
    }
}

/// Unsaved work is written to `dir` in the background and offered again after a crash.
fn recovery_services(dir: PathBuf) -> Services {
    type Store = Rc<RefCell<RecoveryStore>>;
    fn with<R>(store: &Store, f: impl FnOnce(&mut RecoveryStore) -> R) -> Result<R, String> {
        Ok(f(&mut *store.try_borrow_mut().map_err(|_| "crash recovery is busy".to_string())?))
    }
    let store: Store = Rc::new(RefCell::new(RecoveryStore::new(dir.clone())));
    let (saves, results, flush, discard) = (store.clone(), store.clone(), store.clone(), store.clone());
    Services {
        autosave: Some(Box::new(move |doc: &Arc<Document>, revision, path: Option<&str>| {
            with(&saves, |s| s.autosave_checked(doc, revision, path.map(str::to_owned)))?
        })),
        autosave_results: Some(Box::new(move || with(&results, RecoveryStore::take_completed).unwrap_or_default())),
        flush_autosaves: Some(Box::new(move || with(&flush, RecoveryStore::flush).unwrap_or_default())),
        discard_autosave: Some(Box::new(move |id| {
            let _ = with(&discard, |s| s.discard(id));
        })),
        recover: Some(Box::new(move || {
            photocraft_format::list_recovery(&dir)
                .into_iter()
                .map(|e| Recoverable {
                    key: e.info.key.clone(),
                    name: e.info.document_name.clone(),
                    path: e.info.original_path.clone(),
                    load: Box::new(move || photocraft_format::recover(&e).map_err(|e| e.to_string())),
                })
                .collect()
        })),
        adopt_autosave: Some(Box::new(move |id, key: &str| {
            let _ = with(&store, |s| s.adopt(id, key));
        })),
        ..Default::default()
    }
}

/// Everything PhotoCraft asks the system for, as its desktop app provides it.
pub fn services(dirs: &Dirs, ctx: &egui::Context, written: Written) -> Services {
    let wake = {
        let ctx = ctx.clone();
        craft::host::Wake::new(move || ctx.request_repaint())
    };
    let (files, file_panels) = craft::dialogs::service::FileService::new(wake);
    let settings = craft::settings::SettingsStore::open_with(photocraft_engine::prefs::store_options(Some(&dirs.config)));
    let memo = dirs.config.join("gpu-compositor.json");
    let (load_memo, save_memo) = (memo.clone(), memo);
    let (saved, wrote, wrote_new) = (written.clone(), written.clone(), written);
    Services {
        import: Some(Box::new(|name, bytes, opts| {
            guard("Open", || photocraft_io::import_with_options(name, bytes, opts).map(|r| (r.document, r.warnings)).map_err(|e| e.to_string()))
        })),
        export: Some(Box::new(|doc: &Document, path: &str, settings: &ExportSettings| {
            guard("Export", || photocraft_io::export(doc, path, &settings.io_options()).map(|r| (r.bytes, r.warnings)).map_err(|e| e.to_string()))
        })),
        save_file: Some(Arc::new(move |doc: &Document, path: &str, settings: &ExportSettings, ctl: &SaveCtl| {
            let warnings = save_file(doc, path, settings, ctl)?;
            saved(path);
            Ok(warnings)
        })),
        files: Some(Arc::new(files)),
        file_panels: Some(file_panels),
        settings: Some(settings),
        write: Some(Box::new(move |path: &str, bytes: &[u8]| {
            photocraft_format::atomic_write(Path::new(path), bytes).map_err(|e| e.to_string())?;
            wrote(path);
            Ok(())
        })),
        write_new: Some(Box::new(move |path: &str, bytes: &[u8]| {
            photocraft_format::write_export_noreplace(Path::new(path), bytes).map_err(|e| format!("{path}: {e}"))?;
            wrote_new(path);
            Ok(())
        })),
        file_stamp: Some(Box::new(|path: &str| {
            let meta = std::fs::metadata(path).ok()?;
            Some(FileStamp { len: meta.len(), modified: meta.modified().ok() })
        })),
        same_file: Some(Box::new(same_file)),
        load_gpu_memo: Some(Box::new(move || std::fs::read_to_string(&load_memo).ok().filter(|t| t.len() <= photocraft_ui_egui::gpu_memo::MAX_GPU_MEMO_BYTES))),
        save_gpu_memo: Some(Box::new(move |text: &str| photocraft_format::atomic_write(&save_memo, text.as_bytes()).map_err(|e| e.to_string()))),
        append_text: Some(Box::new(|path: &str, text: &str| {
            use std::io::Write as _;
            let mut file = std::fs::OpenOptions::new().create(true).append(true).open(path).map_err(|e| e.to_string())?;
            file.write_all(text.as_bytes()).map_err(|e| e.to_string())
        })),
        preset_store: Some(photocraft_engine::preset_store::open_dir_async(dirs.config.join("Presets"))),
        ..recovery_services(dirs.recovery.clone())
    }
}

/// Sets PhotoCraft up on `ctx` with `services`. `windows` lists the screens.
pub fn app(ctx: &egui::Context, dirs: &Dirs, services: Services, windows: Arc<dyn craft::window::system::WindowSystem>) -> Box<PhotocraftApp> {
    let first_start = !dirs.config.join(FIRST_START).exists();
    let interface = services.settings.as_ref().map(|s| s.0.get().prefs.interface.clone()).unwrap_or_default();
    // Android has no title bar of its own to replace.
    let decision = window_policy::decide_for(Prefix::new("PHOTOCRAFT"), Backend::from_env(), TitleBarPref::System);
    PhotocraftApp::setup_window_with_preferences(ctx, Default::default(), decision, Some(&dirs.config), &interface, windows);
    let mut app = PhotocraftApp::with_context(ctx.clone(), Session::new(), services);
    app.background_jobs = true;
    if first_start {
        for (path, value) in [
            ("interface.language", json!("de")),
            // PhotoCraft's own updates are desktop installers.
            ("general.automaticallyCheckUpdates", json!(false)),
        ] {
            if let Err(e) = app.run("prefs.set", json!({ "path": path, "value": value })) {
                log::warn!("first start, {path}: {e}");
            }
        }
        // Retouching on an empty layer above the photo only finds something to copy when it looks at the layers below.
        let options = &mut app.ui.tool_options;
        let mut sample_all = options.sample_all;
        (sample_all.spot_healing, sample_all.remove) = (true, true);
        (sample_all.blur, sample_all.sharpen, sample_all.smudge) = (true, true, true);
        options.sample_all = sample_all;
        options.clone_sample = "currentAndBelow".into();
        if let Err(e) = std::fs::write(dirs.config.join(FIRST_START), "") {
            log::warn!("first start: {e}");
        }
    }
    app
}

/// Feeds the readings `source` hands over into the interface: (readings since the last frame, now on their clock).
pub fn connect_input(app: &mut PhotocraftApp, mut source: impl FnMut() -> (Vec<Input>, u64) + 'static) {
    let feed = app.stylus.feed.clone();
    let mut translator = Translator::default();
    app.services.tablet_poll = Some(Box::new(move |ctx: &egui::Context, raw: &mut egui::RawInput| {
        let (inputs, now) = source();
        let held = raw.events.iter().rev().find_map(|e| if let egui::Event::ModifiersChanged(m) = e { Some(*m) } else { None });
        let held = held.unwrap_or_else(|| ctx.input(|i| i.modifiers));
        if let Some(wait) = translator.translate(inputs, ctx.pixels_per_point(), now, held, &feed, &mut raw.events) {
            ctx.request_repaint_after(std::time::Duration::from_millis(wait + 1));
        }
    }));
}

/// Exists once the first start's settings were made, so later changes in Preferences stay.
const FIRST_START: &str = "first-start-done";

/// PhotoCraft with the tablet's key bar.
pub struct Shell {
    pub app: Box<PhotocraftApp>,
    /// Told after each frame whether text can be typed; the bool says the user asked for the keyboard.
    pub keyboard: Box<dyn FnMut(bool)>,
    typing: bool,
    focused: bool,
    /// Where the key bar is from the window's lower left corner, so it stays there when the window's size changes.
    keys: egui::Vec2,
    dialog: bool,
}

impl Shell {
    pub fn new(app: Box<PhotocraftApp>, keyboard: impl FnMut(bool) + 'static) -> Self {
        Self { app, keyboard: Box::new(keyboard), typing: false, focused: true, keys: egui::vec2(82.0, -100.0), dialog: false }
    }

    /// Shift, Ctrl and Alt to hold down, undo and redo. PhotoCraft's own Modifier Keys panel shares the held keys.
    fn key_bar(&mut self, ctx: &egui::Context) {
        let screen = ctx.content_rect();
        let mut run = None;
        let area = egui::Area::new(egui::Id::unique("fotocraft-keys")).order(egui::Order::Foreground).movable(true).constrain(true);
        let shown = area.current_pos(screen.left_bottom() + self.keys).show(
            ctx,
            |ui| {
                egui::Frame::popup(ui.style()).show(ui, |ui| {
                    ui.horizontal(|ui| {
                        grip(ui);
                        let size = egui::vec2(52.0, 32.0);
                        let held = &mut self.app.ui.shell.latched;
                        for (label, on) in [("Shift", &mut held.shift), ("Strg", &mut held.cmd), ("Alt", &mut held.alt)] {
                            if ui.add_sized(size, egui::Button::selectable(*on, label)).clicked() {
                                *on = !*on;
                            }
                        }
                        for (forward, hint, command) in [(false, "Undo", "edit.undo"), (true, "Redo", "edit.redo")] {
                            let button = ui.add_sized(size, egui::Button::new(""));
                            turn_arrow(ui, button.rect.center(), forward);
                            if button.on_hover_text(i18n::t(hint)).clicked() {
                                run = Some(command);
                            }
                        }
                    });
                });
            },
        );
        if shown.response.dragged() {
            self.keys = shown.response.rect.min - screen.left_bottom();
        }
        if let Some(command) = run {
            // Nothing to undo is no error worth a message.
            let _ = self.app.run(command, json!({}));
        }
    }
}

// PhotoCraft's font has no signs for these, so they are drawn.

/// The dots to move the key bar by.
fn grip(ui: &mut egui::Ui) {
    let (rect, _) = ui.allocate_exact_size(egui::vec2(16.0, 32.0), egui::Sense::hover());
    for column in [-3.0, 3.0] {
        for row in [-7.0, 0.0, 7.0] {
            ui.painter().circle_filled(rect.center() + egui::vec2(column, row), 1.5, ui.visuals().weak_text_color());
        }
    }
}

/// An arrow that turns back, or forward for redo.
fn turn_arrow(ui: &egui::Ui, center: egui::Pos2, forward: bool) {
    let side = if forward { -1.0 } else { 1.0 };
    let at = |x: f32, y: f32| center + egui::vec2(x * side, y);
    let stroke = egui::Stroke::new(1.6, ui.visuals().text_color());
    let mut line = vec![at(-7.0, -3.0), at(2.0, -3.0)];
    line.extend((-4..=4).map(|step| {
        let angle = step as f32 * std::f32::consts::FRAC_PI_8;
        at(2.0 + 4.5 * angle.cos(), 1.5 + 4.5 * angle.sin())
    }));
    line.push(at(-3.0, 6.0));
    ui.painter().add(egui::Shape::line(line, stroke));
    ui.painter().add(egui::Shape::line(vec![at(-3.5, -6.5), at(-7.0, -3.0), at(-3.5, 0.5)], stroke));
}

impl eframe::App for Shell {
    fn on_exit(&mut self) {
        self.app.on_exit();
    }

    fn save(&mut self, storage: &mut dyn eframe::Storage) {
        self.app.save(storage);
    }

    fn logic(&mut self, ctx: &egui::Context, frame: &mut eframe::Frame) {
        self.app.logic(ctx, frame);
    }

    fn raw_input_hook(&mut self, ctx: &egui::Context, raw_input: &mut egui::RawInput) {
        // Android may end an app in the background at any time: unsaved work goes to the recovery folder on the way out.
        if self.focused && !raw_input.focused {
            photocraft_ui_egui::prefs_ui::autosave_now(&mut self.app);
        }
        self.focused = raw_input.focused;
        // A dialog can cover the key bar, and a held Alt makes its sliders ten times slower with no way to let go.
        let dialog = self.app.dialog_open();
        if dialog && !self.dialog {
            self.app.ui.shell.latched = Default::default();
        }
        self.dialog = dialog;
        self.app.raw_input_hook(ctx, raw_input);
    }

    fn ui(&mut self, ui: &mut egui::Ui, frame: &mut eframe::Frame) {
        self.app.ui(ui, frame);
        let ctx = ui.ctx().clone();
        self.key_bar(&ctx);
        let typing = ctx.text_edit_focused() || self.app.ui.text_edit.is_some();
        if typing != self.typing {
            self.typing = typing;
            (self.keyboard)(typing);
        }
    }
}
