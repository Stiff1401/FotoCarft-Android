use fotocarft::edits::{Crop, Curves, Develop, Edits, Geometry, Levels, Look};
use fotocarft::{Editor, PREVIEW_SIDE, Picture};
use photocraft_engine::Session;
use serde_json::json;

/// A photo of four plain quarters: red and green above, blue and light grey below.
fn quarters(width: u32, height: u32, extension: &str) -> Vec<u8> {
    let mut s = Session::new();
    s.execute("file.new", json!({"width": width, "height": height, "mode": "rgb", "depth": 8, "background": "white"})).unwrap();
    let (w, h) = (width / 2, height / 2);
    for (x, y, color) in [(0, 0, "#b43c3c"), (w, 0, "#3cb43c"), (0, h, "#3c3cb4"), (w, h, "#b4b4b4")] {
        s.execute("select.rect", json!({"x": x, "y": y, "width": w, "height": h})).unwrap();
        s.execute("edit.fill", json!({"color": color})).unwrap();
    }
    s.execute("select.deselect", json!({})).unwrap();
    photocraft_io::export(&s.active().unwrap().doc, extension, &Default::default()).unwrap().bytes
}

fn open(name: &str, bytes: &[u8]) -> Editor {
    Editor::open(name, bytes).unwrap()
}

/// Edits that give `look` to the only layer of `e`.
fn looking(e: &Editor, look: Look) -> Edits {
    Edits { looks: [(e.first_layer().unwrap(), look)].into(), ..Default::default() }
}

/// The colour at a place given in fractions of the picture.
fn at(p: &Picture, x: f64, y: f64) -> [i32; 3] {
    let (px, py) = ((f64::from(p.width) * x) as usize, (f64::from(p.height) * y) as usize);
    let i = (py * p.width as usize + px) * 4;
    [0, 1, 2].map(|c| i32::from(p.pixels[i + c]))
}

fn near(a: [i32; 3], b: [i32; 3]) -> bool {
    a.iter().zip(b).all(|(a, b)| (a - b).abs() <= 6)
}

const RED: [i32; 3] = [180, 60, 60];
const GREEN: [i32; 3] = [60, 180, 60];
const BLUE: [i32; 3] = [60, 60, 180];

#[test]
fn a_large_photo_is_shown_small_and_saved_at_full_size() {
    let mut e = open("a.jpg", &quarters(3000, 1500, "jpg"));
    assert_eq!(e.size(0).unwrap(), (3000, 1500));
    let shown = e.draw(&Edits::default(), false).unwrap();
    assert_eq!((shown.width, shown.height), (PREVIEW_SIDE, PREVIEW_SIDE / 2));
    assert!(e.draw(&Edits::default(), true).unwrap().width < shown.width);
    let saved = open("b.jpg", &e.export(&Edits::default(), "jpg", 95).unwrap());
    assert_eq!(saved.size(0).unwrap(), (3000, 1500));
}

#[test]
fn quarter_turns_go_clockwise_before_mirroring() {
    let mut e = open("a.png", &quarters(400, 200, "png"));
    let turned = e.draw(&Edits { geometry: Geometry { turns: 1, ..Default::default() }, ..Default::default() }, false).unwrap();
    assert_eq!((turned.width, turned.height), (200, 400));
    assert!(near(at(&turned, 0.25, 0.25), BLUE) && near(at(&turned, 0.75, 0.25), RED));
    let mirrored = e.draw(&Edits { geometry: Geometry { turns: 1, mirrored: true, crop: None }, ..Default::default() }, false).unwrap();
    assert!(near(at(&mirrored, 0.25, 0.25), RED) && near(at(&mirrored, 0.75, 0.25), BLUE));
}

#[test]
fn a_crop_keeps_the_part_it_frames() {
    let mut e = open("a.png", &quarters(400, 200, "png"));
    let crop = Crop { x: 0.75, y: 0.25, width: 0.4, height: 0.4, angle: 0.0 };
    let edits = Edits { geometry: Geometry { crop: Some(crop), ..Default::default() }, ..Default::default() };
    let p = e.draw(&edits, false).unwrap();
    assert_eq!((p.width, p.height), (160, 80));
    assert!(near(at(&p, 0.05, 0.05), GREEN) && near(at(&p, 0.95, 0.95), GREEN));
    assert_eq!(open("b.png", &e.export(&edits, "png", 95).unwrap()).size(0).unwrap(), (160, 80));
}

