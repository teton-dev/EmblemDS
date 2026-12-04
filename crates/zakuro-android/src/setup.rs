//! EmblemDS's setup, on the device: from the player's own copy of one of the games it plays
//! ([`Game`]) and, optionally, its DLC, it builds the game's native code: 3dsrecomp writes the
//! game's code as C and the clang the APK carries (android/exalt/clang-kit.py) compiles and links
//! it into title.so. For Fire Emblem Awakening it also builds the mod layers (exalt-mods: the feet
//! models, Naga's Tear) and compiles in Awakening's overrides (Recall Fate, the feet ground hook,
//! the Bonus Box); the other games get none of them. ExaltSetup.java copies the files in, calls
//! these, and installs the result as the game. Nothing of the game is shipped with the app.
//!
//! The clang programs sit in the app's native library folder (the only place Android lets an app
//! run programs from), their libraries beside them (LD_LIBRARY_PATH), and their headers and
//! runtime in the files the kit's zip was unpacked to.

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};

use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jintArray, jstring};
use jni::JNIEnv;

/// what setup is doing, for the start page: 0 idle, 1 feet, 2 Naga's Tear, 3 writing the C,
/// 4 compiling, 5 linking, 6 done
static STAGE: AtomicU32 = AtomicU32::new(0);
static DONE: AtomicU32 = AtomicU32::new(0);
static TOTAL: AtomicU32 = AtomicU32::new(0);
static CANCEL: AtomicBool = AtomicBool::new(false);

/// The games setup accepts. EmblemGames.java lists the same games with what the picker shows.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum Game {
    /// Fire Emblem Awakening, USA: the only one with EmblemDS's own mods.
    Awakening,
    /// Fire Emblem Echoes: Shadows of Valentia, USA (CTR-P-AJJE).
    Echoes,
    /// Fire Emblem Fates Special Edition, USA: all three paths on one card. Recognised by its
    /// product code, CTR-P-BFZE, until a dump confirms its title ID.
    FatesSpecial,
}

const FATES_SPECIAL_CODE: &str = "CTR-P-BFZE";

impl Game {
    fn of(title: &zakuro_fs::Title) -> Result<Game, String> {
        match title.program_id() {
            exalt_mods::USA => return Ok(Game::Awakening),
            exalt_mods::ECHOES_USA => return Ok(Game::Echoes),
            exalt_mods::EUR => return Err("This is the European release of Fire Emblem Awakening. EmblemDS supports the US release (00040000000A0500) for now.".into()),
            _ => {}
        }
        if title.ncch.product_code.trim_end_matches('\0') == FATES_SPECIAL_CODE {
            return Ok(Game::FatesSpecial);
        }
        Err(format!(
            "EmblemDS doesn't support this game ({:016X}, {}). It plays the US releases of Fire Emblem Awakening, Fire Emblem Echoes: Shadows of Valentia and Fire Emblem Fates Special Edition.",
            title.program_id(),
            title.ncch.product_code.trim_end_matches('\0')
        ))
    }

    /// Whether EmblemDS's Awakening layers (feet, Naga's Tear) apply; its overrides come from
    /// exalt_mods::overrides by title.
    fn has_awakening_mods(self) -> bool { self == Game::Awakening }
}
/// clang's target: the API level EmblemDS starts at (Android 11)
const TARGET: &str = "--target=aarch64-linux-android30";

fn stage(stage: u32, done: u32, total: u32) {
    DONE.store(done, Ordering::Relaxed);
    TOTAL.store(total, Ordering::Relaxed);
    STAGE.store(stage, Ordering::Release);
}

fn string(env: &mut JNIEnv, s: &JString) -> String {
    if s.is_null() {
        return String::new();
    }
    env.get_string(s).map(Into::into).unwrap_or_default()
}

