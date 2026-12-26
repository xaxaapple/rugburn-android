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
main = "crates/game_client/src/main.rs"
edit(main, "mod app;\n", "#[cfg(target_os = \"android\")]\nmod android;\nmod app;\n")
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
