#!/usr/bin/env python3
"""Turns a clean checkout of rug-burn into the Android build. Usage: apply.py <checkout>

Every replacement must match exactly once, so a changed upstream fails loudly."""
import json, os, pathlib, shutil, subprocess, sys

HERE = pathlib.Path(__file__).resolve().parent
ROOT = pathlib.Path(sys.argv[1]).resolve()


def edit(path, old, new):
    p = ROOT / path
    text = p.read_text()
    if text.count(old) != 1:
        sys.exit(f"{path}: expected one match, found {text.count(old)}: {old!r}")
    p.write_text(text.replace(old, new))


client = "crates/game_client/Cargo.toml"
edit(client, '[[bin]]\nname = "rug_burn"',
     '[lib]\nname = "rugburn"\npath = "src/main.rs"\ncrate-type = ["cdylib"]\n\n[[bin]]\nname = "rug_burn"')
edit(client, '"3d", "ui", "x11", "wayland", "system_clipboard"', '"3d", "ui", "android-game-activity"')
edit(client, 'arboard = { version = "3.6", default-features = false, features = ["wayland-data-control"] }\n', '')
edit("crates/render_rt/Cargo.toml", '    "x11",\n    "wayland",\n', '')

shutil.copy(HERE / "android.rs", ROOT / "crates/game_client/src/android.rs")
shutil.copy(HERE / "dualsense.rs", ROOT / "crates/game_client/src/dualsense.rs")
main = "crates/game_client/src/main.rs"
edit(main, "mod app;\n", "#[cfg(target_os = \"android\")]\nmod android;\n#[cfg(target_os = \"android\")]\nmod dualsense;\nmod app;\n")
with open(ROOT / main, "a") as f:
    f.write('''
/// Where GameActivity enters. The Java side has set the environment before loading us.
#[cfg(target_os = "android")]
#[allow(unsafe_code)]
#[unsafe(no_mangle)]
fn android_main(android_app: bevy::android::android_activity::AndroidApp) {
    let _ = bevy::android::ANDROID_APP.set(android_app);
    let report = std::env::var("RUGBURN_CRASH").unwrap_or_default();
    let usual = std::panic::take_hook();
    std::panic::set_hook(Box::new(move |panic| {
        usual(panic);
        let _ = std::fs::write(&report, panic.to_string());
    }));
    let given = std::env::var("RUGBURN_ARGS").unwrap_or_default();
    let given: Vec<&str> = given.lines().filter(|l| !l.is_empty()).collect();
    let args = <cli::Args as argh::FromArgs>::from_args(&["rug_burn"], &given)
        .or_else(|_| <cli::Args as argh::FromArgs>::from_args(&["rug_burn"], &[]));
    let Ok(args) = args else {
        std::process::exit(2);
    };
    let mut app = app::build(args);
    app.add_plugins(android::plugin);
    let ended = app.run();
    std::process::exit(i32::from(!ended.is_success()));
}
''')

# A phone GPU reports itself as "integrated" and unknown; rate it honestly, so that automatic
# settings still use the rays when the player asks the game to choose.
edit("crates/render_rt/src/settings.rs",
     "if !capabilities.ray_queries || capabilities.integrated {",
     "if !capabilities.ray_queries || (capabilities.integrated && !cfg!(target_os = \"android\")) {")

# Android has no pointer to lock; asking every quarter second only fills the log.
edit("crates/game_client/src/input/grip.rs",
     "    let Ok(mut cursor) = cursors.single_mut() else {",
     "    if cfg!(target_os = \"android\") {\n        return;\n    }\n    let Ok(mut cursor) = cursors.single_mut() else {")

# A phone is small and dense: 2340x1080 at density 3 wants a scale of 0.33, below upstream's
# floor of 0.5, which cut the bottom off every menu.
layout = "crates/game_client/src/ui/layout.rs"
edit(layout, "const MIN_SCALE: f32 = 0.5;",
     "const MIN_SCALE: f32 = if cfg!(target_os = \"android\") { 0.25 } else { 0.5 };")
