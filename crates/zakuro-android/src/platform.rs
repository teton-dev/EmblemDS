use android_activity::AndroidApp;
use jni::{
    objects::{JObject, JString, JValue},
    JNIEnv, JavaVM,
};
use std::path::PathBuf;

struct AndroidLog;
static LOG: AndroidLog = AndroidLog;
impl log::Log for AndroidLog {
    fn enabled(&self, metadata: &log::Metadata<'_>) -> bool {
        // cranelift_jit logs each shader's whole IR at info; logcat writes stall frames.
        metadata.level() <= log::Level::Warn
            || (metadata.level() <= log::Level::Info && metadata.target().starts_with("zakuro"))
            || debug_targets().iter().any(|prefix| match prefix.strip_suffix('$') {
                // "zakuro_gpu$" matches that target exactly, not its submodules
                Some(exact) => metadata.target() == exact,
                None => metadata.target().starts_with(prefix.as_str()),
            })
    }
    fn log(&self, record: &log::Record<'_>) {
        if !self.enabled(record.metadata()) {
            return;
        }
        // android-activity 0.6 treats normal sensor looper callbacks as errors.
        if record.target().starts_with("android_activity::")
            && record.args().as_str()
                == Some("Spurious ALOOPER_POLL_CALLBACK from ALooper_pollOnce() (ignored)")
        {
            return;
        }
        let priority = match record.level() {
            log::Level::Error => 6,
            log::Level::Warn => 5,
            _ => 4,
        }
        .max(priority_floor());
        if let Ok(message) =
            std::ffi::CString::new(format!("{}: {}", record.target(), record.args()))
        {
            unsafe {
                ndk_sys::__android_log_write(priority, c"Zakuro".as_ptr(), message.as_ptr());
            }
        }
    }
    fn flush(&self) {}
}
/// Development switch: `adb shell setprop debug.zakuro.log zakuro_gpu::pipelines,zakuro_gpu$`
/// logs those target prefixes (a trailing `$` means that exact target) down to debug level.
/// Unset, logging stays at info.
fn debug_targets() -> &'static [String] {
    static TARGETS: std::sync::OnceLock<Vec<String>> = std::sync::OnceLock::new();
    TARGETS.get_or_init(|| {
        let text = system_property(c"debug.zakuro.log").unwrap_or_default();
        text.split(',').map(str::trim).filter(|prefix| !prefix.is_empty()).map(str::to_owned).collect()
    })
}

/// Development switch: `adb shell setprop debug.zakuro.log_priority 6` (before the game starts) writes every line at
/// that logcat priority or higher, for devices whose logd keeps only errors (the Retroid Pocket Duo drops info).
fn priority_floor() -> i32 {
    static FLOOR: std::sync::OnceLock<i32> = std::sync::OnceLock::new();
    *FLOOR.get_or_init(|| system_property(c"debug.zakuro.log_priority").and_then(|text| text.parse().ok()).unwrap_or(0).clamp(0, 6))
}

/// An Android system property's value, none when it is unset or empty.
pub fn system_property(name: &std::ffi::CStr) -> Option<String> {
    extern "C" {
        fn __system_property_get(name: *const std::ffi::c_char, value: *mut std::ffi::c_char) -> i32;
    }
    let mut value = [0 as std::ffi::c_char; 92]; // PROP_VALUE_MAX
    // SAFETY: the buffer is PROP_VALUE_MAX bytes, as the bionic call requires.
    let length = unsafe { __system_property_get(name.as_ptr(), value.as_mut_ptr()) };
    if length <= 0 {
        return None;
    }
    // SAFETY: bionic NUL-terminates the value within the buffer.
    Some(unsafe { std::ffi::CStr::from_ptr(value.as_ptr()) }.to_string_lossy().trim().to_owned()).filter(|text| !text.is_empty())
}

pub fn init_log() {
    let _ = log::set_logger(&LOG);
    let debugging = !debug_targets().is_empty();
    log::set_max_level(if debugging { log::LevelFilter::Debug } else { log::LevelFilter::Info });
    if debugging {
        log::info!("debug logging for {:?} (debug.zakuro.log)", debug_targets());
    }
    // development switch: adb shell setprop debug.zakuro.gpu_times 1 logs the GPU's time per
    // kind of work (zakuro_gpu::times), which the renderer reads from ZAKURO_GPU_TIMES
    if system_property(c"debug.zakuro.gpu_times").as_deref() == Some("1") {
        std::env::set_var("ZAKURO_GPU_TIMES", "1");
        log::info!("GPU timing on (debug.zakuro.gpu_times)");
    }
    std::panic::set_hook(Box::new(|info| log::error!("{info}")));
}

