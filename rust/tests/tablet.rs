//! The real interface, driven the way the tablet drives it: with pen and finger readings on the canvas.
#![cfg(target_os = "linux")]

use std::cell::RefCell;
use std::path::PathBuf;
use std::rc::Rc;
use std::sync::Arc;

use eframe::egui;
use egui_kittest::Harness;
use egui_kittest::kittest::Queryable as _;
use fotocraft::input::{Input, Phase, Reading, Tool as Touch};
use fotocraft::shell::{self, Dirs, Shell};
use photocraft_ui_egui::Tool;
use serde_json::{Value, json};

type Inputs = Rc<RefCell<(Vec<Input>, u64)>>;

struct Tablet {
    h: Harness<'static, Shell>,
    inputs: Inputs,
    dir: PathBuf,
}

impl Drop for Tablet {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.dir);
    }
}

const SIZE: egui::Vec2 = egui::vec2(1480.0, 924.0);

impl Tablet {
    /// The app as on its first start, with a grey photo that has one dark spot at (150, 100).
    fn new(name: &str) -> Self {
        let dir = std::env::temp_dir().join(format!("fotocraft-{name}-{}", std::process::id()));
        let dirs = Dirs { config: dir.join("config"), recovery: dir.join("recovery") };
        std::fs::create_dir_all(&dirs.config).unwrap();
        std::fs::create_dir_all(&dirs.recovery).unwrap();
        let inputs = Inputs::default();
        let queue = inputs.clone();
        let h = Harness::builder().with_size(SIZE).with_max_steps(64).wgpu().build_eframe(move |cc| {
            let services = shell::services(&dirs, &cc.egui_ctx, Arc::new(|_| {}));
            let mut app = shell::app(&cc.egui_ctx, &dirs, services, craft::ui::shell::embed::listed_monitors(cc));
            shell::connect_input(&mut app, move || {
                let mut queue = queue.borrow_mut();
                (std::mem::take(&mut queue.0), queue.1)
            });
            if let Some(state) = cc.wgpu_render_state.clone() {
                app.set_wgpu(state);
            }
            Shell::new(app, |_| {})
        });
        let mut tablet = Self { h, inputs, dir };
        tablet.run("file.new", json!({"width": 300, "height": 200, "background": "white"}));
        tablet.run("edit.fill", json!({"contents": "color", "color": "#808080"}));
        tablet.run("paint.stroke", json!({"points": [[150, 100], [151, 100]], "color": "#101010", "brush": {"size": 14, "hardness": 1.0}}));
        tablet.h.state_mut().app.sync_views();
        tablet.frames(4);
        tablet
    }

    fn run(&mut self, command: &str, params: Value) -> Value {
        self.h.state_mut().app.session.execute(command, params).unwrap_or_else(|e| panic!("{command}: {e}"))
    }

    fn frames(&mut self, count: usize) {
        for _ in 0..count {
            self.inputs.borrow_mut().1 += 16;
            self.h.run_steps(1);
        }
    }

    /// Lets background work of a stroke finish.
    fn settle(&mut self) {
        for _ in 0..200 {
            self.frames(1);
            if self.h.state().app.session.jobs().is_empty() {
                break;
            }
            std::thread::sleep(std::time::Duration::from_millis(20));
        }
        self.frames(3);
    }

    fn tool(&mut self, tool: Tool, size: f64) {
        self.h.state_mut().app.ui.tool = tool;
        self.frames(2);
        self.run("tools.setBrush", json!({"brush": {"size": size, "hardness": 1.0}}));
        let view = &mut self.h.state_mut().app.ui.views[0];
        view.zoom = 1.0;
        view.center = [150.0, 100.0];
        view.clear_pending();
        self.frames(2);
    }

    /// Where a point of the photo is on the screen.
    fn at(&self, x: f32, y: f32) -> egui::Pos2 {
        self.h.state().app.last_canvas_rect.center() + egui::vec2(x - 150.0, y - 100.0)
    }

    fn touch(&mut self, tool: Touch, phase: Phase, id: i32, at: egui::Pos2) {
        let time = self.inputs.borrow().1;
        let at = at * self.h.ctx.pixels_per_point();
        let reading = Reading { tool, phase, id, x: at.x, y: at.y, pressure: 1.0, tilt: 0.0, orientation: 0.0, secondary: false, middle: false, time };
        self.inputs.borrow_mut().0.push(Input::Pointer(reading));
        self.frames(1);
    }