fn answer(env: &mut JNIEnv, text: Option<String>) -> jstring {
    match text {
        Some(text) => env.new_string(text).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}

/// Whether the files are a game setup can use: its title ID ("%016X") when they are, else why not.
fn inspect(rom: &Path, dlc: Option<&Path>) -> Result<String, String> {
    let title = zakuro_fs::Title::load(rom).map_err(|e| format!("The game file can't be read: {e}. It must be a decrypted .3ds, .cci or .cia."))?;
    Game::of(&title)?;
    let program_id = title.program_id();
    if let Some(dlc) = dlc {
        let dlc = zakuro_fs::Dlc::load(dlc).map_err(|e| format!("The DLC file can't be used: {e}. It must be the decrypted DLC .cia."))?;
        // DLC is under the game's unique ID (the low half), or the one the game asks for (Fates)
        if !zakuro_core::loader::is_dlc_of(dlc.title_id, program_id) {
            return Err(format!("The DLC file is DLC for another game ({:016X}).", dlc.title_id));
        }
    }
    Ok(format!("{program_id:016X}"))
}

#[no_mangle]
pub extern "system" fn Java_io_github_zakuro_android_ExaltSetup_nativeInspect<'a>(
    mut env: JNIEnv<'a>,
    _: JClass<'a>,
    rom: JString<'a>,
    dlc: JString<'a>,
) -> jstring {
    crate::platform::init_log();
    let (rom, dlc) = (string(&mut env, &rom), string(&mut env, &dlc));
    let result = inspect(Path::new(&rom), (!dlc.is_empty()).then(|| Path::new(&dlc)));
    // the title ID (16 hex digits) when the files can be used, else why not
    answer(&mut env, Some(result.unwrap_or_else(|problem| problem)))
}

/// [stage, done, total]
#[no_mangle]
pub extern "system" fn Java_io_github_zakuro_android_ExaltSetup_nativeProgress<'a>(env: JNIEnv<'a>, _: JClass<'a>) -> jintArray {
    let values = [STAGE.load(Ordering::Acquire) as i32, DONE.load(Ordering::Relaxed) as i32, TOTAL.load(Ordering::Relaxed) as i32];
    match env.new_int_array(3) {
        Ok(array) => {
            let _ = env.set_int_array_region(&array, 0, &values);
            array.into_raw()
        }
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_zakuro_android_ExaltSetup_nativeCancel<'a>(_: JNIEnv<'a>, _: JClass<'a>) {
    CANCEL.store(true, Ordering::Release);
}

/// Builds the layers into `layers/<name>` and the game code into `work/title.so`. Null when done,
/// else what went wrong.
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_io_github_zakuro_android_ExaltSetup_nativeBuild<'a>(
    mut env: JNIEnv<'a>,
    _: JClass<'a>,
    rom: JString<'a>,
    work: JString<'a>,
    kit: JString<'a>,
    programs: JString<'a>,
    layers: JString<'a>,
    data: JString<'a>,
    feet: jboolean,
    naga: jboolean,
) -> jstring {
    let [rom, work, kit, programs, layers, data] = [&rom, &work, &kit, &programs, &layers, &data].map(|s| PathBuf::from(string(&mut env, s)));
    // "" is no mods folder: the game's code as it is on the disc
    let data = (!data.as_os_str().is_empty()).then_some(data);
    crate::platform::init_log();
    CANCEL.store(false, Ordering::Release);
    let result = build(&rom, &work, &kit, &programs, &layers, data.as_deref(), feet != 0, naga != 0);
    if let Err(error) = &result {
        log::error!("EmblemDS setup: {error}");
    }
    stage(if result.is_ok() { 6 } else { 0 }, 0, 0);
    answer(&mut env, result.err())
}

