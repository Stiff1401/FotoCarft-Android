//! One open photo, edited with the PhotoCraft engine.
//!
//! The photo that was opened never changes. Each request starts from it and runs PhotoCraft
//! commands for the whole set of [`Edits`]: on a small copy to show the result, on the full-size
//! photo to save it. The copies share pixels until a command writes them, so starting over is cheap.

use photocraft_doc::Document;
use photocraft_engine::{Session, color_cmds::ColorExt};
use photocraft_io::{ExportOptions, ImportOptions};
use serde_json::{Value, json};

use crate::edits::{Crop, Curves, Develop, Edits, Geometry, Levels};

/// Longest side of the picture shown when the controls rest, in pixels.
pub const PREVIEW_SIDE: u32 = 2048;
/// Longest side of the picture shown while a control moves.
pub const DRAFT_SIDE: u32 = 900;

pub type Result<T> = std::result::Result<T, String>;

/// A picture for the screen: sRGB RGBA with premultiplied alpha, rows without padding, as an
/// Android `ARGB_8888` bitmap holds it.
#[derive(Debug, Clone, PartialEq)]
pub struct Picture {
    pub width: u32,
    pub height: u32,
    pub pixels: Vec<u8>,
}

impl Picture {
    /// 256 counts each of red, green and blue.
    pub fn histogram(&self) -> [i32; 768] {
        let mut counts = [0; 768];
        for px in self.pixels.chunks_exact(4) {
            for c in 0..3 {
                counts[c * 256 + usize::from(px[c])] += 1;
            }
        }
        counts
    }
}

/// A smaller copy of the photo, with the last results of the slower steps.
struct Proxy {
    photo: Document,
    /// Its size relative to the original.
    scale: f64,
    placed: Option<(Geometry, Document)>,
    developed: Option<(Develop, Document)>,
}

pub struct Editor {
    original: Document,
    preview: Proxy,
    draft: Proxy,
    warnings: Vec<String>,
}

fn message(e: impl std::fmt::Display) -> String {
    e.to_string()
}

fn session_with(doc: Document) -> Session {
    let mut session = Session::new();
    session.add_document(doc, None);
    session
}

/// `doc` after `steps`; without any, `doc` as it is.
fn edited(doc: &Document, steps: Vec<(&str, Value)>) -> Result<Document> {
    if steps.is_empty() {
        return Ok(doc.clone());
    }
    let mut session = session_with(doc.clone());
    for (command, params) in steps {
        session.execute(command, params).map_err(message)?;
    }
    session.active().map(|st| (*st.doc).clone()).ok_or_else(|| "No photo is open.".to_owned())
}

fn placed(doc: &Document, geometry: &Geometry) -> Result<Document> {
    let mut steps = Vec::new();
    match geometry.turns % 4 {
        1 => steps.push(("image.imageRotation.90cw", json!({}))),
        2 => steps.push(("image.imageRotation.180", json!({}))),
        3 => steps.push(("image.imageRotation.90ccw", json!({}))),
        _ => {}
    }
    if geometry.mirrored {
        steps.push(("image.imageRotation.flipCanvasHorizontal", json!({})));
    }
    if let Some(crop) = geometry.crop {
        let (w, h) = (f64::from(doc.size.width), f64::from(doc.size.height));
        let (w, h) = if geometry.turns % 2 == 1 { (h, w) } else { (w, h) };
        steps.push(("image.crop", crop_params(crop, w, h)?));
    }
    edited(doc, steps)
}

fn crop_params(crop: Crop, w: f64, h: f64) -> Result<Value> {
    let Crop { x, y, width, height, angle } = crop;
    if ![x, y, width, height, angle].iter().all(|v| v.is_finite()) || !(0.0..=1.0).contains(&x) || !(0.0..=1.0).contains(&y) {
        return Err("The crop is not inside the photo.".to_owned());
    }
    let (cw, ch) = ((width * w).round().clamp(1.0, w.hypot(h)), (height * h).round().clamp(1.0, w.hypot(h)));
    let mut left = (x * w - cw / 2.0).round();
    let mut top = (y * h - ch / 2.0).round();
    if angle == 0.0 {
        // Rounding must not reach past the photo's edge.
        left = left.clamp(0.0, (w - cw).max(0.0));
        top = top.clamp(0.0, (h - ch).max(0.0));
    }
    // The engine turns the frame clockwise over the photo; here the photo turns under the frame.
    Ok(json!({"x": left, "y": top, "width": cw, "height": ch, "angle": -angle}))
}

/// `scale` is the size of `doc` relative to the original: what sharpening reaches shrinks with it.
fn developed(doc: &Document, develop: &Develop, scale: f64) -> Result<Document> {
    if develop.is_neutral() {
        return Ok(doc.clone());
    }
    let mut settings = *develop;
    settings.sharpen_radius = (f64::from(develop.sharpen_radius) * scale).clamp(0.5, 3.0) as f32;
    edited(doc, vec![("filter.cameraRaw", serde_json::to_value(settings).map_err(message)?)])
}

