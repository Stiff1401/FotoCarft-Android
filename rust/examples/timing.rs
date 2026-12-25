//! Times what a person waits for: `cargo run --release --example timing photo.jpg`
use fotocarft::Editor;
use fotocarft::edits::{Develop, Edits, Levels, Look};
use std::time::Instant;

fn main() {
    let path = std::env::args().nth(1).expect("the path of a photo");
    let bytes = std::fs::read(&path).expect("a readable file");
    let start = Instant::now();
    let mut e = Editor::open(&path, &bytes).expect("a photo");
    println!("open {:?}: {:?}", e.size(0), start.elapsed());
    let light = |v| Look { develop: Develop { exposure: v, ..Default::default() }, ..Default::default() };
    let full = |v| Look {
        develop: Develop { exposure: v, shadows: 40.0, highlights: -40.0, clarity: 20.0, texture: 20.0, dehaze: 10.0, sharpen_amount: 60.0, noise_luminance: 20.0, ..Default::default() },
        levels: Levels { in_black: 5.0, ..Default::default() },
        ..Default::default()
    };
    let layer = e.first_layer().expect("a layer");
    for (name, look) in [("exposure", light as fn(f32) -> Look), ("everything", full)] {
        let edits = |v| Edits { looks: [(layer, look(v))].into(), ..Default::default() };
        for draft in [true, false] {
            e.draw(&edits(0.1), draft).expect("a picture");
            let start = Instant::now();
            e.draw(&edits(0.2), draft).expect("a picture");
            println!("{name}, draft {draft}: {:?}", start.elapsed());
        }
        let start = Instant::now();
        e.export(&edits(0.2), "jpg", 95).expect("a file");
        println!("{name}, save: {:?}", start.elapsed());
    }
    let mut revision = 0;
    for (name, action) in [
        ("heal", r#"{"do": "stroke", "tool": "heal", "points": [[0.4, 0.4], [0.42, 0.42]], "size": 0.02, "hardness": 0.5, "opacity": 1}"#),
        ("remove", r#"{"do": "stroke", "tool": "remove", "points": [[0.4, 0.4], [0.45, 0.45]], "size": 0.04, "hardness": 0.5, "opacity": 1}"#),
        ("subject", r#"{"do": "select", "shape": "subject", "mode": "replace"}"#),
        ("quick", r#"{"do": "select", "shape": "quick", "points": [[0.4, 0.4], [0.5, 0.5]], "size": 0.04, "mode": "replace"}"#),
        ("copy", r#"{"do": "editSelection"}"#),
        ("paint", r##"{"do": "stroke", "tool": "paint", "points": [[0.1, 0.1], [0.9, 0.9]], "size": 0.02, "hardness": 0.5, "opacity": 1, "color": "#ff0000"}"##),
    ] {
        let step = serde_json::from_str(&format!(r#"{{"layer": {layer}, "action": {action}}}"#)).expect("a step");
        let start = Instant::now();
        let done = e.apply(&Edits { revision, ..Default::default() }, &step, &[]).expect("a revision");
        let taken = start.elapsed();
        revision = done.revision;
        e.draw(&Edits { revision, ..Default::default() }, false).expect("a picture");
        println!("{name}: {taken:?}, shown after {:?}", start.elapsed());
    }
}
