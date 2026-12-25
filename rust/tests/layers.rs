//! Steps on layers, taken as the app sends them.

use fotocarft::edits::{Crop, Develop, Edits, Geometry, Look};
use fotocarft::info::Kind;
use fotocarft::steps::Step;
use fotocarft::{Applied, Editor, Picture};
use photocraft_engine::Session;
use serde_json::{Value, json};

/// A photo with a brush: one colour, and a dark dot at (0.25, 0.5).
fn photo(width: u32, height: u32) -> Vec<u8> {
    let mut s = Session::new();
    s.execute("file.new", json!({"width": width, "height": height, "mode": "rgb", "depth": 8, "background": "white"})).unwrap();
    s.execute("edit.fill", json!({"color": "#6496c8"})).unwrap();
    s.execute("paint.stroke", json!({"points": [[width / 4, height / 2]], "size": height / 10, "hardness": 1.0, "color": "#202020"})).unwrap();
    photocraft_io::export(&s.active().unwrap().doc, "png", &Default::default()).unwrap().bytes
}

const PLAIN: [i32; 3] = [100, 150, 200];

/// An open photo and where the person is with it.
struct App {
    e: Editor,
    edits: Edits,
    layer: u64,
}

impl App {
    fn new() -> Self {
        let e = Editor::open("a.png", &photo(1200, 800)).unwrap();
        let layer = e.first_layer().unwrap();
        Self { e, edits: Edits::default(), layer }
    }

    fn step(&self, action: Value) -> Step {
        serde_json::from_value(json!({"layer": self.layer, "action": action})).unwrap()
    }

    fn act(&mut self, action: Value) -> Applied {
        let step = self.step(action);
        let done = self.e.apply(&self.edits, &step, &[0]).unwrap();
        self.edits.geometry = Geometry::default();
        self.edits.revision = done.revision;
        self.layer = done.layer;
        for (from, to) in &done.copied {
            if let Some(look) = self.edits.looks.get(from).cloned() {
                self.edits.looks.insert(*to, look);
            }
        }
        self.edits.looks.retain(|id, _| !done.baked.contains(id));
        done
    }

    fn shown(&mut self) -> Picture {
        self.e.draw(&self.edits, false).unwrap()
    }

    fn at(&mut self, x: f64, y: f64) -> [i32; 3] {
        colour(&self.shown(), x, y)
    }

    fn names(&self) -> Vec<String> {
        self.e.info(self.edits.revision).unwrap().layers.into_iter().map(|l| l.name).collect()
    }

    /// Selects a rectangle.
    fn select(&mut self, from: [f64; 2], to: [f64; 2]) {
        self.act(json!({"do": "select", "shape": "rect", "points": [from, to], "mode": "replace"}));
    }
}

fn colour(p: &Picture, x: f64, y: f64) -> [i32; 3] {
    let (px, py) = ((f64::from(p.width) * x) as usize, (f64::from(p.height) * y) as usize);
    let i = (py * p.width as usize + px) * 4;
    [0, 1, 2].map(|c| i32::from(p.pixels[i + c]))
}

fn near(a: [i32; 3], b: [i32; 3]) -> bool {
    a.iter().zip(b).all(|(a, b)| (a - b).abs() <= 8)
}

fn stroke(tool: &str, points: Value, extra: Value) -> Value {
    let mut action = json!({"do": "stroke", "tool": tool, "points": points, "size": 0.1, "hardness": 0.8, "opacity": 1.0});
    action.as_object_mut().unwrap().extend(extra.as_object().unwrap().clone());
    action
}

#[test]
fn healing_removing_and_cloning_hide_a_spot_and_can_be_undone() {
    let mut app = App::new();
    assert!(app.at(0.25, 0.5)[2] < 60);
    for (tool, extra) in [("heal", json!({})), ("remove", json!({})), ("clone", json!({"source": [0.7, 0.5]}))] {
        app.edits.revision = 0;
        app.act(stroke(tool, json!([[0.25, 0.5]]), extra));
        assert!(near(app.at(0.25, 0.5), PLAIN), "{tool}: {:?}", app.at(0.25, 0.5));
        assert_eq!(app.names().len(), 1);
    }
    app.edits.revision = 0;
    assert!(app.at(0.25, 0.5)[2] < 60);
}