fn with_activity<T>(
    app: &AndroidApp,
    f: impl FnOnce(&mut JNIEnv<'_>, &JObject<'_>) -> jni::errors::Result<T>,
) -> Result<T, String> {
    // android-activity owns the VM and global Activity reference throughout android_main.
    let vm = unsafe { JavaVM::from_raw(app.vm_as_ptr().cast()) }.map_err(|e| e.to_string())?;
    let mut env = vm.attach_current_thread().map_err(|e| e.to_string())?;
    let activity = unsafe { JObject::from_raw(app.activity_as_ptr().cast()) };
    let result = env.with_local_frame(32, |env| f(env, &activity));
    if env.exception_check().unwrap_or(false) {
        let _ = env.exception_describe();
        let _ = env.exception_clear();
    }
    result.map_err(|e| e.to_string())
}

/// The app's own files folders on every storage volume (Context.getExternalFilesDirs: the shared storage's and a
/// microSD card's). Only this app can write there, so a game's files may be read from them.
fn card_roots(app: &AndroidApp) -> Result<Vec<PathBuf>, String> {
    with_activity(app, |env, activity| {
        let dirs = env
            .call_method(
                activity,
                "getExternalFilesDirs",
                "(Ljava/lang/String;)[Ljava/io/File;",
                &[JValue::Object(&JObject::null())],
            )?
            .l()?;
        if dirs.is_null() {
            return Ok(Vec::new());
        }
        let dirs = jni::objects::JObjectArray::from(dirs);
        let mut roots = Vec::new();
        for i in 0..env.get_array_length(&dirs)? {
            // an entry is null while its volume is unmounted
            let dir = env.get_object_array_element(&dirs, i)?;
            if dir.is_null() {
                continue;
            }
            let path = env.call_method(&dir, "getAbsolutePath", "()Ljava/lang/String;", &[])?.l()?;
            let path: String = env.get_string(&JString::from(path))?.into();
            roots.push(PathBuf::from(path));
        }
        Ok(roots)
    })
}

pub struct Launch {
    pub game: PathBuf,
    pub code: PathBuf,
    pub data: PathBuf,
    pub texture_packs: bool,
    pub resolution: u32,
    pub advanced: crate::settings::Advanced,
    pub driver: Option<crate::driver::DriverSpec>,
    /// whether Naga's Tear is switched on for this game, so Recall Fate saves its battles
    pub recall_fate: bool,
}

