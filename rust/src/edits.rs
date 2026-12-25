//! Everything the app can change about a photo. Kotlin sends it whole, as JSON, with each request;
//! the ranges are those of the PhotoCraft commands that apply it.

use serde::{Deserialize, Serialize};

use std::collections::BTreeMap;

use crate::steps::Step;

/// What the screen shows: one revision of the layers, and what is applied to it each time it is
/// drawn.
#[derive(Debug, Clone, Default, PartialEq, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields, default)]
pub struct Edits {
    /// The state of the layers, as [`crate::Editor::apply`] numbers them; 0 is the opened photo.
    pub revision: u32,
    pub geometry: Geometry,
    /// By layer id.
    pub looks: BTreeMap<u64, Look>,
    /// A step still under way, shown but not kept.
    pub pending: Option<Step>,
}

/// Light, colour and detail of one pixel layer.
#[derive(Debug, Clone, Default, PartialEq, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields, default)]
pub struct Look {
    pub develop: Develop,
    pub levels: Levels,
    pub curves: Curves,
    pub brightness: f32,
    pub contrast: f32,
}

/// Applied in this order: quarter turns clockwise, mirroring, then the crop.
#[derive(Debug, Clone, Default, PartialEq, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields, default)]
pub struct Geometry {
    pub turns: u8,
    pub mirrored: bool,
    pub crop: Option<Crop>,
}

/// The part to keep, in fractions of the turned photo's width and height. The photo is turned
/// clockwise by `angle` degrees under an upright frame around the centre (`x`, `y`).
#[derive(Debug, Clone, Copy, PartialEq, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct Crop {
    pub x: f64,
    pub y: f64,
    pub width: f64,
    pub height: f64,
    pub angle: f64,
}

/// Camera Raw settings, as `filter.cameraRaw` reads them.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields, default)]
pub struct Develop {
    pub temperature: f32,
    pub tint: f32,
    pub exposure: f32,
    pub highlights: f32,
    pub shadows: f32,
    pub whites: f32,
    pub blacks: f32,
    pub texture: f32,
    pub clarity: f32,
    pub dehaze: f32,
    pub vibrance: f32,
    pub saturation: f32,
    pub sharpen_amount: f32,
    pub sharpen_radius: f32,
    pub noise_luminance: f32,
    pub noise_color: f32,
}

impl Default for Develop {
    fn default() -> Self {
        Self {
            temperature: 0.0,
            tint: 0.0,
            exposure: 0.0,
            highlights: 0.0,
            shadows: 0.0,
            whites: 0.0,
            blacks: 0.0,
            texture: 0.0,
            clarity: 0.0,
            dehaze: 0.0,
            vibrance: 0.0,
            saturation: 0.0,
            sharpen_amount: 0.0,
            sharpen_radius: 1.0,
            noise_luminance: 0.0,
            noise_color: 0.0,
        }
    }
}

impl Develop {
    /// Whether it leaves every pixel as it is.
    pub fn is_neutral(&self) -> bool {
        Self { sharpen_radius: 1.0, ..*self } == Self::default()
    }
}

/// Input levels, 0 to 255, and the gamma between them.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields, default)]
pub struct Levels {
    pub in_black: f32,
    pub gamma: f32,
    pub in_white: f32,
}

impl Default for Levels {
    fn default() -> Self {
        Self { in_black: 0.0, gamma: 1.0, in_white: 255.0 }
    }
}

/// Curves as `[input, output]` points from 0 to 255; an empty one changes nothing.
#[derive(Debug, Clone, Default, PartialEq, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields, default)]
pub struct Curves {
    pub all: Vec<[f32; 2]>,
    pub red: Vec<[f32; 2]>,
    pub green: Vec<[f32; 2]>,
    pub blue: Vec<[f32; 2]>,
}