    /// One stroke through points of the photo.
    fn stroke(&mut self, tool: Touch, points: &[[f32; 2]]) {
        let points: Vec<egui::Pos2> = points.iter().map(|p| self.at(p[0], p[1])).collect();
        if tool == Touch::Pen {
            self.touch(tool, Phase::Hover, 0, points[0]);
        }
        self.touch(tool, Phase::Down, 0, points[0]);
        for pair in points.windows(2) {
            for step in 1..=8 {
                self.touch(tool, Phase::Move, 0, pair[0].lerp(pair[1], step as f32 / 8.0));
            }
        }
        self.touch(tool, Phase::Up, 0, *points.last().unwrap());
        self.settle();
    }

    /// Red of the finished picture, 0 to 1.
    fn grey(&mut self, x: i32, y: i32) -> f64 {
        self.run("document.pixel", json!({"x": x, "y": y}))[0].as_f64().unwrap()
    }

    /// The opacity the active layer itself has there.
    fn painted(&self, x: i32, y: i32) -> f32 {
        let st = self.h.state().app.session.active().unwrap();
        let surface = st.doc.layer(st.active_layer.unwrap()).unwrap().surface().unwrap();
        let area = photocraft_geom::Rect::new(x, y, x + 1, y + 1);
        *surface.read_region(area).last().unwrap()
    }

    fn hide_active(&mut self, visible: bool) {
        self.run("layer.setProps", json!({"visible": visible}));
    }
}

const GREY: f64 = 128.0 / 255.0;

fn near(a: f64, b: f64, by: f64) -> bool {
    (a - b).abs() <= by
}

#[test]
fn the_spot_healing_brush_repairs_on_an_empty_layer() {
    let mut t = Tablet::new("spot");
    assert!(t.grey(150, 100) < 0.2, "the photo has a dark spot");
    t.run("layer.new.layer", json!({}));
    t.tool(Tool::SpotHealing, 30.0);
    t.stroke(Touch::Pen, &[[146.0, 100.0], [155.0, 100.0]]);
    assert!(near(t.grey(150, 100), GREY, 0.06), "repaired: {}", t.grey(150, 100));
    assert!(t.painted(150, 100) > 0.9, "the repair is on the new layer");
    t.hide_active(false);
    assert!(t.grey(150, 100) < 0.2, "the photo below is unchanged");
}

#[test]
fn the_remove_tool_repairs_on_an_empty_layer() {
    let mut t = Tablet::new("remove");
    t.run("layer.new.layer", json!({}));
    t.tool(Tool::Remove, 30.0);
    t.stroke(Touch::Pen, &[[146.0, 100.0], [155.0, 100.0]]);
    assert!(near(t.grey(150, 100), GREY, 0.06), "repaired: {}", t.grey(150, 100));
    t.hide_active(false);
    assert!(t.grey(150, 100) < 0.2, "the photo below is unchanged");
}

#[test]
fn the_clone_stamp_copies_onto_an_empty_layer() {
    let mut t = Tablet::new("clone");
    t.run("layer.new.layer", json!({}));
    t.tool(Tool::CloneStamp, 30.0);
    // Alt on the key bar, a tap on the source, Alt off again.
    t.h.state_mut().app.ui.shell.latched.alt = true;
    t.frames(2);
    t.stroke(Touch::Pen, &[[60.0, 60.0]]);
    t.h.state_mut().app.ui.shell.latched.alt = false;
    t.frames(2);
    t.stroke(Touch::Pen, &[[146.0, 100.0], [155.0, 100.0]]);
    assert!(near(t.grey(150, 100), GREY, 0.03), "covered: {}", t.grey(150, 100));
    t.hide_active(false);
    assert!(t.grey(150, 100) < 0.2, "the photo below is unchanged");
}

/// Dodge & Burn: white and black with little opacity on an empty layer in Soft Light.
fn dodge_and_burn(tool: Touch, name: &str) {
    let mut t = Tablet::new(name);
    t.run("layer.new.layer", json!({}));
    t.run("layer.setProps", json!({"blend": "softLight"}));
    t.tool(Tool::Brush, 24.0);
    t.run("tools.setBrush", json!({"brush": {"size": 24, "hardness": 1.0, "opacity": 0.3}}));
    t.run("tools.setColors", json!({"foreground": [1.0, 1.0, 1.0, 1.0]}));
    t.stroke(tool, &[[40.0, 40.0], [120.0, 40.0]]);
    t.run("tools.setColors", json!({"foreground": [0.0, 0.0, 0.0, 1.0]}));
    t.stroke(tool, &[[40.0, 160.0], [120.0, 160.0]]);
    let (dodged, burned) = (t.grey(80, 40), t.grey(80, 160));
    assert!(dodged > GREY + 0.03 && dodged < 0.8, "brighter, not white: {dodged}");
    assert!(burned < GREY - 0.03 && burned > 0.2, "darker, not black: {burned}");
    assert!(near(t.grey(250, 40), GREY, 0.01), "the rest is unchanged");
    t.hide_active(false);
    assert!(near(t.grey(80, 40), GREY, 0.01) && near(t.grey(80, 160), GREY, 0.01), "the photo below is unchanged");
}

