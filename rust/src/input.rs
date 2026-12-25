//! Pen, finger and mouse input.
//!
//! The Android event loop reports every contact as the same kind of touch and drops tilt, hover and the pen's button.
//! So the activity hands each reading over itself, and this module turns them into the events PhotoCraft expects:
//! the pen is a pointer with pressure and tilt, one finger is a pointer, two fingers pan, zoom and turn the view.

use egui::{Event, Modifiers, MouseWheelSource, MouseWheelUnit, PointerButton, Pos2, TouchDeviceId, TouchId, TouchPhase, pos2, vec2};
use photocraft_ui_egui::stylus::{PenSample, StylusFeed};

/// What touched the screen (`MotionEvent.getToolType`).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Tool {
    Finger,
    Pen,
    Eraser,
    Mouse,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Phase {
    Down,
    Move,
    Up,
    Cancel,
    Hover,
    HoverExit,
}

/// One reading, in pixels of the window.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Reading {
    pub tool: Tool,
    pub phase: Phase,
    pub id: i32,
    pub x: f32,
    pub y: f32,
    pub pressure: f32,
    /// 0 upright, π/2 flat on the screen.
    pub tilt: f32,
    /// The direction the pen leans to, clockwise from up.
    pub orientation: f32,
    /// The pen's button or the mouse's right button.
    pub secondary: bool,
    /// The mouse's wheel button.
    pub middle: bool,
    /// Milliseconds.
    pub time: u64,
}

/// What the activity reported since the last frame.
#[derive(Clone, Debug, PartialEq)]
pub enum Input {
    Pointer(Reading),
    /// Wheel lines, x and y.
    Wheel(f32, f32),
    Text(String),
    Key(egui::Key),
}

/// How long one finger waits for a second one before it presses, in milliseconds.
const SECOND_FINGER: u64 = 90;
/// How far one finger moves before it presses without waiting, in points.
const SLOP: f32 = 7.0;
/// Fingers that land this soon after the pen was near are the hand that holds it, in milliseconds.
const PALM: u64 = 500;

#[derive(Clone, Copy, Debug, PartialEq)]
struct Finger {
    id: i32,
    pos: Pos2,
}

#[derive(Clone, Copy, Debug, PartialEq)]
enum Press {
    None,
    /// One finger is down and has not pressed yet: a second one makes it a gesture.
    Waiting {
        id: i32,
        at: Pos2,
        since: u64,
    },
    /// This contact holds this button down.
    Held {
        id: i32,
        button: PointerButton,
    },
    /// Two or more fingers move the view until all are up.
    Gesture,
}

/// Turns readings into egui events.
#[derive(Debug)]
pub struct Translator {
    press: Press,
    fingers: Vec<Finger>,
    pen_seen: Option<u64>,
    pen_down: bool,
}

impl Default for Translator {
    fn default() -> Self {
        Self { press: Press::None, fingers: Vec::new(), pen_seen: None, pen_down: false }
    }
}

const DEVICE: TouchDeviceId = TouchDeviceId(1);

fn touch(id: i32, phase: TouchPhase, pos: Pos2) -> Event {
    Event::Touch { device_id: DEVICE, id: TouchId(id.unsigned_abs().into()), phase, pos, force: None }
}

/// The pen's lean as the browser's `tiltX` and `tiltY`, in degrees.
fn tilt_xy(tilt: f32, orientation: f32) -> (f32, f32) {
    let lean = tilt.clamp(0.0, std::f32::consts::FRAC_PI_2 - 0.001).tan();
    ((orientation.sin() * lean).atan().to_degrees(), (-orientation.cos() * lean).atan().to_degrees())
}

