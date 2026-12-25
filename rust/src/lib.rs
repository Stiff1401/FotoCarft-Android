//! FotoCraft: PhotoCraft's own interface on an Android tablet.
//!
//! The whole interface and engine are PhotoCraft's ([`photocraft_ui_egui::PhotocraftApp`]), as in its desktop and
//! browser apps. This crate is the shell around it: files, pen and fingers, the screen keyboard and the start-up.

pub mod input;
pub mod shell;

#[cfg(target_os = "android")]
mod android;