#[test]
fn dodge_and_burn_on_an_empty_soft_light_layer_with_the_pen() {
    dodge_and_burn(Touch::Pen, "db-pen");
}

#[test]
fn dodge_and_burn_on_an_empty_soft_light_layer_with_a_finger() {
    dodge_and_burn(Touch::Finger, "db-finger");
}

#[test]
fn two_fingers_zoom_and_do_not_paint() {
    let mut t = Tablet::new("pinch");
    t.run("layer.new.layer", json!({}));
    t.tool(Tool::Brush, 24.0);
    let (a, b) = (t.at(100.0, 100.0), t.at(200.0, 100.0));
    t.touch(Touch::Finger, Phase::Down, 0, a);
    t.touch(Touch::Finger, Phase::Down, 1, b);
    for step in 1..=12 {
        let by = egui::vec2(step as f32 * 8.0, 0.0);
        t.touch(Touch::Finger, Phase::Move, 0, a - by);
        t.touch(Touch::Finger, Phase::Move, 1, b + by);
    }
    t.touch(Touch::Finger, Phase::Up, 0, a);
    t.touch(Touch::Finger, Phase::Up, 1, b);
    t.settle();
    assert!(t.h.state().app.ui.views[0].zoom > 1.8, "zoomed: {}", t.h.state().app.ui.views[0].zoom);
    assert!(t.painted(100, 100) == 0.0 && t.painted(200, 100) == 0.0, "nothing painted");
}

#[test]
fn a_photo_opens_and_saves() {
    let mut t = Tablet::new("files");
    let path = t.dir.join("Bild.png").to_string_lossy().into_owned();
    let ctx = t.h.ctx.clone();
    photocraft_ui_egui::menus::invoke(&mut t.h.state_mut().app, &ctx, "file.saveAs", json!({"path": path})).unwrap();
    t.settle();
    assert!(std::fs::metadata(&path).unwrap().len() > 100);
    let before = t.h.state().app.session.documents().len();
    let copy = t.dir.join("Kopie.png");
    std::fs::copy(&path, &copy).unwrap();
    t.h.state_mut().app.open_paths(&[copy.to_string_lossy().into_owned()]);
    t.settle();
    assert_eq!(t.h.state().app.session.documents().len(), before + 1);
    assert!(near(t.grey(20, 20), GREY, 0.01));
}

/// Writes pictures of the whole window for a look at the layout: `FOTOCRAFT_SHOTS=<folder>`.
#[test]
fn the_window_looks_like_photocraft() {
    let mut t = Tablet::new("look");
    t.frames(20);
    assert_eq!(photocraft_ui_egui::i18n::t("Layers"), "Ebenen", "the interface is German");
    if let Some(folder) = std::env::var_os("FOTOCRAFT_SHOTS") {
        let folder = PathBuf::from(folder);
        t.h.render().unwrap().save(folder.join("fenster.png")).unwrap();
    }
}

#[test]
fn the_key_bar_moves_and_works() {
    let mut t = Tablet::new("keys");
    // On its grip, 15 points in from the left, and then on Undo.
    let grip = egui::pos2(82.0 + 15.0, SIZE.y - 77.0);
    let undo = grip + egui::vec2(222.0, 0.0);
    assert!(t.grey(150, 100) < 0.2);
    for phase in [Phase::Hover, Phase::Down, Phase::Up] {
        t.touch(Touch::Pen, phase, 0, undo);
    }
    t.settle();
    assert!(near(t.grey(150, 100), GREY, 0.01), "the spot is undone");
    t.touch(Touch::Pen, Phase::Hover, 0, grip);
    t.touch(Touch::Pen, Phase::Down, 0, grip);
    for step in 1..=10 {
        t.touch(Touch::Pen, Phase::Move, 0, grip + egui::vec2(20.0, -20.0) * step as f32);
    }
    t.touch(Touch::Pen, Phase::Up, 0, grip + egui::vec2(200.0, -200.0));
    let shift = grip + egui::vec2(240.0, -200.0);
    for phase in [Phase::Hover, Phase::Down, Phase::Up] {
        t.touch(Touch::Pen, phase, 0, shift);
    }
    t.frames(2);
    assert!(t.h.state().app.ui.shell.latched.shift, "Shift is held on the moved bar");
}