/// data is the game's data folder whose mods (code patches, modules) are built into the code.
#[allow(clippy::too_many_arguments)]
fn build(rom: &Path, work: &Path, kit: &Path, programs: &Path, layers: &Path, data: Option<&Path>, feet: bool, naga: bool) -> Result<(), String> {
    let started = std::time::Instant::now();
    let title = zakuro_fs::Title::load(rom).map_err(|e| format!("The game file can't be read: {e}"))?;
    let game = Game::of(&title)?;
    if (feet || naga) && !game.has_awakening_mods() {
        return Err(format!("The feet mod and Naga's Tear are for Fire Emblem Awakening only, not {game:?}."));
    }
    if feet {
        stage(1, 0, 0);
        let made = exalt_mods::feet::build(&title, &layers.join("Feet"), &|done, total| stage(1, done as u32, total as u32))?;
        log::info!("EmblemDS setup: feet for {made} bodies");
    }
    if naga {
        stage(2, 0, 0);
        exalt_mods::naga::layer(&title, &layers.join("Naga's Tear"))?;
        log::info!("EmblemDS setup: Naga's Tear layer built");
    }
    let program_id = title.program_id();
    drop(title);
    if CANCEL.load(Ordering::Acquire) {
        return Err("Setup was stopped.".into());
    }

    // the overrides, as files 3dsrecomp reads: each title's own (exalt_mods::overrides; only
    // Awakening USA has any), since 3dsrecomp replaces functions by address with no title check
    let overrides = work.join("overrides");
    let _ = std::fs::remove_dir_all(&overrides);
    std::fs::create_dir_all(&overrides).map_err(|e| e.to_string())?;
    for (name, text) in exalt_mods::overrides(program_id) {
        std::fs::write(overrides.join(name), text).map_err(|e| format!("{name}: {e}"))?;
    }
    let generated = work.join("generated");
    let _ = std::fs::remove_dir_all(&generated);

    // clang's libraries are found beside it (the app's own are loaded already: the variable only
    // reaches the programs setup starts, clang and lld)
    std::env::set_var("LD_LIBRARY_PATH", programs);
    let flags = [
        TARGET.to_owned(),
        format!("--sysroot={}", kit.join("sysroot").display()),
        format!("-resource-dir={}", kit.join("lib/clang/21").display()),
        format!("--ld-path={}", programs.join("libexalt-ld-.so").display()),
        "-Qunused-arguments".to_owned(),
        "-Wl,-z,max-page-size=16384".to_owned(),
        "-Wl,--no-undefined".to_owned(),
        "-Wl,--no-as-needed".to_owned(),
        "-lm".to_owned(),
    ];
    let flags: Vec<&str> = flags.iter().map(String::as_str).collect();
    let compiler = recomp3ds::compile::Compiler::new(programs.join("libexalt-clang.so"), &flags);
    if !compiler.runs() {
        return Err("The compiler that comes with EmblemDS does not run on this device.".into());
    }
    stage(3, 0, 0);
    let changes = zakuro_core::recompile_changes::Changes::read(rom, None, program_id, data);
    if let Some(changes) = &changes {
        log::info!("EmblemDS setup: the mods change {}", changes.describe());
    }
    let modules = |path: &str| changes.as_ref()?.module(path);
    let mut options = recomp3ds::build::Options {
        dir: Some(&generated),
        overrides: Some(&overrides),
        cancel: Some(&CANCEL),
        compiler: Some(compiler),
        ..Default::default()
    };
    if let Some(changes) = &changes {
        options.mods = recomp3ds::Mods { code: changes.code.as_deref(), exheader: changes.exheader.as_deref(), romfs: Some(&modules) };
    }
    let library = recomp3ds::build::build(rom, &options, &|event| match event {
        recomp3ds::build::Event::Generated { files, bytes, overrides } => {
            log::info!("EmblemDS setup: game code written as C, {files} files, {} MB, {overrides} overrides", bytes >> 20);
            stage(4, 0, files as u32);
        }
        recomp3ds::build::Event::Compiled { done, total } => stage(if done == total { 5 } else { 4 }, done as u32, total as u32),
        recomp3ds::build::Event::Note(note) => log::info!("EmblemDS setup: {note}"),
        other => log::info!("EmblemDS setup: {other:?}"),
    })
    .map_err(|e| if e == "stopped" { "Setup was stopped.".to_owned() } else { format!("Building the game code failed: {e}") })?;
    std::fs::rename(&library, work.join("title.so"))
        .or_else(|_| std::fs::copy(&library, work.join("title.so")).map(drop))
        .map_err(|e| format!("title.so: {e}"))?;
    // the C and the objects are big and no longer needed
    let _ = std::fs::remove_dir_all(&generated);
    log::info!("EmblemDS setup: built in {:.0} s", started.elapsed().as_secs_f64());
    Ok(())
}