#[test]
fn retouching_works_under_a_look_and_a_crop() {
    let mut app = App::new();
    app.edits.looks.insert(app.layer, Look { develop: Develop { exposure: -1.0, ..Default::default() }, ..Default::default() });
    app.edits.geometry = Geometry { crop: Some(Crop { x: 0.25, y: 0.5, width: 0.4, height: 0.4, angle: 0.0 }), ..Default::default() };
    let darker = app.at(0.9, 0.9);
    assert!(darker[2] < PLAIN[2] - 20);
    app.act(stroke("heal", json!([[0.5, 0.5]]), json!({"size": 0.3})));
    assert_eq!(app.e.size(app.edits.revision).unwrap(), (480, 320));
    assert!(near(app.at(0.5, 0.5), darker), "{:?} {darker:?}", app.at(0.5, 0.5));
}

#[test]
fn paint_goes_on_a_layer_and_the_eraser_takes_it_away() {
    let mut app = App::new();
    app.act(json!({"do": "addLayer"}));
    app.act(stroke("paint", json!([[0.6, 0.5], [0.8, 0.5]]), json!({"color": "#ff0000"})));
    assert!(near(app.at(0.7, 0.5), [255, 0, 0]));
    app.act(stroke("erase", json!([[0.7, 0.5]]), json!({})));
    assert!(near(app.at(0.7, 0.5), PLAIN));
    assert!(near(app.at(0.61, 0.5), [255, 0, 0]));
}

#[test]
fn a_mask_hides_shows_inverts_and_goes() {
    let mut app = App::new();
    app.act(json!({"do": "fill", "color": "#ff0000"}));
    app.act(stroke("hide", json!([[0.6, 0.5]]), json!({})));
    assert!(near(app.at(0.6, 0.5), PLAIN) && near(app.at(0.1, 0.1), [255, 0, 0]));
    let mask = app.e.coverage(app.edits.revision, Some(app.layer)).unwrap().unwrap();
    assert_eq!(mask.values[(mask.width * (mask.height / 2)) as usize + mask.width as usize * 6 / 10], 0);
    app.act(json!({"do": "invertMask"}));
    assert!(near(app.at(0.6, 0.5), [255, 0, 0]) && near(app.at(0.1, 0.1), PLAIN));
    app.act(stroke("show", json!([[0.1, 0.1]]), json!({})));
    assert!(near(app.at(0.1, 0.1), [255, 0, 0]));
    app.act(json!({"do": "deleteMask"}));
    assert!(near(app.at(0.9, 0.9), [255, 0, 0]));
}

#[test]
fn a_look_can_be_limited_to_a_selection() {
    let mut app = App::new();
    app.select([0.5, 0.0], [1.0, 1.0]);
    assert!(app.e.info(app.edits.revision).unwrap().selection);
    app.act(json!({"do": "editSelection"}));
    assert!(near(app.at(0.75, 0.5), PLAIN));
    app.edits.looks.insert(app.layer, Look { brightness: 60.0, ..Default::default() });
    assert!(app.at(0.75, 0.5)[0] > PLAIN[0] + 15);
    assert!(near(app.at(0.4, 0.5), PLAIN));
    // Merged, it looks the same, and the look is not applied twice.
    let before = app.at(0.75, 0.5);
    let done = app.act(json!({"do": "mergeDown"}));
    assert_eq!(done.baked.len(), 2);
    assert_eq!(app.names().len(), 1);
    assert!(near(app.at(0.75, 0.5), before) && near(app.at(0.4, 0.5), PLAIN));
}

