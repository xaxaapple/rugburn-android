//! Tells the DualSense helper (app/src/main/cpp/dshelper.cpp) what the car goes through. The helper
//! runs as root, started here through `su`, only when the player has asked for it in the launcher.

use crate::input::{ActivePad, Grip};
use bevy::prelude::*;
use core_sim::prelude::*;
use std::io::{BufRead, BufReader, Write};
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{Receiver, SyncSender, sync_channel};

/// The helper has the controller in hand: then Android's rumble for it has to stay quiet.
static READY: AtomicBool = AtomicBool::new(false);

pub fn ready() -> bool {
    READY.load(Ordering::Relaxed)
}

#[derive(Resource)]
struct Link(SyncSender<String>);

fn serve(lines: Receiver<String>, program: String, gain: String, strength: String) {
    let spawned = ["su", "/system/bin/su"].iter().find_map(|su| {
        Command::new(su)
            .arg("-c")
            .arg(format!("'{program}' {gain} {strength}"))
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .spawn()
            .ok()
    });
    let Some(mut child) = spawned else {
        warn!("dualsense: no root here (su could not be started)");
        return;
    };
    let (Some(mut pipe), Some(answers)) = (child.stdin.take(), child.stdout.take()) else {
        return;
    };
    std::thread::spawn(move || {
        for line in BufReader::new(answers).lines().map_while(Result::ok) {
            info!("dualsense: {line}");
            if line.starts_with("ready") {
                READY.store(true, Ordering::Relaxed);
            } else if line.starts_with("lost") || line.starts_with("nopad") {
                READY.store(false, Ordering::Relaxed);
            }
        }
        READY.store(false, Ordering::Relaxed);
        info!("dualsense: helper gone (was root granted to the game?)");
    });
    for line in lines {
        if pipe.write_all(line.as_bytes()).is_err() {
            break;
        }
    }
    drop(pipe);
    let _ = child.wait();
}

/// The car whose driver holds the pad.
#[derive(Clone, Copy)]
struct Body {
    slot: SlotId,
    mass: f32,
    position: Vec3,
    right: Vec3,
}

impl Body {
    /// -1 left of the car, 1 right of it.
    fn side(&self, point: Vec3) -> f32 {
        (point - self.position).normalize_or_zero().dot(self.right)
    }
}

/// The same events as the rumble of `input/rumble.rs`, by name, with strength and side.
fn event(cue: &FxCue, body: &Body) -> Option<(&'static str, f32, f32)> {
    let own = body.slot;
    let share = |low: f32, high: f32, x: f32| ((x - low) / (high - low)).clamp(0.0, 1.0);
    Some(match *cue {
        FxCue::Fired { slot, weapon, .. } if slot == own => {
            let kind = match weapon {
                DamageSource::Primary(PrimaryWeapon::NailGatling) => "nail",
                DamageSource::Primary(PrimaryWeapon::Mortar) => "mortar",
                DamageSource::Primary(PrimaryWeapon::RailZapper) => "rail",
                DamageSource::Primary(PrimaryWeapon::Torch) => "torch",
                DamageSource::Primary(PrimaryWeapon::SawLauncher) => "saw",
                _ => "shot",
            };
            (kind, 1.0, 0.0)
        }
        FxCue::Hit { victim, amount, .. } if victim == own => ("hit", 0.35 + 0.65 * share(0.0, 45.0, amount), 0.0),
        FxCue::Ram { a, b, point, strength, .. } if a == own || b == Some(own) => {
            ("ram", share(1.5, 25.0, strength / body.mass.max(1.0)), body.side(point))
        }
        FxCue::Landed { slot, speed, .. } if slot == own => ("land", share(8.0, 45.0, speed), 0.0),
        FxCue::Explosion { point, radius, .. } => {
            let near = 1.0 - share(radius * 0.7, radius * 3.0 + 20.0, body.position.distance(point));
            ("boom", near * near, body.side(point))
        }
        FxCue::Wrecked { slot, .. } if slot == own => ("wreck", 1.0, 0.0),
        FxCue::Boosted { slot, .. } if slot == own => ("boost", 1.0, 0.0),
        FxCue::TirePopped { slot, .. } if slot == own => ("tire", 1.0, 0.0),
        FxCue::PickedUp { slot, .. } if slot == own => ("pickup", 1.0, 0.0),
        FxCue::LockOn { target, .. } if target == own => ("lock", 1.0, 0.0),
        FxCue::Announce(Announcement::Countdown(_)) => ("tick", 1.0, 0.0),
        FxCue::Announce(Announcement::Go) => ("go", 1.0, 0.0),
        FxCue::Crushed { victim, .. } if victim == own => ("crush", 1.0, 0.0),
        FxCue::Ignited { slot, .. } if slot == own => ("ignite", 1.0, 0.0),
        FxCue::EmpPulse { point, radius, .. } => {
            let near = 1.0 - share(radius * 0.5, radius * 1.5, body.position.distance(point));
            ("emp", near, body.side(point))
        }
        FxCue::PropBroken { point, .. } => ("break", 1.0 - share(2.0, 9.0, body.position.distance(point)), body.side(point)),
        _ => return None,
    })
    .filter(|(_, strength, _)| *strength > 0.02)
}