impl Translator {
    /// Adds the events of `inputs` to `events`. `scale` is pixels per point, `now` the clock of [`Reading::time`].
    /// Returns when it wants to be asked again: a finger is waiting for a second one.
    pub fn translate(&mut self, inputs: Vec<Input>, scale: f32, now: u64, modifiers: Modifiers, feed: &StylusFeed, events: &mut Vec<Event>) -> Option<u64> {
        for input in inputs {
            match input {
                Input::Pointer(reading) => self.pointer(reading, scale, modifiers, feed, events),
                Input::Wheel(x, y) => {
                    events.push(Event::MouseWheel { unit: MouseWheelUnit::Line, delta: vec2(x, y), phase: TouchPhase::Move, source: MouseWheelSource::Wheel, modifiers });
                }
                Input::Text(text) => events.push(Event::Text(text)),
                Input::Key(key) => {
                    for pressed in [true, false] {
                        events.push(Event::Key { key, physical_key: None, pressed, repeat: false, modifiers });
                    }
                }
            }
        }
        let Press::Waiting { since, .. } = self.press else { return None };
        let left = SECOND_FINGER.saturating_sub(now.saturating_sub(since));
        if left == 0 {
            self.press_waiting(modifiers, events);
            None
        } else {
            Some(left)
        }
    }

    fn pointer(&mut self, r: Reading, scale: f32, modifiers: Modifiers, feed: &StylusFeed, events: &mut Vec<Event>) {
        let pos = pos2(r.x / scale, r.y / scale);
        match r.tool {
            Tool::Finger => self.finger(r, pos, modifiers, feed, events),
            Tool::Pen | Tool::Eraser => {
                self.pen_seen = Some(r.time);
                self.drop_fingers(modifiers, events);
                let (tilt_x, tilt_y) = tilt_xy(r.tilt, r.orientation);
                let contact = matches!(r.phase, Phase::Down | Phase::Move);
                feed.set((r.phase != Phase::HoverExit && r.phase != Phase::Cancel).then_some(PenSample {
                    // A contact always marks a little: the first readings can come as 0.
                    pressure: if contact { r.pressure.clamp(0.01, 1.0) } else { 0.0 },
                    tilt_x,
                    tilt_y,
                    eraser: r.tool == Tool::Eraser,
                    ..Default::default()
                }));
                self.pen_down = contact;
                self.button_pointer(r, pos, modifiers, events);
                if r.phase == Phase::HoverExit {
                    events.push(Event::PointerGone);
                }
            }
            Tool::Mouse => {
                feed.set(None);
                self.button_pointer(r, pos, modifiers, events);
            }
        }
    }

    /// A pointer that presses at once: the pen or the mouse.
    fn button_pointer(&mut self, r: Reading, pos: Pos2, modifiers: Modifiers, events: &mut Vec<Event>) {
        events.push(Event::PointerMoved(pos));
        match r.phase {
            Phase::Down => {
                self.release(pos, modifiers, events);
                let button = if r.secondary {
                    PointerButton::Secondary
                } else if r.middle {
                    PointerButton::Middle
                } else {
                    PointerButton::Primary
                };
                events.push(Event::PointerButton { pos, button, pressed: true, modifiers });
                self.press = Press::Held { id: r.id, button };
            }
            Phase::Up | Phase::Cancel => self.release(pos, modifiers, events),
            Phase::Move | Phase::Hover | Phase::HoverExit => {}
        }
    }

    fn release(&mut self, pos: Pos2, modifiers: Modifiers, events: &mut Vec<Event>) {
        if let Press::Held { button, .. } = self.press {
            events.push(Event::PointerButton { pos, button, pressed: false, modifiers });
            self.press = Press::None;
        }
    }

    /// Presses for the finger that waited long enough, moved, or was a tap.
    fn press_waiting(&mut self, modifiers: Modifiers, events: &mut Vec<Event>) {
        if let Press::Waiting { id, at, .. } = self.press {
            events.push(Event::PointerMoved(at));
            events.push(Event::PointerButton { pos: at, button: PointerButton::Primary, pressed: true, modifiers });
            self.press = Press::Held { id, button: PointerButton::Primary };
        }
    }

    /// The pen takes over: fingers on the screen let go.
    fn drop_fingers(&mut self, modifiers: Modifiers, events: &mut Vec<Event>) {
        if self.fingers.is_empty() {
            return;
        }
        for finger in std::mem::take(&mut self.fingers) {
            events.push(touch(finger.id, TouchPhase::Cancel, finger.pos));
            if let Press::Held { id, .. } = self.press
                && id == finger.id
            {
                self.release(finger.pos, modifiers, events);
            }
        }
        if !matches!(self.press, Press::Held { .. }) {
            self.press = Press::None;
        }
    }