pub fn launch(app: &AndroidApp) -> Result<Launch, String> {
    let save_error = with_activity(app, |env, activity| {
        let value = env.call_method(activity, "prepareSaves", "()Ljava/lang/String;", &[])?.l()?;
        if value.is_null() { Ok(None) } else {
            let message: String = env.get_string(&JString::from(value))?.into();
            Ok(Some(message))
        }
    })?;
    if let Some(error) = save_error { return Err(error); }
    let (
        game,
        code,
        data,
        texture_packs,
        resolution,
        advanced_json,
        driver_dir,
        driver_name,
        hooks,
        recall_fate,
    ) = with_activity(app, |env, activity| {
        let intent = env
            .call_method(activity, "getIntent", "()Landroid/content/Intent;", &[])?
            .l()?;
        let mut extra = |name: &str| -> jni::errors::Result<PathBuf> {
            let key = env.new_string(name)?;
            let value = env
                .call_method(
                    &intent,
                    "getStringExtra",
                    "(Ljava/lang/String;)Ljava/lang/String;",
                    &[JValue::Object(&key)],
                )?
                .l()?;
            if value.is_null() {
                return Ok(PathBuf::new());
            }
            let value = JString::from(value);
            let value: String = env.get_string(&value)?.into();
            Ok(PathBuf::from(value))
        };
        let paths = (extra("game")?, extra("code")?, extra("data")?);
        let driver_dir = extra("driver_dir")?;
        let driver_name = extra("driver_name")?;
        let info = env
            .call_method(
                activity,
                "getApplicationInfo",
                "()Landroid/content/pm/ApplicationInfo;",
                &[],
            )?
            .l()?;
        let hooks = env
            .get_field(info, "nativeLibraryDir", "Ljava/lang/String;")?
            .l()?;
        let hooks: String = env.get_string(&JString::from(hooks))?.into();
        let key = env.new_string("texture_packs")?;
        let texture_packs = env
            .call_method(
                &intent,
                "getBooleanExtra",
                "(Ljava/lang/String;Z)Z",
                &[JValue::Object(&key), JValue::Bool(1)],
            )?
            .z()?;
        let key = env.new_string("resolution")?;
        let resolution = env
            .call_method(
                &intent,
                "getIntExtra",
                "(Ljava/lang/String;I)I",
                &[JValue::Object(&key), JValue::Int(1)],
            )?
            .i()?
            .clamp(1, 4) as u32;
        let key = env.new_string("advanced")?;
        let value = env
            .call_method(
                &intent,
                "getStringExtra",
                "(Ljava/lang/String;)Ljava/lang/String;",
                &[JValue::Object(&key)],
            )?
            .l()?;
        let advanced_json: String = if value.is_null() {
            "{}".into()
        } else {
            env.get_string(&JString::from(value))?.into()
        };
        let recall_fate = env.call_method(activity, "recallFate", "()Z", &[])?.z()?;
        Ok((
            paths.0,
            paths.1,
            paths.2,
            texture_packs,
            resolution,
            advanced_json,
            driver_dir,
            driver_name,
            PathBuf::from(hooks),
            recall_fate,
        ))
    })?;
    let advanced = crate::settings::Advanced::parse(&advanced_json)?;
    let internal = app.internal_data_path().ok_or("no app internal storage")?;
    let driver = if advanced.custom_driver {
        Some(crate::driver::DriverSpec::validate(
            &driver_dir,
            &driver_name.to_string_lossy(),
            &internal,
            hooks,
        )?)
    } else {
        None
    };
    let mut roots = vec![internal.clone()];
    if let Some(external) = app.external_data_path() {
        roots.push(external);
    }
    // a game moved to a microSD card (GameStorage.java): its files are in the app's own folder there
    match card_roots(app) {
        Ok(cards) => roots.extend(cards),
        Err(error) => log::warn!("the app's folders on other storage: {error}"),
    }
    let game = crate::transform::owned_path(&game, &roots)?;
    let data = crate::transform::owned_path(&data, &roots)?;
    // Executable imports must stay in private internal storage.
    let code = if advanced.aot {
        crate::transform::owned_path(&code, &[internal])?
    } else {
        code
    };
    if !game.is_dir()
        || !data.is_dir()
        || (advanced.aot && (!code.is_file() || code.extension().is_none_or(|s| s != "so")))
    {
        return Err("game/data must be directories and code must be a .so file".into());
    }
    let rom = crate::transform::owned_path(&game.join("game.3ds"), &roots)?;
    if !rom.starts_with(&game) || !rom.is_file() {
        return Err("game/game.3ds must be a regular ROM file".into());
    }
    Ok(Launch {
        game: rom,
        code,
        data,
        texture_packs,
        resolution,
        advanced,
        driver,
        recall_fate,
    })
}

pub fn stats(app: &AndroidApp, text: &str) {
    java_text(app, "updateNativeStats", text);
}
/// ADPF hint session for the calling thread (must be the emulation thread) and the rayon
/// workers it hands vertex shading to: the emulation thread waits on them for the draws it
/// reaches before they finish (about 5 ms a frame in Echoes' battle on the Retroid Pocket Duo,
/// PLAN.MD), so they need the boost the session gives as much as it does. The session keeps the
/// threads it is made with, so the pool must already have its workers (RAYON_NUM_THREADS is set
/// at the start of runtime::run).
pub fn start_performance_hints(app: &AndroidApp, target_nanos: i64) {
    extern "C" {
        fn gettid() -> i32;
    }
    // SAFETY: gettid has no preconditions, here and on each worker
    let workers = rayon::broadcast(|_| unsafe { gettid() });
    let result = with_activity(app, |env, activity| {
        let tid = env
            .call_static_method("android/os/Process", "myTid", "()I", &[])?
            .i()?;
        let tids: Vec<i32> = std::iter::once(tid).chain(workers.iter().copied().filter(|&worker| worker != tid)).collect();
        let array = env.new_int_array(tids.len() as i32)?;
        env.set_int_array_region(&array, 0, &tids)?;
        let tids = array;
        env.call_method(
            activity,
            "startPerformanceHints",
            "([IJ)V",
            &[JValue::Object(&tids), JValue::Long(target_nanos)],
        )
        .map(|_| ())
    });
    if let Err(error) = result {
        log::warn!("performance hints: {error}");
    }
}
pub fn report_frame(app: &AndroidApp, nanos: i64) {
    let _ = with_activity(app, |env, activity| {
        env.call_method(activity, "reportFrame", "(J)V", &[JValue::Long(nanos)])
            .map(|_| ())
    });
}
pub fn pause_menu(app: &AndroidApp) {
    let _ = with_activity(app, |env, activity| {
        env.call_method(activity, "showPauseMenu", "()V", &[])
            .map(|_| ())
    });
}
/// The second display's surface `generation` failed for good (`reason`, shown to the player):
/// Game closes it and tries again later, unless it has replaced that surface since.
pub fn close_second_display(app: &AndroidApp, generation: i32, reason: &str) {
    log::warn!("{reason}");
    let _ = with_activity(app, |env, activity| {
        let reason = env.new_string(reason)?;
        env.call_method(
            activity,
            "closeSecondDisplay",
            "(ILjava/lang/String;)V",
            &[JValue::Int(generation), JValue::Object(&reason)],
        )
        .map(|_| ())
    });
}
/// A state of `slot` was not loaded only because its open files now read other game, update,
/// DLC or mod content (`why`): Game asks the player whether to load it anyway.
pub fn ask_load_anyway(app: &AndroidApp, slot: u8, why: &str) {
    log::warn!("state slot {slot} not loaded: {why}");
    let _ = with_activity(app, |env, activity| {
        let why = env.new_string(why)?;
        env.call_method(
            activity,
            "askLoadAnyway",
            "(ILjava/lang/String;)V",
            &[JValue::Int(slot.into()), JValue::Object(&why)],
        )
        .map(|_| ())
    });
}
pub fn message(app: &AndroidApp, text: &str) {
    log::info!("{text}");
    java_text(app, "showNativeMessage", text);
}
fn java_text(app: &AndroidApp, method: &str, text: &str) {
    let _ = with_activity(app, |env, activity| {
        let text = env.new_string(text)?;
        env.call_method(
            activity,
            method,
            "(Ljava/lang/String;)V",
            &[JValue::Object(&text)],
        )
        .map(|_| ())
    });
}