#[test]
fn every_way_to_select_covers_what_it_should() {
    let mut app = App::new();
    let covered = |app: &App, x: f64, y: f64| {
        let c = app.e.coverage(app.edits.revision, None).unwrap()?;
        Some(c.values[(f64::from(c.height) * y) as usize * c.width as usize + (f64::from(c.width) * x) as usize] > 127)
    };
    for (shape, points) in [
        ("rect", json!([[0.1, 0.3], [0.4, 0.7]])),
        ("ellipse", json!([[0.1, 0.3], [0.4, 0.7]])),
        ("lasso", json!([[0.1, 0.3], [0.4, 0.3], [0.4, 0.7], [0.1, 0.7]])),
        ("quick", json!([[0.25, 0.5]])),
        ("wand", json!([[0.25, 0.5]])),
        ("subject", json!([])),
    ] {
        app.edits.revision = 0;
        app.act(json!({"do": "select", "shape": shape, "points": points, "size": 0.02, "tolerance": 0.1, "mode": "add"}));
        assert_eq!((covered(&app, 0.25, 0.5), covered(&app, 0.8, 0.5)), (Some(true), Some(false)), "{shape}");
        app.act(json!({"do": "invertSelection"}));
        assert_eq!((covered(&app, 0.25, 0.5), covered(&app, 0.8, 0.5)), (Some(false), Some(true)), "{shape}");
    }
    app.act(json!({"do": "feather", "radius": 0.01}));
    app.act(json!({"do": "deselect"}));
    assert_eq!(covered(&app, 0.5, 0.5), None);
    // Plain blue is taken for sky.
    app.act(json!({"do": "select", "shape": "sky", "mode": "replace"}));
    assert_eq!(covered(&app, 0.8, 0.1), Some(true));
}

#[test]
fn what_is_selected_can_be_cleared_copied_and_filled_from_around() {
    let mut app = App::new();
    app.select([0.15, 0.4], [0.35, 0.6]);
    let (selected, photo) = (app.edits.revision, app.layer);
    app.act(json!({"do": "fillFromAround"}));
    assert!(near(app.at(0.25, 0.5), PLAIN), "{:?}", app.at(0.25, 0.5));

    app.edits.revision = selected;
    app.act(json!({"do": "clear"}));
    assert_eq!(app.shown().pixels[(app.shown().width as usize * 400 + 300) * 4 + 3], 0);

    (app.edits.revision, app.layer) = (selected, photo);
    app.act(json!({"do": "copySelection"}));
    app.act(json!({"do": "transform", "dx": 0.5, "dy": 0.0, "scale": 1.0, "angle": 0.0}));
    assert!(app.at(0.75, 0.5)[2] < 60 && app.at(0.25, 0.5)[2] < 60);
}

#[test]
fn layers_are_ordered_copied_hidden_and_deleted() {
    let mut app = App::new();
    let photo = app.layer;
    app.act(json!({"do": "fill", "color": "#ff0000"}));
    let red = app.layer;
    app.act(json!({"do": "set", "opacity": 0.5}));
    assert!(near(app.at(0.8, 0.5), [178, 75, 100]));
    app.act(json!({"do": "set", "opacity": 1.0, "blend": "Multiply"}));
    assert!(near(app.at(0.8, 0.5), [100, 0, 0]));
    app.act(json!({"do": "set", "visible": false}));
    assert!(near(app.at(0.8, 0.5), PLAIN));
    app.act(json!({"do": "set", "visible": true, "blend": "Normal"}));
    let copy = app.act(json!({"do": "duplicate"})).copied;
    assert_eq!(copy, [(red, app.layer)]);
    app.act(json!({"do": "delete"}));
    app.layer = photo;
    app.act(json!({"do": "duplicate"}));
    app.act(json!({"do": "raise"}));
    assert!(near(app.at(0.8, 0.5), PLAIN));
    app.act(json!({"do": "lower"}));
    assert!(near(app.at(0.8, 0.5), [255, 0, 0]));
    assert_eq!(app.names().len(), 3);
}

#[test]
fn a_placed_picture_is_moved_scaled_and_turned() {
    let mut app = App::new();
    let mut s = Session::new();
    s.execute("file.new", json!({"width": 300, "height": 300, "mode": "rgb", "depth": 8, "background": "white"})).unwrap();
    let path = std::env::temp_dir().join(format!("fotocarft-{}.png", std::process::id()));
    std::fs::write(&path, photocraft_io::export(&s.active().unwrap().doc, "png", &Default::default()).unwrap().bytes).unwrap();
    app.act(json!({"do": "addPicture", "path": path}));
    std::fs::remove_file(&path).unwrap();
    assert!(near(app.at(0.5, 0.5), [255; 3]) && near(app.at(0.9, 0.5), PLAIN));

    // Shown while it moves, on a small copy, then done: the same picture.
    let action = json!({"do": "transform", "dx": 0.25, "dy": 0.0, "scale": 2.0, "angle": 45.0});
    app.edits.pending = Some(app.step(action.clone()));
    let pending = app.shown();
    app.edits.pending = None;
    app.act(action);
    let done = app.shown();
    // A square of 600 pixels on its corner, around (900, 400).
    for (x, y, white) in [(0.75, 0.5, true), (0.45, 0.5, true), (0.75, 0.05, true), (0.45, 0.05, false)] {
        let expected = if white { [255; 3] } else { PLAIN };
        assert!(near(colour(&pending, x, y), expected) && near(colour(&done, x, y), expected), "{x} {y}");
    }
    let [left, _, right, _] = app.e.bounds(app.edits.revision, app.layer).unwrap().unwrap();
    assert!(left > 0.3 && left < 0.45 && right > 0.95);
}

