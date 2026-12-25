use fotocarft::{Adjustments, Editor, PREVIEW_SIDE};
use photocraft_engine::Session;
use serde_json::json;

/// A JPEG whose left half is dark and right half light grey.
fn photo(width: u32, height: u32) -> Vec<u8> {
    let mut s = Session::new();
    s.execute("file.new", json!({"width": width, "height": height, "mode": "rgb", "depth": 8, "background": "white"})).unwrap();
    s.execute("image.adjustments.levels", json!({"outWhite": 180})).unwrap();
    s.execute("select.rect", json!({"x": 0, "y": 0, "width": width / 2, "height": height})).unwrap();
    s.execute("image.adjustments.levels", json!({"outWhite": 90})).unwrap();
    s.execute("select.deselect", json!({})).unwrap();
    photocraft_io::export(&s.active().unwrap().doc, "jpg", &Default::default()).unwrap().bytes
}

fn preview(e: &Editor) -> Vec<u8> {
    let (w, h) = e.preview_size();
    let mut px = vec![0; w as usize * h as usize * 4];
    e.render_preview(&mut px).unwrap();
    px
}

/// The red values in the middle of the left and right halves.
fn halves(px: &[u8], w: u32, h: u32) -> (i32, i32) {
    let at = |x: u32| i32::from(px[((h / 2 * w + x) * 4) as usize]);
    (at(w / 4), at(w * 3 / 4))
}

#[test]
fn a_large_photo_gets_a_small_preview_and_saves_at_full_size() {
    let e = Editor::open("a.jpg", &photo(3000, 1500)).unwrap();
    assert_eq!(e.size(), (3000, 1500));
    assert_eq!(e.preview_size(), (PREVIEW_SIDE, PREVIEW_SIDE / 2));
    let saved = Editor::open("b.jpg", &e.export("jpg", 95).unwrap()).unwrap();
    assert_eq!(saved.size(), (3000, 1500));
}

#[test]
fn brightness_and_contrast_change_the_preview_and_can_be_taken_back() {
    let mut e = Editor::open("a.jpg", &photo(400, 200)).unwrap();
    let before = preview(&e);
    let (dark, light) = halves(&before, 400, 200);
    e.adjust(Adjustments { brightness: 60.0, contrast: 0.0 }).unwrap();
    let (d, l) = halves(&preview(&e), 400, 200);
    assert!(d > dark && l > light, "{dark},{light} -> {d},{l}");
    e.adjust(Adjustments { brightness: 0.0, contrast: 80.0 }).unwrap();
    let (d, l) = halves(&preview(&e), 400, 200);
    assert!(l - d > light - dark, "{dark},{light} -> {d},{l}");
    e.adjust(Adjustments::default()).unwrap();
    assert_eq!(preview(&e), before);
}

#[test]
fn the_saved_photo_looks_like_the_preview() {
    let mut e = Editor::open("a.jpg", &photo(400, 200)).unwrap();
    e.adjust(Adjustments { brightness: 40.0, contrast: 30.0 }).unwrap();
    let shown = halves(&preview(&e), 400, 200);
    for format in ["jpg", "png"] {
        let saved = Editor::open(&format!("b.{format}"), &e.export(format, 95).unwrap()).unwrap();
        let got = halves(&preview(&saved), 400, 200);
        assert!((shown.0 - got.0).abs() <= 2 && (shown.1 - got.1).abs() <= 2, "{format}: {shown:?} {got:?}");
    }
}

#[test]
fn a_file_that_is_not_a_photo_is_an_error() {
    assert!(Editor::open("a.jpg", b"not a photo").is_err());
}

/// Cameras store a portrait photo lying down and note the turn in EXIF.
#[test]
fn a_photo_taken_upright_opens_upright() {
    let mut jpeg = photo(400, 200);
    let tiff = b"MM\0*\0\0\0\x08\0\x01\x01\x12\0\x03\0\0\0\x01\0\x06\0\0\0\0\0\0";
    let mut exif = vec![0xFF, 0xE1, 0, (2 + 6 + tiff.len()) as u8];
    exif.extend_from_slice(b"Exif\0\0");
    exif.extend_from_slice(tiff);
    jpeg.splice(2..2, exif);
    let e = Editor::open("a.jpg", &jpeg).unwrap();
    assert_eq!(e.size(), (200, 400));
    let saved = Editor::open("b.jpg", &e.export("jpg", 95).unwrap()).unwrap();
    assert_eq!(saved.size(), (200, 400));
}