    /// The canvas takes a gesture of several fingers only with the pointer over it.
    fn point_at_gesture(&self, events: &mut Vec<Event>) {
        if self.press == Press::Gesture && self.fingers.len() > 1 {
            let sum = self.fingers.iter().fold(egui::Vec2::ZERO, |sum, finger| sum + finger.pos.to_vec2());
            events.push(Event::PointerMoved((sum / self.fingers.len() as f32).to_pos2()));
        }
    }

    fn finger(&mut self, r: Reading, pos: Pos2, modifiers: Modifiers, feed: &StylusFeed, events: &mut Vec<Event>) {
        match r.phase {
            Phase::Down => {
                let palm = self.pen_down || self.pen_seen.is_some_and(|seen| r.time.saturating_sub(seen) < PALM);
                if palm {
                    return;
                }
                feed.set(None);
                // A second finger while the first one already paints or drags is left out.
                if matches!(self.press, Press::Held { .. }) {
                    return;
                }
                self.fingers.push(Finger { id: r.id, pos });
                events.push(touch(r.id, TouchPhase::Start, pos));
                self.press = if self.fingers.len() == 1 { Press::Waiting { id: r.id, at: pos, since: r.time } } else { Press::Gesture };
                self.point_at_gesture(events);
            }
            Phase::Move => {
                let Some(finger) = self.fingers.iter_mut().find(|f| f.id == r.id) else { return };
                if finger.pos == pos {
                    return;
                }
                finger.pos = pos;
                events.push(touch(r.id, TouchPhase::Move, pos));
                self.point_at_gesture(events);
                if let Press::Waiting { id, at, .. } = self.press
                    && id == r.id
                    && at.distance(pos) > SLOP
                {
                    self.press_waiting(modifiers, events);
                }
                if matches!(self.press, Press::Held { id, .. } if id == r.id) {
                    events.push(Event::PointerMoved(pos));
                }
            }
            Phase::Up | Phase::Cancel => {
                let Some(at) = self.fingers.iter().position(|f| f.id == r.id) else { return };
                self.fingers.remove(at);
                if r.phase == Phase::Up && matches!(self.press, Press::Waiting { id, .. } if id == r.id) {
                    self.press_waiting(modifiers, events);
                }
                if matches!(self.press, Press::Held { id, .. } if id == r.id) {
                    self.release(pos, modifiers, events);
                    events.push(Event::PointerGone);
                }
                let phase = if r.phase == Phase::Up { TouchPhase::End } else { TouchPhase::Cancel };
                events.push(touch(r.id, phase, pos));
                if self.fingers.is_empty() {
                    if self.press == Press::Gesture {
                        events.push(Event::PointerGone);
                    }
                    self.press = Press::None;
                }
            }
            Phase::Hover | Phase::HoverExit => {}
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn reading(tool: Tool, phase: Phase, id: i32, x: f32, y: f32, time: u64) -> Input {
        Input::Pointer(Reading { tool, phase, id, x, y, pressure: 0.5, tilt: 0.0, orientation: 0.0, secondary: false, middle: false, time })
    }

    fn run(t: &mut Translator, inputs: Vec<Input>, now: u64) -> (Vec<Event>, Option<u64>) {
        let mut events = Vec::new();
        let wait = t.translate(inputs, 2.0, now, Modifiers::NONE, &StylusFeed::default(), &mut events);
        (events, wait)
    }

    fn presses(events: &[Event]) -> Vec<(PointerButton, bool)> {
        events.iter().filter_map(|e| if let Event::PointerButton { button, pressed, .. } = e { Some((*button, *pressed)) } else { None }).collect()
    }

    const PRIMARY: PointerButton = PointerButton::Primary;

    #[test]
    fn a_tap_with_one_finger_is_a_click() {
        let mut t = Translator::default();
        let (events, _) = run(&mut t, vec![reading(Tool::Finger, Phase::Down, 0, 20.0, 40.0, 0), reading(Tool::Finger, Phase::Up, 0, 20.0, 40.0, 30)], 30);
        assert_eq!(presses(&events), [(PRIMARY, true), (PRIMARY, false)]);
        assert!(events.contains(&Event::PointerMoved(pos2(10.0, 20.0))), "pixels become points");
    }

    #[test]
    fn a_resting_finger_presses_after_the_wait() {
        let mut t = Translator::default();
        let (events, wait) = run(&mut t, vec![reading(Tool::Finger, Phase::Down, 0, 20.0, 40.0, 0)], 10);
        assert_eq!((presses(&events), wait), (vec![], Some(80)));
        let (events, wait) = run(&mut t, vec![], 100);
        assert_eq!((presses(&events), wait), (vec![(PRIMARY, true)], None));
    }

    #[test]
    fn two_fingers_never_press() {
        let mut t = Translator::default();
        let (events, _) = run(
            &mut t,
            vec![
                reading(Tool::Finger, Phase::Down, 0, 20.0, 40.0, 0),
                reading(Tool::Finger, Phase::Down, 1, 200.0, 40.0, 40),
                reading(Tool::Finger, Phase::Move, 0, 10.0, 140.0, 60),
                reading(Tool::Finger, Phase::Move, 1, 300.0, 140.0, 60),
                reading(Tool::Finger, Phase::Up, 0, 10.0, 140.0, 200),
                reading(Tool::Finger, Phase::Move, 1, 400.0, 240.0, 300),
                reading(Tool::Finger, Phase::Up, 1, 400.0, 240.0, 400),
            ],
            500,
        );
        assert_eq!(presses(&events), []);
        assert_eq!(events.iter().filter(|e| matches!(e, Event::Touch { .. })).count(), 7);
    }

    #[test]
    fn the_pen_presses_at_once_and_its_hand_does_not() {
        let mut t = Translator::default();
        let (events, _) = run(
            &mut t,
            vec![
                reading(Tool::Pen, Phase::Hover, 0, 20.0, 40.0, 0),
                reading(Tool::Finger, Phase::Down, 1, 300.0, 340.0, 20),
                reading(Tool::Pen, Phase::Down, 0, 20.0, 40.0, 40),
                reading(Tool::Finger, Phase::Down, 2, 320.0, 340.0, 60),
                reading(Tool::Pen, Phase::Move, 0, 30.0, 40.0, 80),
                reading(Tool::Pen, Phase::Up, 0, 30.0, 40.0, 100),
            ],
            100,
        );
        assert_eq!(presses(&events), [(PRIMARY, true), (PRIMARY, false)]);
        assert!(!events.iter().any(|e| matches!(e, Event::Touch { .. })));
    }

    #[test]
    fn a_finger_lets_go_when_the_pen_comes() {
        let mut t = Translator::default();
        let down = vec![reading(Tool::Finger, Phase::Down, 1, 20.0, 40.0, 0), reading(Tool::Finger, Phase::Move, 1, 90.0, 40.0, 10)];
        assert_eq!(presses(&run(&mut t, down, 10).0), [(PRIMARY, true)]);
        let (events, _) = run(&mut t, vec![reading(Tool::Pen, Phase::Down, 0, 20.0, 40.0, 20)], 20);
        assert_eq!(presses(&events), [(PRIMARY, false), (PRIMARY, true)]);
    }

    #[test]
    fn the_pens_button_is_the_right_button() {
        let mut t = Translator::default();
        let Input::Pointer(down) = reading(Tool::Pen, Phase::Down, 0, 20.0, 40.0, 0) else { return };
        let (events, _) = run(&mut t, vec![Input::Pointer(Reading { secondary: true, ..down }), reading(Tool::Pen, Phase::Up, 0, 20.0, 40.0, 9)], 9);
        assert_eq!(presses(&events), [(PointerButton::Secondary, true), (PointerButton::Secondary, false)]);
    }

    #[test]
    fn pressure_and_tilt_reach_the_brush() {
        let feed = StylusFeed::default();
        let mut events = Vec::new();
        let r = Reading {
            tool: Tool::Pen,
            phase: Phase::Down,
            id: 0,
            x: 0.0,
            y: 0.0,
            pressure: 0.25,
            tilt: std::f32::consts::FRAC_PI_4,
            orientation: std::f32::consts::FRAC_PI_2,
            secondary: false,
            middle: false,
            time: 0,
        };
        Translator::default().translate(vec![Input::Pointer(r)], 1.0, 0, Modifiers::NONE, &feed, &mut events);
        let sample = feed.get().expect("a pen reading");
        assert!((sample.pressure - 0.25).abs() < 1e-4 && (sample.tilt_x - 45.0).abs() < 0.1 && sample.tilt_y.abs() < 0.1, "{sample:?}");
    }
}