# The screens that can take it are drawn a little larger: the settings scroll, the main menu has a
# smaller logo, and the instruments of a match sit in the corners.
edit(layout, "    mut metrics: ResMut<ViewMetrics>,\n) {",
     """    mut metrics: ResMut<ViewMetrics>,
    scopes: Query<&Name, With<NavScope>>,
    home: Option<Res<State<crate::state::MenuPage>>>,
    view: Option<Res<State<crate::state::MatchView>>>,
    pause: Option<Res<State<crate::state::PauseState>>>,
) {""")
edit(layout, "    let wanted = (logical.y / DESIGN_HEIGHT)\n",
     """    let height = if !cfg!(target_os = "android") {
        DESIGN_HEIGHT
    } else if scopes.iter().any(|name| name.as_str() == "Settings") {
        900.0
    } else if view.is_some_and(|v| *v.get() == crate::state::MatchView::Driving)
        && !pause.is_some_and(|p| *p.get() == crate::state::PauseState::Paused)
    {
        900.0
    } else if home.is_some_and(|p| *p.get() == crate::state::MenuPage::Home) {
        980.0
    } else {
        DESIGN_HEIGHT
    };
    let wanted = (logical.y / height)
""")
edit("crates/game_client/src/menus/home.rs", "const LETTERS: f32 = 184.0;",
     "const LETTERS: f32 = if cfg!(target_os = \"android\") { 140.0 } else { 184.0 };")

# Russian on a Russian phone: the game draws its words in three ways, and each asks first.
for name, to in (("i18n.rs", "i18n.rs"), ("ru.txt", "ru.txt")):
    shutil.copy(HERE / name, ROOT / "crates/game_client/src" / to)
edit("crates/game_client/src/main.rs", "mod android;\n", "mod android;\nmod i18n;\n")
edit("crates/game_client/src/ui/art/sticker.rs", "Shape::text(&self.text, ",
     "Shape::text(&crate::i18n::tr(&self.text), ")
ink = "crates/game_client/src/hud/ink/mod.rs"
edit(ink, """        paint: Paint,
    ) -> f32 {
        let width = self.width(text, size, face);""", """        paint: Paint,
    ) -> f32 {
        let text = &*crate::i18n::tr(text);
        let width = self.width(text, size, face);""")
edit(ink, """    pub fn width(&mut self, text: &str, size: f32, face: Face) -> f32 {
""", """    pub fn width(&mut self, text: &str, size: f32, face: Face) -> f32 {
        let text = crate::i18n::tr(text);
""")
edit("crates/game_client/src/hud/ink/atlas.rs", "(' '..='~').map(move |letter| (face, letter))",
     "(' '..='~').chain('А'..='я').chain(['Ё', 'ё']).map(move |letter| (face, letter))")

# The instruments, out from under the thumbs: the radar goes to the top left, and the dial, the
# damage and the weapons gather, a little smaller, in the free middle of the lower edge.
PHONE = 'cfg!(target_os = "android")'
hud = "crates/game_client/src/hud/"
edit(hud + "radar.rs", "let mut corner = canvas.instrument(Anchor::BottomLeft);",
     f"""let mut whole = canvas.instrument(if {PHONE} {{ Anchor::TopLeft }} else {{ Anchor::BottomLeft }});
    let mut corner = whole.at(Vec2::Y * if {PHONE} {{ 244.0 }} else {{ 0.0 }});""")
edit(hud + "silhouette/mod.rs", "let mut corner = canvas.instrument(Anchor::BottomLeft);",
     f"""let phone = {PHONE};
    let mut whole = canvas.instrument(if phone {{ Anchor::Bottom }} else {{ Anchor::BottomLeft }});
    let mut moved = whole.at(Vec2::X * if phone {{ -322.0 - LEFT * 0.8 }} else {{ 0.0 }});
    let mut corner = moved.sized(if phone {{ 0.8 }} else {{ 1.0 }});""")
