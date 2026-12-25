//! One open photo, edited with the PhotoCraft engine.
//!
//! Two kinds of change exist. A [`Step`] (a brush stroke, a new layer, a selection) makes a new
//! revision of the full-size layers, and earlier revisions stay for undoing. Everything else in
//! [`Edits`] (the crop, light and colour) is applied afresh with each request: to a small copy to
//! show the result, to the full-size layers to save it. Copies share pixels until a command writes
//! them, so revisions and starting over are cheap.

use std::collections::BTreeMap;

use photocraft_doc::{Document, Layer, LayerContent, LayerId};
use photocraft_engine::{Session, color_cmds::ColorExt};
use photocraft_io::{ExportOptions, ImportOptions};
use serde_json::{Value, json};

use crate::edits::{Crop, Curves, Edits, Geometry, Levels, Look};
use crate::steps::{self, Step};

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
    /// Its longest side at most.
    side: u32,
    /// Layers at their former and at the proxy's size.
    scaled: Vec<(Layer, Layer)>,
    placed: Option<(Geometry, Document, Document)>,
    /// By layer: what it was, its look, and the result.
    looked: BTreeMap<LayerId, (Layer, Look, Layer)>,
}

/// What a [`Step`] led to.
#[derive(Debug, Clone, PartialEq)]
pub struct Applied {
    pub revision: u32,
    /// The layer to go on with.
    pub layer: u64,
    /// Layers that need the look of another: `(from, to)`.
    pub copied: Vec<(u64, u64)>,
    /// Layers whose look is part of their pixels now.
    pub baked: Vec<u64>,
}

pub struct Editor {
    revisions: BTreeMap<u32, Document>,
    preview: Proxy,
    draft: Proxy,
    warnings: Vec<String>,
}

pub(crate) fn message(e: impl std::fmt::Display) -> String {
    e.to_string()
}