/// asks Game to show the software keyboard: its hint, starting text, longest
/// length and button labels (one per line, the last confirms), and whether a
/// confirmed text was refused.
pub fn show_keyboard(app: &AndroidApp, request: &zakuro_core::services::keyboard::Request, refused: bool) {
    let _ = with_activity(app, |env, activity| {
        let hint = env.new_string(&request.hint)?;
        let text = env.new_string(&request.text)?;
        let buttons = env.new_string(request.buttons.join("\n"))?;
        env.call_method(
            activity,
            "showKeyboard",
            "(Ljava/lang/String;Ljava/lang/String;ILjava/lang/String;Z)V",
            &[
                JValue::Object(&hint),
                JValue::Object(&text),
                JValue::Int(request.max_length.min(i32::MAX as usize) as i32),
                JValue::Object(&buttons),
                JValue::Bool(refused.into()),
            ],
        )
        .map(|_| ())
    });
}

/// Game may show a dialog on the UI thread and finish after dismissal.
pub fn report_error(app: &AndroidApp, error: &str) -> bool {
    log::error!("{error}");
    with_activity(app, |env, activity| {
        let message = env.new_string(error)?;
        env.call_method(
            activity,
            "showNativeError",
            "(Ljava/lang/String;)V",
            &[JValue::Object(&message)],
        )
        .map(|_| ())
    })
    .is_ok()
}

pub fn rotation(app: &AndroidApp) -> Result<i32, String> {
    with_activity(app, |env, activity| {
        let manager = env
            .call_method(
                activity,
                "getWindowManager",
                "()Landroid/view/WindowManager;",
                &[],
            )?
            .l()?;
        let display = env
            .call_method(
                manager,
                "getDefaultDisplay",
                "()Landroid/view/Display;",
                &[],
            )?
            .l()?;
        env.call_method(display, "getRotation", "()I", &[])?.i()
    })
}

pub fn finish(app: &AndroidApp) {
    if let Err(error) = with_activity(app, |env, activity| {
        env.call_method(activity, "finish", "()V", &[]).map(|_| ())
    }) {
        log::error!("could not finish Game activity: {error}");
    }
}

pub fn wait_for_destroy(app: &AndroidApp) {
    // android-activity finishes the Activity when android_main returns, so keep
    // servicing lifecycle while Java's error dialog waits for dismissal.
    let mut destroyed = false;
    while !destroyed {
        app.poll_events(None, |event| match event {
            android_activity::PollEvent::Main(android_activity::MainEvent::Destroy) => {
                destroyed = true
            }
            android_activity::PollEvent::Main(android_activity::MainEvent::InputAvailable) => {
                if let Ok(mut input) = app.input_events_iter() {
                    while input.next(|_| android_activity::InputStatus::Unhandled) {}
                }
            }
            _ => {}
        });
    }
}