edit(hud + "dial.rs", """let mut corner = canvas.instrument(Anchor::BottomRight);
    let mut pen = corner.at(Vec2::splat(-RADIUS - 10.0));""",
     f"""let phone = {PHONE};
    let mut corner = canvas.instrument(if phone {{ Anchor::Bottom }} else {{ Anchor::BottomRight }});
    let mut moved = corner.at(if phone {{
        Vec2::new(0.0, -(RADIUS + 10.0) * 0.8)
    }} else {{
        Vec2::splat(-RADIUS - 10.0)
    }});
    let mut pen = moved.sized(if phone {{ 0.8 }} else {{ 1.0 }});""")
edit(hud + "weapons.rs", """let mut corner = canvas.instrument(Anchor::BottomRight);
    let mut pen = corner.at(if minimal {
        Vec2::new(0.0, -92.0)
    } else {
        Vec2::new(RIGHT, 0.0)
    });""", f"""let phone = {PHONE};
    let mut corner = canvas.instrument(if phone {{ Anchor::Bottom }} else {{ Anchor::BottomRight }});
    let mut moved = corner.at(match (phone, minimal) {{
        (true, _) => Vec2::new(320.0, 0.0),
        (false, true) => Vec2::new(0.0, -92.0),
        (false, false) => Vec2::new(RIGHT, 0.0),
    }});
    let mut pen = moved.sized(if phone {{ 0.8 }} else {{ 1.0 }});""")
edit(hud + "status.rs", "let height = -52.0 - canvas.stage.above_plates(width + PITCH);",
     f"""let height = if {PHONE} {{
        -245.0
    }} else {{
        -52.0 - canvas.stage.above_plates(width + PITCH)
    }};""")

# A touch player has no letters to press: the key cap shows the sign of the button on the glass.
hints = hud + "hints.rs"
edit(hints, "    bindings.hint(control, device)\n", """    #[cfg(target_os = "android")]
    if device == Device::Pad && crate::android::touching() {
        match control {
            Control::Flip => return Some("@F".into()),
            Control::FirePrimary => return Some("@G".into()),
            _ => {}
        }
    }
    bindings.hint(control, device)
""")
edit(hints, "    pen.text(key, area.center(), KEY, Face::Bold, Align::Center, letter);\n",
     """    let at = area.center();
    match key {
        // The arrow that turns a car over.
        "@F" => {
            pen.arc(at, 10.0, 4.0, -60.0, 290.0, None, letter);
            pen.disc(at + Vec2::new(6.0, -9.0), 4.0, letter);
        }
        // The crosshair.
        "@G" => {
            pen.arc(at, 9.0, 3.0, 0.0, 360.0, None, letter);
            pen.line(at - Vec2::X * 14.0, at + Vec2::X * 14.0, 3.0, letter);
            pen.line(at - Vec2::Y * 14.0, at + Vec2::Y * 14.0, 3.0, letter);
        }
        _ => {
            pen.text(key, at, KEY, Face::Bold, Align::Center, letter);
        }
    }
""")

# Turnip: wgpu takes its entry point from the library that libadrenotools opened.
meta = json.loads(subprocess.check_output(
    ["cargo", "metadata", "--format-version", "1"], cwd=ROOT))
hal = [p for p in meta["packages"] if p["name"] == "wgpu-hal"]
if len(hal) != 1:
    sys.exit("expected exactly one wgpu-hal")
dest = ROOT / "vendor/wgpu-hal"
shutil.copytree(pathlib.Path(hal[0]["manifest_path"]).parent, dest)
edit("vendor/wgpu-hal/src/vulkan/instance.rs",
     '#[cfg(not(target_env = "ohos"))]\n            let loaded = ash::Entry::load();',
     '''#[cfg(not(target_env = "ohos"))]
            let loaded = match custom_driver_entry() {
                Some(entry) => Ok(entry),
                None => ash::Entry::load(),
            };''')
