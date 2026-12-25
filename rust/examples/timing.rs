//! Times what a person waits for: `cargo run --release --example timing photo.jpg`
use fotocarft::Editor;
use fotocarft::edits::{Develop, Edits, Levels};
use std::time::Instant;

fn main() {
    let path = std::env::args().nth(1).expect("the path of a photo");
    let bytes = std::fs::read(&path).expect("a readable file");
    let start = Instant::now();
    let mut e = Editor::open(&path, &bytes).expect("a photo");
    println!("open {:?}: {:?}", e.size(), start.elapsed());
    let light = |v| Edits { develop: Develop { exposure: v, ..Default::default() }, ..Default::default() };
    let full = |v| Edits {
        develop: Develop { exposure: v, shadows: 40.0, highlights: -40.0, clarity: 20.0, texture: 20.0, dehaze: 10.0, sharpen_amount: 60.0, noise_luminance: 20.0, ..Default::default() },
        levels: Levels { in_black: 5.0, ..Default::default() },
        ..Default::default()
    };
    for (name, edits) in [("exposure", light as fn(f32) -> Edits), ("everything", full)] {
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
}
