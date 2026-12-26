//! Android: the Java shell hands gamepads and fingers to Bevy through here.
#![allow(unsafe_code)]

use crate::input::Grip;
use bevy::input::gamepad::{
    GamepadConnection, GamepadConnectionEvent, GamepadRumbleRequest, RawGamepadAxisChangedEvent,
    RawGamepadButtonChangedEvent, RawGamepadEvent,
};
use bevy::input::keyboard::{Key, KeyboardInput};
use bevy::input::mouse::{MouseButtonInput, MouseMotion, MouseScrollUnit, MouseWheel};
use bevy::input::{ButtonState, InputSystems};
use bevy::prelude::*;
use bevy::window::{CursorMoved, PrimaryWindow, WindowEvent};
use std::ffi::c_void;
use std::sync::Mutex;
use std::sync::atomic::{AtomicI32, Ordering};

const BUTTONS: [GamepadButton; 17] = [
    GamepadButton::South,
    GamepadButton::East,
    GamepadButton::West,
    GamepadButton::North,
    GamepadButton::LeftTrigger,
    GamepadButton::RightTrigger,
    GamepadButton::LeftTrigger2,
    GamepadButton::RightTrigger2,
    GamepadButton::Select,
    GamepadButton::Start,
    GamepadButton::Mode,
    GamepadButton::LeftThumb,
    GamepadButton::RightThumb,
    GamepadButton::DPadUp,
    GamepadButton::DPadDown,
    GamepadButton::DPadLeft,
    GamepadButton::DPadRight,
];
const AXES: [GamepadAxis; 4] = [
    GamepadAxis::LeftStickX,
    GamepadAxis::LeftStickY,
    GamepadAxis::RightStickX,
    GamepadAxis::RightStickY,
];

/// Two pads: 0 is the screen, 1 is whatever Bluetooth or USB brings.
const PADS: usize = 2;

enum Event {
    Pad { pad: usize, buttons: u32, axes: [f32; 4], triggers: [f32; 2] },
    Look(Vec2),
    Pointer(Vec2),
    Click(bool),
    Scroll(f32),
    Text(char),
    Erase,
    Enter,
    Escape,
}

static QUEUE: Mutex<Vec<Event>> = Mutex::new(Vec::new());
/// 0: menus, the finger is the mouse. 1: the car has the input.
static SCENE: AtomicI32 = AtomicI32::new(0);
/// Strength in the upper half (0..=255), milliseconds in the lower.
static RUMBLE: AtomicI32 = AtomicI32::new(0);

fn push(event: Event) {
    if let Ok(mut queue) = QUEUE.lock() {
        // Nobody reads while the game is in the background.
        if queue.len() < 2048 {
            queue.push(event);
        }
    }
}

#[derive(Default)]
struct Pads {
    entity: [Option<Entity>; PADS],
    buttons: [u32; PADS],
}

fn feed(
    mut commands: Commands,
    mut pads: Local<Pads>,
    mut raw: MessageWriter<RawGamepadEvent>,
    mut connections: MessageWriter<GamepadConnectionEvent>,
    mut motion: MessageWriter<MouseMotion>,
    mut moved: MessageWriter<CursorMoved>,
    mut clicks: MessageWriter<MouseButtonInput>,
    mut wheel: MessageWriter<MouseWheel>,
    mut keys: MessageWriter<KeyboardInput>,
    mut all: MessageWriter<WindowEvent>,
    mut windows: Query<(Entity, &mut Window), With<PrimaryWindow>>,
) {
    let Ok((window, mut frame)) = windows.single_mut() else {
        return;
    };
    let events = QUEUE.lock().map(|mut q| std::mem::take(&mut *q)).unwrap_or_default();
    for event in events {
        match event {
            Event::Pad { pad, buttons, axes, triggers } => {
                let entity = match pads.entity[pad] {
                    Some(entity) => entity,
                    None => {
                        let entity = commands.spawn_empty().id();
                        let name = ["Touch screen", "Android gamepad"][pad].to_owned();
                        let connection = GamepadConnectionEvent::new(
                            entity,
                            GamepadConnection::Connected {
                                name,
                                vendor_id: None,
                                product_id: None,
                            },
                        );
                        connections.write(connection.clone());
                        raw.write(RawGamepadEvent::Connection(connection));
                        pads.entity[pad] = Some(entity);
                        entity
                    }
                };
                for (i, button) in BUTTONS.into_iter().enumerate() {
                    let down = buttons & (1 << i) != 0;
                    let analog = match button {
                        GamepadButton::LeftTrigger2 => Some(triggers[0]),
                        GamepadButton::RightTrigger2 => Some(triggers[1]),
                        _ => None,
                    };
                    let value = analog.unwrap_or(0.0).max(if down { 1.0 } else { 0.0 });
                    if analog.is_some() || down != (pads.buttons[pad] & (1 << i) != 0) {
                        raw.write(RawGamepadEvent::Button(RawGamepadButtonChangedEvent::new(
                            entity, button, value,
                        )));
                    }
                }
                pads.buttons[pad] = buttons;
                for (axis, value) in AXES.into_iter().zip(axes) {
                    raw.write(RawGamepadEvent::Axis(RawGamepadAxisChangedEvent::new(
                        entity, axis, value,
                    )));
                }
            }
            Event::Look(delta) => {
                let event = MouseMotion { delta };
                motion.write(event);
                all.write(WindowEvent::MouseMotion(event));
            }
            Event::Pointer(at) => {
                let position = at / frame.scale_factor();
                frame.set_physical_cursor_position(Some(at.as_dvec2()));
                let event = CursorMoved { window, position, delta: None };
                moved.write(event.clone());
                all.write(WindowEvent::CursorMoved(event));
            }
            Event::Click(down) => {
                let event = MouseButtonInput {
                    button: MouseButton::Left,
                    state: if down { ButtonState::Pressed } else { ButtonState::Released },
                    window,
                };
                clicks.write(event);
                all.write(WindowEvent::MouseButtonInput(event));
            }
            Event::Scroll(lines) => {
                let event = MouseWheel {
                    unit: MouseScrollUnit::Pixel,
                    x: 0.0,
                    y: lines,
                    window,
                    phase: bevy::input::touch::TouchPhase::Moved,
                };
                wheel.write(event);
                all.write(WindowEvent::MouseWheel(event));
            }
            Event::Text(c) => {
                let text = c.to_string();
                for state in [ButtonState::Pressed, ButtonState::Released] {
                    let event = KeyboardInput {
                        key_code: KeyCode::Unidentified(
                            bevy::input::keyboard::NativeKeyCode::Unidentified,
                        ),
                        logical_key: Key::Character(text.as_str().into()),
                        state,
                        text: (state == ButtonState::Pressed).then(|| text.as_str().into()),
                        repeat: false,
                        window,
                    };
                    keys.write(event.clone());
                    all.write(WindowEvent::KeyboardInput(event));
                }
            }
            Event::Erase => tap(&mut keys, &mut all, window, KeyCode::Backspace, Key::Backspace),
            Event::Enter => tap(&mut keys, &mut all, window, KeyCode::Enter, Key::Enter),
            Event::Escape => tap(&mut keys, &mut all, window, KeyCode::Escape, Key::Escape),
        }
    }
}