pub(crate) fn session_with(doc: Document) -> Session {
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

/// Camera Raw settings for `look`, or none. `scale` is the size of the document relative to the
/// original: what sharpening reaches shrinks with it.
fn develop_step(look: &Look, scale: f64) -> Result<Option<(&'static str, Value)>> {
    if look.develop.is_neutral() {
        return Ok(None);
    }
    let mut settings = look.develop;
    settings.sharpen_radius = (f64::from(settings.sharpen_radius) * scale).clamp(0.5, 3.0) as f32;
    Ok(Some(("filter.cameraRaw", serde_json::to_value(settings).map_err(message)?)))
}

/// The names and values of the adjustments for `look`'s levels, curves and brightness.
fn tone_steps(look: &Look) -> Result<Vec<(&'static str, Value)>> {
    let mut steps = Vec::new();
    if look.levels != Levels::default() {
        steps.push(("levels", serde_json::to_value(look.levels).map_err(message)?));
    }
    if look.curves != Curves::default() {
        let mut params = json!({});
        for (key, points) in [("points", &look.curves.all), ("red", &look.curves.red), ("green", &look.curves.green), ("blue", &look.curves.blue)] {
            if !points.is_empty() {
                params[key] = json!(points);
            }
        }
        steps.push(("curves", params));
    }
    if (look.brightness, look.contrast) != (0.0, 0.0) {
        steps.push(("brightnessContrast", json!({"brightness": look.brightness, "contrast": look.contrast, "legacy": false})));
    }
    Ok(steps)
}

/// `layer` of `doc` with `look` in its pixels.
fn with_look(doc: &Document, layer: &Layer, look: &Look, scale: f64) -> Result<Layer> {
    // Alone, without its mask: the look belongs to the layer, not to what shows through it.
    let mut bare = layer.clone();
    bare.mask = None;
    bare.vector_mask = None;
    bare.clipped = false;
    bare.visible = true;
    bare.locks = Default::default();
    let mut alone = doc.clone();
    alone.selection = None;
    alone.layers = vec![bare].into();
    let mut session = session_with(alone);
    session.execute("layer.select", json!({"layer": layer.id.0})).map_err(message)?;
    if let Some((command, params)) = develop_step(look, scale)? {
        session.execute(command, params).map_err(message)?;
    }
    for (name, params) in tone_steps(look)? {
        session.execute(&format!("image.adjustments.{name}"), params).map_err(message)?;
    }
    let done = session.active().and_then(|st| st.doc.layer(layer.id).cloned()).ok_or("The layer is gone.")?;
    Ok(Layer { content: done.content, ..layer.clone() })
}

/// `doc` with the looks of its pixel layers, reusing from `known` what has not changed.
fn with_looks(doc: &Document, looks: &BTreeMap<u64, Look>, scale: f64, known: &mut BTreeMap<LayerId, (Layer, Look, Layer)>) -> Result<Document> {
    let mut out = doc.clone();
    let mut now = BTreeMap::new();
    for (id, look) in looks {
        let id = LayerId(*id);
        let Some(layer) = doc.layer(id) else { continue };
        if *look == Look::default() || !matches!(layer.content, LayerContent::Raster(_)) {
            continue;
        }
        let entry = match known.remove(&id) {
            Some(entry) if entry.1 == *look && entry.0 == *layer => entry,
            _ => (layer.clone(), look.clone(), with_look(doc, layer, look, scale)?),
        };
        if let Some(target) = out.layer_mut(id) {
            *target = entry.2.clone();
        }
        now.insert(id, entry);
    }
    *known = now;
    Ok(out)
}

pub(crate) fn bake(doc: &Document, looks: &BTreeMap<u64, Look>, ids: &[u64]) -> Result<Document> {
    let looks = looks.iter().filter(|(id, _)| ids.contains(id)).map(|(id, look)| (*id, look.clone())).collect();
    with_looks(doc, &looks, 1.0, &mut BTreeMap::new())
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

/// The part of the photo that is chosen, or that a mask shows: 0 to 255 for each pixel of a picture
/// at most [`COVERAGE_SIDE`] long.
#[derive(Debug, Clone, PartialEq)]
pub struct Coverage {
    pub width: u32,
    pub height: u32,
    pub values: Vec<u8>,
}

/// Longest side of a [`Coverage`].
pub const COVERAGE_SIDE: u32 = 1024;

impl Proxy {
    fn new(side: u32) -> Self {
        Self { side, scaled: Vec::new(), placed: None, looked: BTreeMap::new() }
    }

    /// `doc` at the proxy's size, resampling only the layers that changed since the last call.
    fn scaled(&mut self, doc: &Document) -> Result<Document> {
        let (w, h) = (doc.size.width, doc.size.height);
        let longest = w.max(h);
        let mut small = doc.clone();
        small.selection = None;
        if longest <= self.side {
            return Ok(small);
        }
        let old = std::mem::take(&mut self.scaled);
        let fresh: Vec<Layer> = doc.layers.iter().filter(|l| !old.iter().any(|(from, _)| from == *l)).cloned().collect();
        let scaled = |v: u32| ((u64::from(v) * u64::from(self.side) / u64::from(longest)) as u32).max(1);
        small.layers = fresh.clone().into();
        let small = edited(&small, vec![("image.imageSize", json!({"width": scaled(w), "height": scaled(h), "resample": "bilinear"}))])?;
        for layer in doc.layers.iter() {
            let result = match old.iter().find(|(from, _)| from == layer) {
                Some((_, to)) => to.clone(),
                None => small.layer(layer.id).cloned().ok_or("The layer is gone.")?,
            };
            self.scaled.push((layer.clone(), result));
        }
        let mut small = small;
        small.layers = self.scaled.iter().map(|(_, to)| to.clone()).collect::<Vec<_>>().into();
        Ok(small)
    }

    fn draw(&mut self, doc: &Document, edits: &Edits, scale: f64) -> Result<Picture> {
        let doc = match &self.placed {
            Some((geometry, from, to)) if *geometry == edits.geometry && from == doc => to.clone(),
            _ => {
                let to = placed(doc, &edits.geometry)?;
                self.placed = Some((edits.geometry.clone(), doc.clone(), to.clone()));
                to
            }
        };
        let doc = match &edits.pending {
            Some(step) => steps::run(doc, step)?.doc,
            None => doc,
        };
        drawn(with_looks(&doc, &edits.looks, scale, &mut self.looked)?)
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
        // The adjustments are defined for RGB.
        let steps = if imported.document.mode == photocraft_color::ColorMode::Rgb { vec![] } else { vec![("image.mode.rgb", json!({}))] };
        let mut original = edited(&imported.document, steps)?;
        original.selection = None;
        Ok(Self { revisions: BTreeMap::from([(0, original)]), preview: Proxy::new(PREVIEW_SIDE), draft: Proxy::new(DRAFT_SIDE), warnings })
    }

    pub(crate) fn doc(&self, revision: u32) -> Result<&Document> {
        self.revisions.get(&revision).ok_or_else(|| "This state is no longer kept.".to_owned())
    }

    pub fn size(&self, revision: u32) -> Result<(u32, u32)> {
        self.doc(revision).map(|doc| (doc.size.width, doc.size.height))
    }

    pub fn warnings(&self) -> &[String] {
        &self.warnings
    }

    /// The photo with `edits`; `draft` trades detail for speed.
    pub fn draw(&mut self, edits: &Edits, draft: bool) -> Result<Picture> {
        let doc = self.revisions.get(&edits.revision).ok_or("This state is no longer kept.")?;
        let longest = f64::from(doc.size.width.max(doc.size.height));
        let mut small = self.preview.scaled(doc)?;
        let mut proxy = &mut self.preview;
        if draft {
            small = self.draft.scaled(&small)?;
            proxy = &mut self.draft;
        }
        let scale = f64::from(small.size.width.max(small.size.height)) / longest;
        proxy.draw(&small, edits, scale)
    }

    /// Takes `step` at full size, after making the crop of `edits` permanent, and forgets the
    /// revisions not in `keep`. The new state has no geometry of its own.
    pub fn apply(&mut self, edits: &Edits, step: &Step, keep: &[u32]) -> Result<Applied> {
        let doc = placed(self.doc(edits.revision)?, &edits.geometry)?;
        let baked = step.bakes(&doc);
        let doc = if baked.is_empty() { doc } else { bake(&doc, &edits.looks, &baked)? };
        let done = steps::run(doc, step)?;
        let revision = self.revisions.last_key_value().map_or(0, |(last, _)| *last) + 1;
        self.revisions.retain(|r, _| keep.contains(r) || *r == edits.revision);
        self.revisions.insert(revision, done.doc);
        Ok(Applied { revision, layer: done.layer.0, copied: done.copied, baked })
    }

    /// The selection of `revision`, or what the mask of `layer` shows; `None` without one.
    pub fn coverage(&self, revision: u32, layer: Option<u64>) -> Result<Option<Coverage>> {
        let doc = self.doc(revision)?;
        let surface = match layer {
            None => doc.selection.as_ref(),
            Some(id) => doc.layer(LayerId(id)).and_then(|l| l.mask.as_ref()).map(|m| &m.surface),
        };
        let Some(surface) = surface else { return Ok(None) };
        let step = doc.size.width.max(doc.size.height).div_ceil(COVERAGE_SIDE);
        let (width, height) = (doc.size.width.div_ceil(step), doc.size.height.div_ceil(step));
        let mut row = vec![0.0; width as usize];
        let mut values = Vec::with_capacity(width as usize * height as usize);
        for y in 0..height {
            surface.sample_row_strided((y * step) as i32, 0, step as i32, 0, &mut row);
            values.extend(row.iter().map(|v| (v.clamp(0.0, 1.0) * 255.0).round() as u8));
        }
        Ok(Some(Coverage { width, height, values }))
    }

    /// A small picture of one layer, at most `side` long.
    pub fn thumbnail(&mut self, revision: u32, layer: u64, side: u32) -> Result<Picture> {
        let doc = self.revisions.get(&revision).ok_or("This state is no longer kept.")?;
        let mut alone = self.draft.scaled(&self.preview.scaled(doc)?)?;
        let mut layer = alone.layer(LayerId(layer)).cloned().ok_or("The layer is gone.")?;
        layer.visible = true;
        layer.clipped = false;
        layer.opacity = 1.0;
        layer.blend = photocraft_color::BlendMode::Normal;
        alone.layers = vec![layer].into();
        drawn(Proxy::new(side).scaled(&alone)?)
    }

    /// The full-size photo with `edits`, encoded as the format `extension` names.
    pub fn export(&self, edits: &Edits, extension: &str, jpeg_quality: u8) -> Result<Vec<u8>> {
        let mut doc = placed(self.doc(edits.revision)?, &edits.geometry)?;
        doc.selection = None;
        let doc = with_looks(&doc, &edits.looks, 1.0, &mut BTreeMap::new())?;
        let mut options = ExportOptions::default();
        options.encode.jpeg_quality = jpeg_quality.clamp(1, 100);
        photocraft_io::export(&doc, extension, &options).map(|r| r.bytes).map_err(message)
    }
}