#[test]
fn straightening_turns_the_photo_clockwise_under_the_frame() {
    let mut e = open("a.png", &quarters(400, 400, "png"));
    let crop = Crop { x: 0.5, y: 0.5, width: 0.5, height: 0.5, angle: 30.0 };
    let p = e.draw(&Edits { geometry: Geometry { crop: Some(crop), ..Default::default() }, ..Default::default() }, false).unwrap();
    assert_eq!((p.width, p.height), (200, 200));
    // Straight up from the centre was the border of red and green; clockwise, red moves there.
    assert!(near(at(&p, 0.5, 0.1), RED), "{:?}", at(&p, 0.5, 0.1));
    assert!(near(at(&p, 0.9, 0.5), GREEN), "{:?}", at(&p, 0.9, 0.5));
}

#[test]
fn every_light_and_colour_control_does_what_its_name_says() {
    let mut e = open("a.png", &quarters(400, 400, "png"));
    let light = |p: &Picture| at(p, 0.75, 0.75).iter().sum::<i32>();
    let before = e.draw(&Edits::default(), false).unwrap();
    let layer = e.first_layer().unwrap();
    let mut with = |look: Look| e.draw(&Edits { looks: [(layer, look)].into(), ..Default::default() }, false).unwrap();
    let develop = |d: Develop| Look { develop: d, ..Default::default() };

    assert!(light(&with(develop(Develop { exposure: 0.5, ..Default::default() }))) > light(&before));
    assert!(light(&with(develop(Develop { highlights: -80.0, ..Default::default() }))) < light(&before));
    assert!(light(&with(Look { brightness: 40.0, ..Default::default() })) > light(&before));
    assert!(light(&with(Look { levels: Levels { in_white: 200.0, ..Default::default() }, ..Default::default() })) > light(&before));
    let curve = Curves { all: vec![[0.0, 0.0], [128.0, 90.0], [255.0, 255.0]], ..Default::default() };
    assert!(light(&with(Look { curves: curve, ..Default::default() })) < light(&before));
    let red = Curves { red: vec![[0.0, 0.0], [128.0, 170.0], [255.0, 255.0]], ..Default::default() };
    let p = at(&with(Look { curves: red, ..Default::default() }), 0.75, 0.75);
    assert!(p[0] > p[1] + 10 && p[1] == p[2], "{p:?}");
    let warm = at(&with(develop(Develop { temperature: 50.0, ..Default::default() })), 0.75, 0.75);
    assert!(warm[0] > warm[2], "{warm:?}");
    let grey = at(&with(develop(Develop { saturation: -100.0, ..Default::default() })), 0.25, 0.25);
    assert!((grey[0] - grey[1]).abs() <= 3, "{grey:?}");
    // And back: nothing of the earlier edits stays.
    assert_eq!(with(Look::default()), before);
}

#[test]
fn sharpening_strengthens_edges() {
    let mut e = open("a.png", &quarters(400, 400, "png"));
    let edits = looking(&e, Look { develop: Develop { sharpen_amount: 120.0, ..Default::default() }, ..Default::default() });
    let (before, after) = (e.draw(&Edits::default(), false).unwrap(), e.draw(&edits, false).unwrap());
    let edge = |p: &Picture| (190..210).map(|x| at(p, f64::from(x) / 400.0, 0.75)[0]).fold((255, 0), |(lo, hi), v| (lo.min(v), hi.max(v)));
    let ((lo, hi), (sharp_lo, sharp_hi)) = (edge(&before), edge(&after));
    assert!(sharp_hi - sharp_lo > hi - lo, "{lo}..{hi} -> {sharp_lo}..{sharp_hi}");
}

#[test]
fn the_saved_photo_looks_like_the_preview() {
    let mut e = open("a.png", &quarters(400, 400, "png"));
    let look = Look {
        develop: Develop { exposure: 0.3, shadows: 30.0, vibrance: 20.0, ..Default::default() },
        levels: Levels { in_black: 10.0, gamma: 1.1, in_white: 240.0 },
        contrast: 20.0,
        ..Default::default()
    };
    let edits = Edits {
        geometry: Geometry { turns: 3, mirrored: false, crop: Some(Crop { x: 0.5, y: 0.5, width: 0.6, height: 0.6, angle: -8.0 }) },
        ..looking(&e, look)
    };
    let shown = e.draw(&edits, false).unwrap();
    for format in ["jpg", "png"] {
        let saved = open(&format!("b.{format}"), &e.export(&edits, format, 95).unwrap()).draw(&Edits::default(), false).unwrap();
        for (x, y) in [(0.2, 0.2), (0.8, 0.2), (0.2, 0.8), (0.8, 0.8)] {
            assert!(near(at(&shown, x, y), at(&saved, x, y)), "{format} {x},{y}: {:?} {:?}", at(&shown, x, y), at(&saved, x, y));
        }
    }
}

