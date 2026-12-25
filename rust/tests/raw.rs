//! The RAW Develop filter on large photos (`patches/photocraft.patch`): strip by strip, with the whole develop's pixels.

use photocraft_algo::camera_raw::{self, CameraRaw, DevelopInputs};
use photocraft_color::{ColorMode, PixelFormat, SampleType};
use photocraft_engine::Session;
use photocraft_engine::lens_cmds::camera_raw_surface;
use photocraft_geom::Rect;
use photocraft_raster::Surface;
use photocraft_raster::memory;
use serde_json::{Value, json};

/// A photo-like picture: soft light, edges and fine texture.
fn picture(w: i32, h: i32) -> Surface {
    let mut pixels = Vec::with_capacity((w * h * 3) as usize);
    for y in 0..h {
        for x in 0..w {
            let light = 0.5 + 0.35 * (x as f32 / 170.0).sin() * (y as f32 / 230.0).cos();
            let edge = if (x / 90 + y / 130) % 3 == 0 { 0.12 } else { -0.05 };
            let grain = ((x.wrapping_mul(7919) ^ y.wrapping_mul(6101)) % 97) as f32 / 97.0 * 0.06;
            pixels.extend([light + edge + grain, light * 0.9 + grain, light * 0.75 - edge * 0.5 + grain].map(|v| v.clamp(0.0, 1.0)));
        }
    }
    let mut surface = Surface::new(PixelFormat::new(ColorMode::Rgb, SampleType::U16, false));
    surface.write_region(Rect::new(0, 0, w, h), &pixels);
    surface
}

fn settings(value: Value) -> CameraRaw {
    serde_json::from_value(value).unwrap()
}

#[test]
fn strips_give_the_same_picture_as_the_whole() {
    let (w, h) = (700, 1700);
    let area = Rect::new(0, 0, w, h);
    let source = picture(w, h);
    let inputs = DevelopInputs::default();
    let curve = json!([[0, 0], [64, 51], [191, 209], [255, 255]]);
    for (name, value) in [
        ("curves, contrast and highlights", json!({"contrast": 25, "highlights": -40, "curveLights": 15, "curveDarks": -10, "pointCurve": curve})),
        ("shadows and dehaze", json!({"shadows": 50, "dehaze": 30})),
        ("whites, blacks and clarity", json!({"whites": 20, "blacks": -20, "clarity": 30, "texture": 20})),
        ("detail", json!({"sharpenAmount": 60, "sharpenMasking": 30, "noiseLuminance": 30, "noiseColor": 40, "exposure": 0.3})),
        ("vignette and grain", json!({"vignetteAmount": -40, "grainAmount": 30, "saturation": 15})),
    ] {
        let p = settings(value);
        let mut whole = vec![[0.0f32; 4]; (w * h) as usize];
        source.read_rgba_into(area, &mut whole);
        camera_raw::develop(&mut whole, w as usize, h as usize, &p, &inputs, false);
        let strips = camera_raw_surface(&source, area, &p, &inputs).read_region(area);
        let furthest = strips
            .chunks_exact(3)
            .zip(&whole)
            .flat_map(|(a, b)| (0..3).map(move |c| (a[c] - b[c].clamp(0.0, 1.0)).abs()))
            .fold(0.0f32, f32::max);
        assert!(furthest <= 1.5 / 65535.0, "{name}: off by {} of 65535", furthest * 65535.0);
    }
}

/// `VmHWM` or `VmRSS` of this process in MB.
#[cfg(target_os = "linux")]
fn memory_mb(field: &str) -> u64 {
    let status = std::fs::read_to_string("/proc/self/status").unwrap();
    status.lines().find_map(|l| l.strip_prefix(field)).unwrap().trim_matches([':', ' ', '\t', 'k', 'B']).trim().parse::<u64>().unwrap() / 1024
}

/// A 42 megapixel photo as a tablet has it: retouch on a layer of its own, merge, then the filter, with little memory free.
/// Takes a few GB and some minutes: `cargo test --test raw -- --ignored --nocapture`.
#[cfg(target_os = "linux")]
#[test]
#[ignore = "needs several GB of memory"]
fn a_42_megapixel_photo_is_developed_after_retouching() {
    let mut s = Session::new();
    let mut run = |command: &str, params: Value| s.execute(command, params).unwrap_or_else(|e| panic!("{command}: {e}"));
    run("file.new", json!({"width": 7952, "height": 5304, "depth": 16, "background": "white"}));
    run("filter.render.clouds", json!({}));
    run("layer.new.layer", json!({}));
    run("paint.stroke", json!({"points": [[3000, 2000], [4000, 2600]], "color": "#a08070", "brush": {"size": 200, "hardness": 0.5}}));
    run("layer.mergeVisible", json!({}));
    let before = run("document.pixel", json!({"x": 3500, "y": 2300}));
    let curve = json!([[0, 0], [64, 51], [191, 209], [255, 255]]);
    for (name, params) in [
        ("curves only", json!({"contrast": 25, "curveLights": 15, "pointCurve": curve})),
        ("curves, contrast, highlights", json!({"contrast": 25, "highlights": -40, "curveLights": 15, "pointCurve": curve})),
        ("dehaze and shadows", json!({"dehaze": 20, "shadows": 40})),
        ("whites and clarity", json!({"whites": 20, "clarity": 30, "texture": 20})),
        ("everything", json!({"dehaze": 20, "shadows": 40, "highlights": -40, "whites": 20, "blacks": -10, "clarity": 30, "sharpenAmount": 40, "noiseLuminance": 20})),
    ] {
        std::fs::write("/proc/self/clear_refs", "5").unwrap();
        let start = memory_mb("VmRSS");
        let clock = std::time::Instant::now();
        run("filter.cameraRaw", params);
        println!("{name}: {} MB more at most, {:.1} s", memory_mb("VmHWM").saturating_sub(start), clock.elapsed().as_secs_f32());
        let after = run("document.pixel", json!({"x": 3500, "y": 2300}));
        assert_ne!(before, after, "{name}");
        run("edit.undo", json!({}));
    }
    // The tablet's case: 2.7 GB, what the filter asked for before, are not free.
    let limit = memory_mb("VmRSS") + 1700;
    memory::configure(memory::Policy { percent: None, absolute_bytes: limit << 20 });
    assert!(memory::try_reserve_operation(7952 * 5304 * 64).is_err(), "the old request does not fit");
    run("filter.cameraRaw", json!({"contrast": 25, "highlights": -40, "curveLights": 15, "pointCurve": curve}));
}