fn tap(
    keys: &mut MessageWriter<KeyboardInput>,
    all: &mut MessageWriter<WindowEvent>,
    window: Entity,
    key_code: KeyCode,
    logical_key: Key,
) {
    for state in [ButtonState::Pressed, ButtonState::Released] {
        let event = KeyboardInput {
            key_code,
            logical_key: logical_key.clone(),
            state,
            text: None,
            repeat: false,
            window,
        };
        keys.write(event.clone());
        all.write(WindowEvent::KeyboardInput(event));
    }
}

fn tell(grip: Res<Grip>, mut rumbles: MessageReader<GamepadRumbleRequest>) {
    SCENE.store(i32::from(grip.is_held()), Ordering::Relaxed);
    for request in rumbles.read() {
        if let GamepadRumbleRequest::Add { intensity, duration, .. } = request {
            let strength = intensity.strong_motor.max(intensity.weak_motor);
            let strength = (strength.clamp(0.0, 1.0) * 255.0) as i32;
            let millis = duration.as_millis().min(2000) as i32;
            RUMBLE.store((strength << 16) | millis, Ordering::Relaxed);
        }
    }
}

pub fn plugin(app: &mut App) {
    app.add_systems(PreUpdate, feed.before(InputSystems))
        .add_systems(Last, tell);
}

// Called by `dev.rugburn.android.Bridge`. The first two arguments are the JNI environment and class.

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_rugburn_android_Bridge_pad(
    _env: *mut c_void,
    _class: *mut c_void,
    pad: i32,
    buttons: i32,
    lx: f32,
    ly: f32,
    rx: f32,
    ry: f32,
    lt: f32,
    rt: f32,
) {
    push(Event::Pad {
        pad: (pad.max(0) as usize).min(PADS - 1),
        buttons: buttons as u32,
        axes: [lx, ly, rx, ry],
        triggers: [lt, rt],
    });
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_rugburn_android_Bridge_look(
    _env: *mut c_void,
    _class: *mut c_void,
    x: f32,
    y: f32,
) {
    push(Event::Look(Vec2::new(x, y)));
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_rugburn_android_Bridge_pointer(
    _env: *mut c_void,
    _class: *mut c_void,
    x: f32,
    y: f32,
) {
    push(Event::Pointer(Vec2::new(x, y)));
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_rugburn_android_Bridge_click(
    _env: *mut c_void,
    _class: *mut c_void,
    down: u8,
) {
    push(Event::Click(down != 0));
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_rugburn_android_Bridge_scroll(
    _env: *mut c_void,
    _class: *mut c_void,
    pixels: f32,
) {
    push(Event::Scroll(pixels));
}

/// A code point; 8 erases, 10 confirms, 27 goes back.
#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_rugburn_android_Bridge_key(
    _env: *mut c_void,
    _class: *mut c_void,
    code: i32,
) {
    match code {
        8 => push(Event::Erase),
        10 => push(Event::Enter),
        27 => push(Event::Escape),
        _ => {
            if let Some(c) = char::from_u32(code as u32) {
                push(Event::Text(c));
            }
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_rugburn_android_Bridge_scene(
    _env: *mut c_void,
    _class: *mut c_void,
) -> i32 {
    SCENE.load(Ordering::Relaxed)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_rugburn_android_Bridge_rumble(
    _env: *mut c_void,
    _class: *mut c_void,
) -> i32 {
    RUMBLE.swap(0, Ordering::Relaxed)
}