/// What RAW Develop tells about itself while its window is open.
fn raw_state(t: &mut Tablet) -> Value {
    let ctx = t.h.ctx.clone();
    photocraft_ui_egui::menus::invoke(&mut t.h.state_mut().app, &ctx, "filter.cameraRaw", json!({"ui": {}})).unwrap()
}

/// Drags Contrast from its middle to its right end over a photo of `w` x `h`, one reading every 8 ms as the tablet
/// reports them, and returns how long the frames took, in milliseconds, longest last.
fn drag_contrast(tool: Touch, name: &str, w: u32, h: u32) -> Vec<f64> {
    let mut t = Tablet::new(name);
    t.run("file.new", json!({"width": w, "height": h, "depth": 16, "background": "white"}));
    t.run("filter.render.clouds", json!({}));
    t.h.state_mut().app.sync_views();
    // A key left held on the key bar, which the window covers, must not slow the sliders down.
    t.h.state_mut().app.ui.shell.latched.alt = true;
    t.frames(4);
    // As on the tablet: fine pixels, and a graphics processor that takes large textures.
    t.h.set_pixels_per_point(2.0);
    t.h.input_mut().max_texture_side = Some(8192);
    let ctx = t.h.ctx.clone();
    photocraft_ui_egui::menus::invoke(&mut t.h.state_mut().app, &ctx, "filter.cameraRaw", json!({})).unwrap();
    t.settle();
    let track = t.h.get_by(|n| n.role() == egui::accesskit::Role::Slider && n.label().is_some_and(|l| l == "Kontrast")).rect();
    let (from, to) = (track.center(), track.right_center() - egui::vec2(track.height() / 2.0, 0.0));
    if tool == Touch::Pen {
        t.touch(tool, Phase::Hover, 0, from);
    }
    t.touch(tool, Phase::Down, 0, from);
    let start = std::time::Instant::now();
    let (mut sent, mut times, mut last) = (0, Vec::new(), 0.0);
    while sent < 100 {
        // Everything the pen did since the last frame comes with the next one.
        let due = (start.elapsed().as_millis() / 8).min(100) as i32;
        if due == sent {
            std::thread::sleep(std::time::Duration::from_millis(1));
            continue;
        }
        let time = t.inputs.borrow().1;
        for step in sent + 1..=due {
            let at = from.lerp(to, step as f32 / 100.0) * t.h.ctx.pixels_per_point();
            let reading =
                Reading { tool, phase: Phase::Move, id: 0, x: at.x, y: at.y, pressure: 1.0, tilt: 0.0, orientation: 0.0, secondary: false, middle: false, time };
            t.inputs.borrow_mut().0.push(Input::Pointer(reading));
        }
        sent = due;
        let frame = std::time::Instant::now();
        t.frames(1);
        times.push(frame.elapsed().as_secs_f64() * 1000.0);
        last = raw_state(&mut t)["params"]["contrast"].as_f64().unwrap_or(0.0);
        // A finger first moves a little before it drags: until then it can still become a gesture of two fingers.
        assert!((last - f64::from(sent)).abs() <= 3.0 || (tool == Touch::Finger && sent < 12), "the pen is at {sent}, the slider at {last}");
    }
    t.touch(tool, Phase::Up, 0, to);
    assert!(last >= 97.0, "at the end: {last}");
    // Once the pen has let go, the picture gets the photo's own pixels.
    let mut sharp = false;
    for _ in 0..500 {
        t.frames(1);
        let shown = raw_state(&mut t);
        assert_eq!(shown["detailError"], Value::Null);
        sharp = shown["previewApproximate"] == json!(false);
        if sharp {
            break;
        }
        std::thread::sleep(std::time::Duration::from_millis(20));
    }
    assert!(sharp, "the full-resolution preview comes");
    times.sort_by(f64::total_cmp);
    times
}

#[test]
fn raw_sliders_follow_the_pen() {
    drag_contrast(Touch::Pen, "raw-pen", 1200, 800);
}

#[test]
fn raw_sliders_follow_a_finger() {
    drag_contrast(Touch::Finger, "raw-finger", 1200, 800);
}

/// `cargo test --test tablet -- --ignored --nocapture`.
#[test]
#[ignore = "takes some minutes and a few GB of memory"]
fn raw_sliders_follow_the_pen_on_42_megapixels() {
    let times = drag_contrast(Touch::Pen, "raw-large", 7952, 5304);
    println!("{} frames, half within {:.0} ms, longest {:.0} ms", times.len(), times[times.len() / 2], times[times.len() - 1]);
}