/// Levels, curves and brightness as adjustment layers over the photo.
fn toned(doc: &Document, edits: &Edits) -> Result<Document> {
    let mut steps = Vec::new();
    if edits.levels != Levels::default() {
        steps.push(("layer.newAdjustmentLayer.levels", serde_json::to_value(edits.levels).map_err(message)?));
    }
    if edits.curves != Curves::default() {
        let mut params = json!({});
        for (key, points) in [("points", &edits.curves.all), ("red", &edits.curves.red), ("green", &edits.curves.green), ("blue", &edits.curves.blue)] {
            if !points.is_empty() {
                params[key] = json!(points);
            }
        }
        steps.push(("layer.newAdjustmentLayer.curves", params));
    }
    if (edits.brightness, edits.contrast) != (0.0, 0.0) {
        steps.push(("layer.newAdjustmentLayer.brightnessContrast", json!({"brightness": edits.brightness, "contrast": edits.contrast, "legacy": false})));
    }
    edited(doc, steps)
}

fn drawn(doc: Document) -> Result<Picture> {
    let session = session_with(doc);
    let doc = &session.active().ok_or("No photo is open.")?.doc;
    let (width, height) = (doc.size.width, doc.size.height);
    let bounds = photocraft_geom::Rect { x0: 0, y0: 0, x1: width as i32, y1: height as i32 };
    let mut pixels = session.color().canvas_display(doc).map_err(message)?.to_rgba8(&photocraft_compose::render(doc, bounds)).pixels;
    for px in pixels.chunks_exact_mut(4).filter(|px| px[3] != 255) {
        let a = u16::from(px[3]);
        for c in &mut px[..3] {
            *c = ((u16::from(*c) * a + 127) / 255) as u8;
        }
    }
    Ok(Picture { width, height, pixels })
}

impl Proxy {
    fn new(photo: &Document, side: u32) -> Result<Self> {
        let (w, h) = (photo.size.width, photo.size.height);
        let longest = w.max(h);
        if longest <= side {
            return Ok(Self { photo: photo.clone(), scale: 1.0, placed: None, developed: None });
        }
        let scaled = |v: u32| ((u64::from(v) * u64::from(side) / u64::from(longest)) as u32).max(1);
        let small = edited(photo, vec![("image.imageSize", json!({"width": scaled(w), "height": scaled(h), "resample": "bilinear"}))])?;
        Ok(Self { photo: small, scale: f64::from(side) / f64::from(longest), placed: None, developed: None })
    }

    fn draw(&mut self, edits: &Edits) -> Result<Picture> {
        if self.placed.as_ref().is_none_or(|(geometry, _)| *geometry != edits.geometry) {
            self.developed = None;
            self.placed = Some((edits.geometry.clone(), placed(&self.photo, &edits.geometry)?));
        }
        let (_, placed) = self.placed.as_ref().ok_or("No photo is open.")?;
        if self.developed.as_ref().is_none_or(|(develop, _)| *develop != edits.develop) {
            self.developed = Some((edits.develop, developed(placed, &edits.develop, self.scale)?));
        }
        let (_, developed) = self.developed.as_ref().ok_or("No photo is open.")?;
        drawn(toned(developed, edits)?)
    }
}

impl Editor {
    /// Opens a photo from the bytes of its file. `name` is the file's name: its extension tells
    /// apart formats that look alike.
    pub fn open(name: &str, bytes: &[u8]) -> Result<Self> {
        let (imported, damaged) = photocraft_io::import_for_open(name, bytes, &ImportOptions::default()).map_err(message)?;
        let mut warnings = imported.warnings;
        if damaged {
            warnings.push("The file is damaged; some of it could not be read.".to_owned());
        }
        let mut steps = Vec::new();
        // The adjustments work on a photo, so a layered file is opened as the picture it shows.
        if imported.document.layers.len() > 1 || imported.document.layers.iter().any(|l| !matches!(l.content, photocraft_doc::LayerContent::Raster(_))) {
            steps.push(("layer.flattenImage", json!({})));
        }
        // They are defined for RGB.
        if imported.document.mode != photocraft_color::ColorMode::Rgb {
            steps.push(("image.mode.rgb", json!({})));
        }
        let original = edited(&imported.document, steps)?;
        let preview = Proxy::new(&original, PREVIEW_SIDE)?;
        let draft = Proxy::new(&preview.photo, DRAFT_SIDE)?;
        let draft = Proxy { scale: draft.scale * preview.scale, ..draft };
        Ok(Self { original, preview, draft, warnings })
    }

    pub fn size(&self) -> (u32, u32) {
        (self.original.size.width, self.original.size.height)
    }

    pub fn warnings(&self) -> &[String] {
        &self.warnings
    }

    /// The photo with `edits`; `draft` trades detail for speed.
    pub fn draw(&mut self, edits: &Edits, draft: bool) -> Result<Picture> {
        if draft { self.draft.draw(edits) } else { self.preview.draw(edits) }
    }

    /// The full-size photo with `edits`, encoded as the format `extension` names.
    pub fn export(&self, edits: &Edits, extension: &str, jpeg_quality: u8) -> Result<Vec<u8>> {
        let doc = toned(&developed(&placed(&self.original, &edits.geometry)?, &edits.develop, 1.0)?, edits)?;
        let mut options = ExportOptions::default();
        options.encode.jpeg_quality = jpeg_quality.clamp(1, 100);
        photocraft_io::export(&doc, extension, &options).map(|r| r.bytes).map_err(message)
    }
}
