//! What the app shows about the layers of a revision.

use photocraft_doc::{Document, Layer, LayerContent, LayerId};
use serde::Serialize;

use crate::editor::{Editor, Result, message, session_with};
use crate::steps::TextStyle;

#[derive(Debug, Clone, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Info {
    pub width: u32,
    pub height: u32,
    /// The topmost first.
    pub layers: Vec<LayerInfo>,
    pub selection: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct LayerInfo {
    pub id: u64,
    pub name: String,
    pub kind: Kind,
    /// How many groups it lies in.
    pub depth: usize,
    pub visible: bool,
    pub opacity: f32,
    pub blend: &'static str,
    pub mask: bool,
    pub background: bool,
    pub text: Option<TextInfo>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub enum Kind {
    Pixels,
    Text,
    Group,
    Other,
}

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct TextInfo {
    pub text: String,
    #[serde(flatten)]
    pub style: TextStyle,
}

fn text_info(doc: &Document, layer: &Layer) -> Option<TextInfo> {
    let LayerContent::Text(text) = &layer.content else { return None };
    let info = session_with(doc.clone()).execute("type.info", serde_json::json!({"layer": layer.id.0})).ok()?;
    let style = &info["runs"][0]["style"];
    let c = &style["color"]["c"];
    let byte = |i: usize| (c[i].as_f64().unwrap_or(0.0).clamp(0.0, 1.0) * 255.0).round() as u8;
    Some(TextInfo {
        text: text.text.clone(),
        style: TextStyle {
            size: style["size_pt"].as_f64()? * f64::from(doc.resolution_dpi) / 72.0 / f64::from(doc.size.height),
            color: format!("#{:02x}{:02x}{:02x}", byte(0), byte(1), byte(2)),
            font: style["font_family"].as_str()?.to_owned(),
            align: info["paragraphs"][0]["style"]["align"].as_str().unwrap_or("Left").to_lowercase(),
        },
    })
}

impl Editor {
    pub fn info(&self, revision: u32) -> Result<Info> {
        let doc = self.doc(revision)?;
        let mut layers: Vec<(Vec<usize>, LayerInfo)> = doc
            .walk()
            .into_iter()
            .map(|(path, depth, l)| {
                let kind = match l.content {
                    LayerContent::Raster(_) => Kind::Pixels,
                    LayerContent::Text(_) => Kind::Text,
                    LayerContent::Group(_) => Kind::Group,
                    _ => Kind::Other,
                };
                let info = LayerInfo {
                    id: l.id.0,
                    name: l.name.clone(),
                    kind,
                    depth,
                    visible: l.visible,
                    opacity: l.opacity,
                    blend: l.blend.label(),
                    mask: l.mask.is_some(),
                    background: doc.is_background(l.id),
                    text: text_info(doc, l),
                };
                (path.to_vec(), info)
            })
            .collect();
        // Topmost first, and a group before what it holds.
        layers.sort_by(|(a, _), (b, _)| {
            let order = a.iter().zip(b).map(|(a, b)| b.cmp(a)).find(|o| o.is_ne());
            order.unwrap_or(a.len().cmp(&b.len()))
        });
        Ok(Info { width: doc.size.width, height: doc.size.height, layers: layers.into_iter().map(|(_, l)| l).collect(), selection: doc.selection.is_some() })
    }

    /// The layer to start with: the topmost with pixels.
    pub fn first_layer(&self) -> Result<u64> {
        let info = self.info(0)?;
        let layer = info.layers.iter().find(|l| l.kind == Kind::Pixels && l.visible).or(info.layers.first());
        layer.map(|l| l.id).ok_or_else(|| "The file has no layers.".to_owned())
    }

    /// The bounds of a layer's pixels in fractions of the photo: left, top, right, bottom.
    pub fn bounds(&self, revision: u32, layer: u64) -> Result<Option<[f64; 4]>> {
        let doc = self.doc(revision)?;
        let layer = doc.layer(LayerId(layer)).ok_or("The layer is gone.")?;
        let rect = match &layer.content {
            LayerContent::Raster(s) => s.content_bounds(),
            LayerContent::Text(t) => match &t.cache {
                Some(s) => s.content_bounds(),
                None => return Ok(None),
            },
            _ => return Ok(None),
        };
        let (w, h) = (f64::from(doc.size.width), f64::from(doc.size.height));
        Ok((!rect.is_empty()).then(|| [f64::from(rect.x0) / w, f64::from(rect.y0) / h, f64::from(rect.x1) / w, f64::from(rect.y1) / h]))
    }
}

/// Good faces of Android's own that its font list does not always lead to.
const ANDROID_FONTS: [&str; 6] = ["Roboto-Regular", "NotoSerif-Regular", "DancingScript-Regular", "CutiveMono", "ComingSoon", "CarroisGothicSC-Regular"];

/// The names of the fonts text can use.
pub fn fonts() -> Result<Vec<String>> {
    static REGISTERED: std::sync::Once = std::sync::Once::new();
    REGISTERED.call_once(|| {
        for name in ANDROID_FONTS {
            if let Ok(bytes) = std::fs::read(format!("/system/fonts/{name}.ttf")) {
                photocraft_text::shared().lock().unwrap_or_else(std::sync::PoisonError::into_inner).fonts.register_font_data(bytes);
            }
        }
    });
    let list = photocraft_engine::Session::new().execute("type.fonts", serde_json::json!({})).map_err(message)?;
    Ok(list["families"].as_array().into_iter().flatten().filter_map(|f| f.as_str().map(str::to_owned)).collect())
}