with open(dest / "src/vulkan/instance.rs", "a") as f:
    f.write('''
/// `RUGBURN_VK_HANDLE` is a `dlopen` handle of a Vulkan loader with a custom driver behind it.
fn custom_driver_entry() -> Option<ash::Entry> {
    #[cfg(target_os = "android")]
    {
        unsafe extern "C" {
            fn dlsym(
                handle: *mut core::ffi::c_void,
                name: *const core::ffi::c_char,
            ) -> *mut core::ffi::c_void;
        }
        let handle: usize = std::env::var("RUGBURN_VK_HANDLE").ok()?.parse().ok()?;
        let symbol = unsafe { dlsym(handle as *mut _, c"vkGetInstanceProcAddr".as_ptr()) };
        if symbol.is_null() {
            return None;
        }
        let get_instance_proc_addr = unsafe {
            core::mem::transmute::<*mut core::ffi::c_void, ash::vk::PFN_vkGetInstanceProcAddr>(symbol)
        };
        let functions = ash::StaticFn { get_instance_proc_addr };
        return Some(unsafe { ash::Entry::from_static_fn(functions) });
    }
    #[allow(unreachable_code)]
    None
}
''')
# "No rays" has to mean that the device is opened without them: then nothing builds ray structures.
edit("vendor/wgpu-hal/src/vulkan/adapter.rs", "features: available_features,",
     """features: if std::env::var_os("RUGBURN_NO_RT").is_some() {
                available_features.difference(
                    wgt::Features::EXPERIMENTAL_RAY_QUERY
                        | wgt::Features::EXPERIMENTAL_RAY_HIT_VERTEX_RETURN
                        | wgt::Features::EXPERIMENTAL_RAY_TRACING_PIPELINES,
                )
            } else {
                available_features
            },""")

# Say what was asked of the allocator when it refuses.
device = dest / "src/vulkan/device.rs"
text = device.read_text()
opening = ".allocate(&gpu_allocator::vulkan::AllocationCreateDesc {"
parts = text.split(opening)
if len(parts) < 4:
    sys.exit("wgpu-hal: allocation calls not found")
text = parts[0]
for part in parts[1:]:
    depth, i = 1, 0
    while depth:
        depth += {"{": 1, "}": -1}.get(part[i], 0)
        i += 1
    text += ".allocate(&logged(gpu_allocator::vulkan::AllocationCreateDesc {" + part[:i] + ")" + part[i:]
text += """
fn logged(
    desc: gpu_allocator::vulkan::AllocationCreateDesc<'_>,
) -> gpu_allocator::vulkan::AllocationCreateDesc<'_> {
    let r = desc.requirements;
    if r.size == 0 || !r.alignment.is_power_of_two() || r.memory_type_bits == 0 {
        log::error!(
            "bad allocation {:?}: size {} alignment {} memory types {:#x}",
            desc.name, r.size, r.alignment, r.memory_type_bits
        );
    }
    desc
}
"""
device.write_text(text)

edit("Cargo.toml", "[workspace.package]",
     "[patch.crates-io]\nwgpu-hal = { path = \"vendor/wgpu-hal\" }\n\n[workspace.package]")
edit("Cargo.toml", 'exclude = ["target"]', 'exclude = ["target", "vendor/wgpu-hal"]')

# Whoever gets the APK gets the terms with it.
(ROOT / "assets/licences").mkdir(exist_ok=True)
for name in ("LICENSE", "LICENCES.md"):
    shutil.copy(ROOT / name, ROOT / "assets/licences" / name)

# The list of files the app unpacks on first start.
assets = ROOT / "assets"
names = sorted(str(p.relative_to(assets)) for p in assets.rglob("*")
               if p.is_file() and p.name != "files.txt" and "audio" not in p.relative_to(assets).parts[:1])
(assets / "files.txt").write_text("\n".join(names) + "\n")
print("Android port applied:", len(names), "asset files")
