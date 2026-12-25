//! The steps a person takes on the layers: strokes, selections, masks, text and the layers
//! themselves. Places and sizes are fractions of the photo, so the same step can be tried on a
//! small copy and taken at full size.

use photocraft_doc::{Document, Layer, LayerContent, LayerId, Size};
use photocraft_engine::Session;
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};

use crate::editor::{Result, message, session_with};

/// `[x, y]` in fractions of the photo's width and height.
pub type Point = [f64; 2];

#[derive(Debug, Clone, PartialEq, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct Step {
    /// The layer it starts from.
    pub layer: u64,
    pub action: Action,
}

/// Lengths are fractions of the photo's longest side; hardness, opacity and the like go from 0 to 1.
#[derive(Debug, Clone, PartialEq, Deserialize)]
#[serde(rename_all = "camelCase", rename_all_fields = "camelCase", deny_unknown_fields, tag = "do")]
pub enum Action {
    Stroke { tool: Brush, points: Vec<Point>, size: f64, hardness: f64, opacity: f64, #[serde(default)] color: Option<String>, #[serde(default)] source: Option<Point> },
    Select { shape: Shape, #[serde(default)] points: Vec<Point>, #[serde(default)] size: f64, #[serde(default)] tolerance: f64, mode: Mode },
    InvertSelection,
    Feather { radius: f64 },
    Deselect,
    /// Removes what is selected and fills the place from around it.
    FillFromAround,
    Clear,
    Fill { color: String },
    /// What is selected, on a layer of its own.
    CopySelection,
    /// A copy of the layer that shows only what is selected.
    EditSelection,
    AddLayer,
    AddPicture { path: String },
    Duplicate,
    Delete,
    Raise,
    Lower,
    MergeDown,
    Set { #[serde(default)] visible: Option<bool>, #[serde(default)] opacity: Option<f64>, #[serde(default)] blend: Option<String> },
    /// Shows everything, or only what is selected.
    AddMask,
    DeleteMask,
    InvertMask,
    /// Moves by `dx`, `dy`, scales, and turns clockwise by `angle` degrees around the middle.
    Transform { dx: f64, dy: f64, scale: f64, angle: f64 },
    AddText { text: String, x: f64, y: f64, #[serde(flatten)] style: TextStyle },
    EditText { text: String, #[serde(flatten)] style: TextStyle },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum Brush {
    Heal,
    Remove,
    Clone,
    RedEye,
    Paint,
    Erase,
    /// Paints on the mask.
    Hide,
    Show,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum Shape {
    Rect,
    Ellipse,
    Lasso,
    /// Grows from a stroke to the edges around it.
    Quick,
    /// Everything of a similar colour around a point.
    Wand,
    Subject,
    Sky,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum Mode {
    Replace,
    Add,
    Subtract,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TextStyle {
    /// The height of its letters' em, in fractions of the photo's height.
    pub size: f64,
    pub color: String,
    pub font: String,
    pub align: String,
}

pub struct Done {
    pub doc: Document,
    pub layer: LayerId,
    pub copied: Vec<(u64, u64)>,
}

impl Step {
    /// The layers whose look has to become part of their pixels first.
    pub fn bakes(&self, doc: &Document) -> Vec<u64> {
        if self.action != Action::MergeDown {
            return Vec::new();
        }
        let Some(path) = doc.layers.index().path(LayerId(self.layer)) else { return Vec::new() };
        let mut below = path.to_vec();
        match below.last_mut().and_then(|last| last.checked_sub(1).map(|i| *last = i)) {
            Some(()) => doc.layer_at(&below).map(|l| l.id.0).into_iter().chain([self.layer]).collect(),
            None => vec![self.layer],
        }
    }
}

struct Run {
    session: Session,
    size: Size,
}

impl Run {
    fn exec(&mut self, command: &str, params: Value) -> Result<Value> {
        self.session.execute(command, params).map_err(message)
    }

    fn doc(&self) -> Result<&Document> {
        self.session.active().map(|st| &*st.doc).ok_or_else(|| "No photo is open.".to_owned())
    }

    fn active(&self) -> Result<LayerId> {
        self.session.active().and_then(|st| st.active_layer).ok_or_else(|| "No layer is chosen.".to_owned())
    }

    fn layer(&self) -> Result<&Layer> {
        self.doc()?.layer(self.active()?).ok_or_else(|| "No layer is chosen.".to_owned())
    }

    fn at(&self, [x, y]: Point) -> Result<[f64; 2]> {
        // Strokes may leave the photo, but not by much.
        if !(-2.0..=3.0).contains(&x) || !(-2.0..=3.0).contains(&y) {
            return Err("The place is not on the photo.".to_owned());
        }
        Ok([x * f64::from(self.size.width), y * f64::from(self.size.height)])
    }

    fn points(&self, points: &[Point]) -> Result<Vec<[f64; 2]>> {
        if points.is_empty() {
            return Err("The stroke is empty.".to_owned());
        }
        points.iter().map(|p| self.at(*p)).collect()
    }

    fn length(&self, fraction: f64) -> f64 {
        fraction * f64::from(self.size.width.max(self.size.height))
    }

    /// The Background can take neither a mask nor transparency; as a normal layer it can.
    fn free_background(&mut self) -> Result<()> {
        if self.doc()?.is_background(self.active()?) {
            self.exec("layer.new.layerFromBackground", json!({"name": "Foto"}))?;
        }
        Ok(())
    }

    fn deselect(&mut self) -> Result<()> {
        if self.doc()?.selection.is_some() {
            self.exec("select.deselect", json!({}))?;
        }
        Ok(())
    }

    fn duplicate(&mut self) -> Result<(u64, u64)> {
        let from = self.active()?;
        let name = format!("{} Kopie", if self.doc()?.is_background(from) { "Foto" } else { &self.layer()?.name });
        self.exec("layer.duplicate", json!({"layer": from.0, "name": name}))?;
        Ok((from.0, self.active()?.0))
    }

    fn points_per_pixel(&self) -> Result<f64> {
        Ok(72.0 / f64::from(self.doc()?.resolution_dpi.max(1.0)))
    }

    fn style(&self, style: &TextStyle) -> Result<Value> {
        let size = (style.size * f64::from(self.size.height) * self.points_per_pixel()?).clamp(0.1, 1296.0);
        Ok(json!({"size": size, "color": style.color, "font": style.font, "align": style.align}))
    }
}

/// `doc` after `step`.
pub fn run(doc: Document, step: &Step) -> Result<Done> {
    let size = doc.size;
    let mut run = Run { session: session_with(doc), size };
    run.exec("layer.select", json!({"layer": step.layer}))?;
    let mut copied = Vec::new();
    match &step.action {
        Action::Stroke { tool, points, size, hardness, opacity, color, source } => {
            let points = run.points(points)?;
            let size = run.length(*size).clamp(1.0, 5000.0);
            stroke(&mut run, *tool, &points, size, *hardness, *opacity, color.as_deref(), *source)?;
        }
        Action::Select { shape, points, size, tolerance, mode } => select(&mut run, *shape, points, *size, *tolerance, *mode)?,
        Action::InvertSelection => drop(run.exec("select.inverse", json!({}))?),
        Action::Feather { radius } => {
            let radius = run.length(*radius).clamp(0.1, 1000.0);
            run.exec("select.modify.feather", json!({"radius": radius}))?;
        }
        Action::Deselect => run.deselect()?,
        Action::FillFromAround => {
            run.exec("edit.contentAwareFill", json!({"output": "current"}))?;
            run.deselect()?;
        }
        Action::Clear => {
            run.free_background()?;
            run.exec("edit.clear", json!({}))?;
        }
        Action::Fill { color } => {
            run.exec("layer.new.layer", json!({"name": "Farbe"}))?;
            run.exec("edit.fill", json!({"contents": "color", "color": color}))?;
        }
        Action::CopySelection => {
            let from = run.active()?.0;
            run.exec("layer.new.layerViaCopy", json!({}))?;
            let to = run.active()?.0;
            run.exec("layer.renameLayer", json!({"layer": to, "name": "Ausschnitt"}))?;
            copied.push((from, to));
            run.deselect()?;
        }
        Action::EditSelection => {
            let (from, to) = run.duplicate()?;
            if run.layer()?.mask.is_some() {
                run.exec("layer.layerMask.apply", json!({"layer": to}))?;
            }
            run.exec("layer.layerMask.revealSelection", json!({"layer": to}))?;
            run.exec("layer.renameLayer", json!({"layer": to, "name": "Bereich"}))?;
            copied.push((from, to));
            run.deselect()?;
        }
        Action::AddLayer => drop(run.exec("layer.new.layer", json!({"name": "Ebene"}))?),
        Action::AddPicture { path } => {
            run.deselect()?;
            run.exec("file.placeEmbedded", json!({"path": path, "fit": true, "smartObject": false}))?;
        }
        Action::Duplicate => copied.push(run.duplicate()?),
        Action::Delete => drop(run.exec("layer.delete", json!({"layer": step.layer}))?),
        Action::Raise => drop(run.exec("layer.arrange.bringForward", json!({"layer": step.layer}))?),
        Action::Lower => drop(run.exec("layer.arrange.sendBackward", json!({"layer": step.layer}))?),
        Action::MergeDown => drop(run.exec("layer.mergeDown", json!({"layer": step.layer}))?),
        Action::Set { visible, opacity, blend } => {
            if opacity.is_some() || blend.is_some() {
                run.free_background()?;
            }
            let mut params = json!({"layer": step.layer});
            for (key, value) in [("visible", visible.map(|v| json!(v))), ("opacity", opacity.map(|v| json!(v))), ("blend", blend.as_ref().map(|v| json!(v)))] {
                if let Some(value) = value {
                    params[key] = value;
                }
            }
            run.exec("layer.setProps", params)?;
        }
        Action::AddMask => {
            run.free_background()?;
            let command = if run.doc()?.selection.is_some() { "layer.layerMask.revealSelection" } else { "layer.layerMask.revealAll" };
            run.exec(command, json!({}))?;
            run.deselect()?;
        }
        Action::DeleteMask => drop(run.exec("layer.layerMask.delete", json!({}))?),
        Action::InvertMask => {
            run.deselect()?;
            run.exec("image.adjustments.invert", json!({"target": "mask"}))?;
        }
        Action::Transform { dx, dy, scale, angle } => {
            run.deselect()?;
            run.free_background()?;
            let [dx, dy] = run.at([*dx, *dy])?;
            let scale = scale * 100.0;
            run.exec("edit.transform", json!({"layer": step.layer, "scaleX": scale, "scaleY": scale, "rotate": angle, "dx": dx, "dy": dy, "target": "pixels"}))?;
        }
        Action::AddText { text, x, y, style } => {
            run.deselect()?;
            let [x, y] = run.at([*x, *y])?;
            let mut params = run.style(style)?;
            params["text"] = json!(text);
            params["x"] = json!(x);
            params["y"] = json!(y);
            run.exec("type.create", params)?;
        }
        Action::EditText { text, style } => {
            let style = run.style(style)?;
            run.exec("type.edit", json!({"layer": step.layer, "text": text}))?;
            run.exec("type.setStyle", style)?;
        }
    }
    Ok(Done { layer: run.active()?, doc: run.doc()?.clone(), copied })
}

#[allow(clippy::too_many_arguments)]
fn stroke(run: &mut Run, tool: Brush, points: &[[f64; 2]], size: f64, hardness: f64, opacity: f64, color: Option<&str>, source: Option<Point>) -> Result<()> {
    // The retouching commands count hardness and opacity in percent, the brush from 0 to 1.
    let retouch = json!({"points": points, "size": size, "hardness": hardness * 100.0, "opacity": (opacity * 100.0).clamp(1.0, 100.0)});
    let mut brush = json!({"points": points, "size": size, "hardness": hardness, "opacity": opacity, "flow": 1.0, "smoothing": false, "target": "pixels"});
    match tool {
        Brush::Heal => run.exec("paint.spotHealing", retouch)?,
        Brush::Remove => run.exec("paint.remove", json!({"points": points, "size": size, "hardness": hardness * 100.0}))?,
        Brush::Clone => {
            let mut params = retouch;
            params["source"] = json!(run.at(source.ok_or("The source to copy from is missing.")?)?);
            run.exec("paint.cloneStamp", params)?
        }
        Brush::RedEye => {
            let [x, y] = points[0];
            run.exec("paint.redEye", json!({"x": x, "y": y}))?
        }
        Brush::Paint => {
            brush["color"] = json!(color.ok_or("The colour is missing.")?);
            run.exec("paint.stroke", brush)?
        }
        Brush::Erase => {
            run.free_background()?;
            brush["erase"] = json!(true);
            run.exec("paint.stroke", brush)?
        }
        Brush::Hide | Brush::Show => {
            if run.layer()?.mask.is_none() {
                run.free_background()?;
                run.exec("layer.layerMask.revealAll", json!({}))?;
            }
            brush["target"] = json!("mask");
            brush["color"] = json!(if tool == Brush::Hide { "#000000" } else { "#ffffff" });
            run.exec("paint.stroke", brush)?
        }
    };
    Ok(())
}

fn select(run: &mut Run, shape: Shape, points: &[Point], size: f64, tolerance: f64, mode: Mode) -> Result<()> {
    // Text and groups have no pixels of their own to look at.
    let all = !matches!(run.layer()?.content, LayerContent::Raster(_));
    // With nothing selected yet, adding starts a selection.
    let mode = if mode == Mode::Add && run.doc()?.selection.is_none() { Mode::Replace } else { mode };
    match shape {
        Shape::Rect | Shape::Ellipse => {
            let points = run.points(points)?;
            let ([ax, ay], [bx, by]) = (points[0], points[points.len() - 1]);
            let (x0, y0) = (ax.min(bx).round().max(0.0), ay.min(by).round().max(0.0));
            let (x1, y1) = (ax.max(bx).round().min(f64::from(run.size.width)), ay.max(by).round().min(f64::from(run.size.height)));
            if x1 - x0 < 1.0 || y1 - y0 < 1.0 {
                return Err("The selection is empty.".to_owned());
            }
            run.exec("select.rect", json!({"x": x0, "y": y0, "width": x1 - x0, "height": y1 - y0, "ellipse": shape == Shape::Ellipse, "mode": mode}))?;
        }
        Shape::Lasso => {
            let points = run.points(points)?;
            run.exec("select.lasso", json!({"points": points, "mode": mode}))?;
        }
        Shape::Quick => {
            let (points, size) = (run.points(points)?, run.length(size).clamp(1.0, 5000.0));
            run.exec("select.quick", json!({"points": points, "size": size, "mode": mode, "sampleAllLayers": all}))?;
        }
        Shape::Wand => {
            let [x, y] = run.points(points)?[0];
            let at = |v: f64, side: u32| v.floor().clamp(0.0, f64::from(side - 1));
            let (x, y) = (at(x, run.size.width), at(y, run.size.height));
            run.exec("select.magicWand", json!({"x": x, "y": y, "tolerance": (tolerance * 255.0).round(), "sampleSize": 5, "mode": mode, "sampleAllLayers": all}))?;
        }
        Shape::Subject => drop(run.exec("select.subject", json!({"mode": mode, "sampleAllLayers": all}))?),
        Shape::Sky => {
            let found = run.exec("select.sky", json!({"mode": mode}))?;
            if found["changed"] == json!(false) {
                return Err("No sky was found.".to_owned());
            }
        }
    }
    Ok(())
}