/// Cameras store a portrait photo lying down and note the turn in EXIF.
#[test]
fn a_photo_taken_upright_opens_and_saves_upright() {
    let mut jpeg = quarters(400, 200, "jpg");
    let tiff = b"MM\0*\0\0\0\x08\0\x01\x01\x12\0\x03\0\0\0\x01\0\x06\0\0\0\0\0\0";
    let mut exif = vec![0xFF, 0xE1, 0, (2 + 6 + tiff.len()) as u8];
    exif.extend_from_slice(b"Exif\0\0");
    exif.extend_from_slice(tiff);
    jpeg.splice(2..2, exif);
    let e = open("a.jpg", &jpeg);
    assert_eq!(e.size(0).unwrap(), (200, 400));
    assert_eq!(open("b.jpg", &e.export(&Edits::default(), "jpg", 95).unwrap()).size(0).unwrap(), (200, 400));
}

#[test]
fn a_raw_photo_is_developed_edited_and_saved() {
    use photocraft_raw::testgen::DngSpec;
    let (w, h) = (640, 480);
    let data = (0..w * h).map(|i| 2000 + (i % w) as u16 * 60).collect();
    let mut dng = DngSpec::cfa(w, h, data);
    dng.color_matrix1 = Some((21, [0.9, -0.3, -0.1, -0.4, 1.2, 0.2, -0.1, 0.2, 0.6]));
    dng.as_shot_neutral = Some([0.5, 1.0, 0.6]);
    let mut e = open("a.dng", &dng.build());
    assert_eq!(e.size(0).unwrap(), (w as u32, h as u32));
    let before = e.draw(&Edits::default(), false).unwrap();
    assert!(at(&before, 0.9, 0.5)[1] > at(&before, 0.1, 0.5)[1] + 40);
    let edits = looking(&e, Look { develop: Develop { exposure: -1.0, ..Default::default() }, ..Default::default() });
    assert!(at(&e.draw(&edits, false).unwrap(), 0.9, 0.5)[1] < at(&before, 0.9, 0.5)[1]);
    assert_eq!(open("b.jpg", &e.export(&edits, "jpg", 95).unwrap()).size(0).unwrap(), (w as u32, h as u32));
}

#[test]
fn a_layered_psd_in_cmyk_opens_as_it_looks() {
    let mut s = Session::new();
    s.execute("file.new", json!({"width": 200, "height": 100, "mode": "cmyk", "depth": 8, "background": "white"})).unwrap();
    s.execute("edit.fill", json!({"color": "#c0c0c0"})).unwrap();
    s.execute("layer.newAdjustmentLayer.brightnessContrast", json!({"brightness": -100})).unwrap();
    let psd = photocraft_io::export(&s.active().unwrap().doc, "psd", &Default::default()).unwrap().bytes;
    let mut e = open("a.psd", &psd);
    let dark = at(&e.draw(&Edits::default(), false).unwrap(), 0.5, 0.5);
    assert!(dark.iter().all(|v| (20..170).contains(v)), "{dark:?}");
    let edits = looking(&e, Look { develop: Develop { exposure: 2.0, ..Default::default() }, brightness: 50.0, ..Default::default() });
    assert!(at(&e.draw(&edits, false).unwrap(), 0.5, 0.5)[0] > dark[0]);
}

/// Set FOTOCARFT_TEST_FILES to a folder of real photos to open, edit and save each one.
#[test]
fn real_files_open_and_save() {
    let Ok(folder) = std::env::var("FOTOCARFT_TEST_FILES") else { return };
    for file in std::fs::read_dir(folder).unwrap().map(|f| f.unwrap().path()) {
        let name = file.file_name().unwrap().to_string_lossy().into_owned();
        let e = Editor::open(&name, &std::fs::read(&file).unwrap()).unwrap_or_else(|why| panic!("{name}: {why}"));
        let edits = looking(&e, Look { contrast: 20.0, ..Default::default() });
        let saved = open("b.jpg", &e.export(&edits, "jpg", 95).unwrap());
        assert_eq!(saved.size(0).unwrap(), e.size(0).unwrap(), "{name}");
        println!("{name}: {:?} {:?}", e.size(0).unwrap(), e.warnings());
    }
}

#[test]
fn broken_input_is_an_error() {
    assert!(Editor::open("a.jpg", b"not a photo").is_err());
    let mut e = open("a.png", &quarters(40, 40, "png"));
    let crop = Crop { x: 5.0, y: f64::NAN, width: 1.0, height: 1.0, angle: 0.0 };
    assert!(e.draw(&Edits { geometry: Geometry { crop: Some(crop), ..Default::default() }, ..Default::default() }, false).is_err());
}