#[test]
fn text_is_added_changed_and_kept_in_a_psd() {
    let mut app = App::new();
    app.act(json!({"do": "addText", "text": "Hallo", "x": 0.5, "y": 0.5, "size": 0.2, "color": "#ff0000", "font": "Inter", "align": "center"}));
    let info = app.e.info(app.edits.revision).unwrap();
    let text = info.layers[0].text.as_ref().unwrap();
    assert_eq!((info.layers[0].kind, text.text.as_str(), text.style.color.as_str(), text.style.align.as_str()), (Kind::Text, "Hallo", "#ff0000", "center"));
    assert!((text.style.size - 0.2).abs() < 0.01, "{}", text.style.size);
    let red = |p: &Picture| p.pixels.chunks(4).filter(|px| px[0] > 200 && px[2] < 60).count();
    assert!(red(&app.shown()) > 1000);
    app.act(json!({"do": "editText", "text": "Hallo Welt", "size": 0.1, "color": "#00ff00", "font": "JetBrains Mono", "align": "left"}));
    assert_eq!(red(&app.shown()), 0);

    app.act(json!({"do": "addMask"}));
    let psd = app.e.export(&app.edits, "psd", 95).unwrap();
    let mut again = Editor::open("b.psd", &psd).unwrap();
    let layers = again.info(0).unwrap().layers;
    assert_eq!(layers.iter().map(|l| l.kind).collect::<Vec<_>>(), [Kind::Text, Kind::Pixels]);
    assert_eq!(layers[0].text.as_ref().unwrap().text, "Hallo Welt");
    assert!(layers[0].mask);
    let (a, b) = (app.shown(), again.draw(&Edits::default(), false).unwrap());
    assert!(near(colour(&a, 0.8, 0.8), colour(&b, 0.8, 0.8)));
    assert!(near(colour(&a, 0.52, 0.47), colour(&b, 0.52, 0.47)));
}

#[test]
fn red_eyes_lose_their_red() {
    let mut app = App::new();
    app.act(stroke("paint", json!([[0.6, 0.5]]), json!({"color": "#e01010", "size": 0.03})));
    app.act(stroke("redEye", json!([[0.6, 0.5]]), json!({})));
    let [r, g, b] = app.at(0.6, 0.5);
    assert!(r < 120 && (r - g).abs() < 40 && (r - b).abs() < 40, "{r} {g} {b}");
}

#[test]
fn states_no_longer_needed_are_forgotten() {
    let mut app = App::new();
    let photo = app.layer;
    app.act(json!({"do": "addLayer"}));
    let first = app.edits.revision;
    app.act(json!({"do": "addLayer"}));
    app.act(json!({"do": "addLayer"}));
    assert!(app.e.info(first).is_err() && app.e.info(0).is_ok());
    // Undone and changed again, a number is not used twice.
    let last = app.edits.revision;
    (app.edits.revision, app.layer) = (0, photo);
    assert!(app.act(json!({"do": "duplicate"})).revision > last);
}

#[test]
fn thumbnails_show_a_layer_alone() {
    let mut app = App::new();
    let photo = app.layer;
    app.act(json!({"do": "fill", "color": "#ff0000"}));
    let small = app.e.thumbnail(app.edits.revision, photo, 96).unwrap();
    assert_eq!((small.width, small.height), (96, 64));
    assert!(near(colour(&small, 0.8, 0.5), PLAIN));
}
