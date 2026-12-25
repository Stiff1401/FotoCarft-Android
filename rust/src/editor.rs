//! One open photo, edited with the PhotoCraft engine.
//!
//! The photo is held twice: at full size, untouched, and as a preview small enough to redraw while
//! a slider moves. An adjustment is an adjustment layer over the preview; saving puts the same layer
//! over the full-size photo, so the pixels that were opened never change.

use photocraft_doc::Document;
use photocraft_engine::{Session, color_cmds::ColorExt};
use photocraft_io::{ExportOptions, ImportOptions};
use serde_json::json;

/// Longest side of the preview, in pixels.
pub const PREVIEW_SIDE: u32 = 2048;

pub type Result<T> = std::result::Result<T, String>;

#[derive(Debug, Clone, Copy, PartialEq, Default)]
pub struct Adjustments {
    /// -150 to 150.
    pub brightness: f32,
    /// -50 to 100.
    pub contrast: f32,
}

impl Adjustments {
    fn clamped(self) -> Self {
        let clean = |v: f32, lo: f32, hi: f32| if v.is_finite() { v.clamp(lo, hi) } else { 0.0 };
        Self { brightness: clean(self.brightness, -150.0, 150.0), contrast: clean(self.contrast, -50.0, 100.0) }
    }

    fn is_neutral(self) -> bool {
        self == Self::default()
    }

    fn params(self) -> serde_json::Value {
        json!({"brightness": self.brightness, "contrast": self.contrast, "legacy": false})
    }
}

pub struct Editor {
    original: Document,
    preview: Session,
    adjustments: Adjustments,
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

/// Puts the adjustment layer on top of every other layer.
fn add_adjustment_layer(session: &mut Session, adjustments: Adjustments) -> Result<()> {
    let top = session.active().and_then(|st| st.doc.layers.last().map(|l| l.id));
    session.set_active_layer(top);
    session.execute("layer.newAdjustmentLayer.brightnessContrast", adjustments.params()).map(drop).map_err(message)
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
        let original = imported.document;
        let mut preview = session_with(original.clone());
        let (w, h) = (original.size.width, original.size.height);
        let longest = w.max(h);
        if longest > PREVIEW_SIDE {
            let scaled = |v: u32| ((u64::from(v) * u64::from(PREVIEW_SIDE) / u64::from(longest)) as u32).max(1);
            preview.execute("image.imageSize", json!({"width": scaled(w), "height": scaled(h), "resample": "bilinear"})).map_err(message)?;
        }
        add_adjustment_layer(&mut preview, Adjustments::default())?;
        Ok(Self { original, preview, adjustments: Adjustments::default(), warnings })
    }

    pub fn size(&self) -> (u32, u32) {
        (self.original.size.width, self.original.size.height)
    }

    pub fn preview_size(&self) -> (u32, u32) {
        self.preview.active().map_or((0, 0), |st| (st.doc.size.width, st.doc.size.height))
    }

    pub fn warnings(&self) -> &[String] {
        &self.warnings
    }

    pub fn adjust(&mut self, adjustments: Adjustments) -> Result<()> {
        let adjustments = adjustments.clamped();
        if adjustments != self.adjustments {
            self.preview.execute("layer.setAdjustment", adjustments.params()).map_err(message)?;
            self.adjustments = adjustments;
        }
        Ok(())
    }

    /// Draws the preview into `out` as sRGB RGBA with premultiplied alpha, rows without padding:
    /// what an Android `ARGB_8888` bitmap holds.
    pub fn render_preview(&self, out: &mut [u8]) -> Result<()> {
        let st = self.preview.active().ok_or("No photo is open.")?;
        let bounds = photocraft_geom::Rect { x0: 0, y0: 0, x1: st.doc.size.width as i32, y1: st.doc.size.height as i32 };
        let image = self.preview.color().canvas_display(&st.doc).map_err(message)?.to_rgba8(&photocraft_compose::render(&st.doc, bounds));
        if image.pixels.len() != out.len() {
            return Err(format!("The preview needs {} bytes, not {}.", image.pixels.len(), out.len()));
        }
        for (src, dst) in image.pixels.chunks_exact(4).zip(out.chunks_exact_mut(4)) {
            let a = u16::from(src[3]);
            for i in 0..3 {
                dst[i] = ((u16::from(src[i]) * a + 127) / 255) as u8;
            }
            dst[3] = src[3];
        }
        Ok(())
    }

    /// The full-size photo with its adjustments, encoded as the format `extension` names.
    pub fn export(&self, extension: &str, jpeg_quality: u8) -> Result<Vec<u8>> {
        let mut session = session_with(self.original.clone());
        if !self.adjustments.is_neutral() {
            add_adjustment_layer(&mut session, self.adjustments)?;
        }
        let st = session.active().ok_or("No photo is open.")?;
        let mut options = ExportOptions::default();
        options.encode.jpeg_quality = jpeg_quality.clamp(1, 100);
        photocraft_io::export(&st.doc, extension, &options).map(|r| r.bytes).map_err(message)
    }
}