type Car = (
    &'static Vehicle,
    &'static VehicleStats,
    &'static VehicleState,
    &'static Wheels,
    &'static Loadout,
    &'static DriveInput,
    &'static Transform,
    Option<&'static PrimaryState>,
    Option<&'static SecondaryState>,
);

/// The line the helper's `parse_car` reads.
fn picture((vehicle, stats, state, wheels, loadout, input, _, primary, secondary): (
    &Vehicle,
    &VehicleStats,
    &VehicleState,
    &Wheels,
    &Loadout,
    &DriveInput,
    &Transform,
    Option<&PrimaryState>,
    Option<&SecondaryState>,
)) -> String {
    let specs = vehicle.shell.spec().wheels;
    let weapon = match loadout.primary {
        PrimaryWeapon::NailGatling => 0,
        PrimaryWeapon::Mortar => 1,
        PrimaryWeapon::RailZapper => 2,
        PrimaryWeapon::Torch => 3,
        PrimaryWeapon::SawLauncher => 4,
    };
    let mut line = format!(
        "S {:.2} {:.3} {} {:.2} {:.2} {:.2} {} {:.2} {} {:.2} {:.2} {} {:.2} {} {:.2} {weapon} {:.2} {}",
        state.speed.abs(),
        (state.speed.abs() / stats.top_speed.max(1.0)).min(1.0),
        if state.speed < 0.0 { -1 } else { 1 },
        input.throttle.max(0.0),
        (-input.throttle).max(0.0),
        state.rpm,
        state.gear,
        state.shift,
        u8::from(state.boosting),
        state.air_time,
        state.heat,
        u8::from(state.overheated),
        state.skid,
        u8::from(primary.is_some_and(|p| p.firing)),
        primary.map_or(0.0, |p| p.charge),
        secondary.map_or(0.0, |s| s.lock_progress),
        specs.len(),
    );
    for (wheel, spec) in wheels.each.iter().zip(specs) {
        use std::fmt::Write;
        let _ = write!(
            line,
            " {} {} {:.2} {:.2} {:.3} {}",
            u8::from(wheel.contact),
            wheel.surface as u8,
            wheel.slip,
            wheel.load,
            wheel.compression / spec.travel.max(0.01),
            if spec.pos.x < -0.05 {
                -1
            } else if spec.pos.x > 0.05 {
                1
            } else {
                0
            },
        );
    }
    line.push('\n');
    line
}

fn tell(
    link: Res<Link>,
    grip: Res<Grip>,
    pad: Res<ActivePad>,
    seat: Query<&Combatant, With<LocalPlayer>>,
    cars: Query<Car, With<LocalVehicle>>,
    mut last: Local<Option<Body>>,
    mut cues: MessageReader<FxCue>,
    mut was_live: Local<bool>,
) {
    let car = cars.single().ok();
    if let (Ok(seat), Some((_, stats, _, _, _, _, at, _, _))) = (seat.single(), car) {
        *last = Some(Body {
            slot: seat.slot,
            mass: stats.mass,
            position: at.translation,
            right: at.rotation * Vec3::X,
        });
    }
    let live = grip.is_held() && !crate::android::touching() && pad.in_use().is_some();
    if !live {
        cues.clear();
        if *was_live {
            let _ = link.0.try_send("Z\n".into());
        }
        *was_live = false;
        return;
    }
    *was_live = true;
    // The car is gone by the time its own wreck is announced, so the last one counts.
    if let Some(body) = *last {
        for (kind, strength, side) in cues.read().filter_map(|cue| event(cue, &body)) {
            let _ = link.0.try_send(format!("E {kind} {strength:.2} {side:.2}\n"));
        }
    }
    let _ = link.0.try_send(car.map_or_else(|| "Z\n".into(), picture));
}

pub fn plugin(app: &mut App) {
    // "program gain strength", set by GameActivity when the launcher's switch is on.
    let Ok(wanted) = std::env::var("RUGBURN_DUALSENSE") else {
        return;
    };
    let mut parts = wanted.split('\n').map(str::to_owned);
    let (Some(program), Some(gain), Some(strength)) = (parts.next(), parts.next(), parts.next()) else {
        return;
    };
    // A full pipe must never hold up the game, so lines that do not fit are dropped.
    let (sender, lines) = sync_channel(64);
    std::thread::spawn(move || serve(lines, program, gain, strength));
    app.insert_resource(Link(sender)).add_systems(PostUpdate, tell);
}
