use crate::{
    audio::Audio,
    bridge::{self, Command},
    geometry,
    input::Input,
    pacing::{emulation_rates, held_at_60, next_deadline, outruns_60, Repeats, PACE_WINDOW},
    presentation::cpu_pixels,
    platform,
    sensors::Sensors,
    settings::{Advanced, RightStick},
};
use android_activity::{
    input::{Axis, InputEvent, KeyAction, MotionAction, Source},
    AndroidApp, InputStatus, MainEvent, PollEvent,
};
use ndk::native_window::NativeWindow;
use raw_window_handle::{
    AndroidDisplayHandle, DisplayHandle, HandleError, HasDisplayHandle, HasWindowHandle,
    WindowHandle,
};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use zakuro_common::Screen;
use zakuro_core::{Config, FrameOutcome, System};
use zakuro_gpu::{
    backend::{framegen, vulkan::VulkanPresenter}, GpuScreen, Overlay, OverlayMesh, OverlayTexture,
    OverlayVertex, PresentError, Presenter, ScreenImage,
};

// Keep a NativeWindow reference until its Vulkan surface has been destroyed.
struct Window(NativeWindow);
/// A fixed 60 Hz source lets a 120 Hz panel hold an even 2-vsync cadence.
/// How many times one second-display window's surface is rebuilt after present errors.
const SECOND_REBUILDS: u32 = 3;

/// "Unlock bonus box content" (ExaltDS, Fire Emblem Awakening), from the game's settings at launch.
static BONUS_BOX: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(true);

/// For title.so (exalt-mods' bonus_box.c): 1 when every SpotPass bonus goes into the Bonus Box.
#[no_mangle]
pub extern "C" fn zakuro_bonus_box() -> u32 {
    BONUS_BOX.load(std::sync::atomic::Ordering::Acquire) as u32
}

/// A new surface and swapchain for a second display whose presenter failed. The old one
/// (its VkSurfaceKHR, swapchain and any own device) is destroyed first, since a window
/// takes only one surface. On the shared device if given, else on GPU readback.
fn rebuild_second(
    old: Surface,
    shared: Option<std::sync::Arc<zakuro_gpu::SharedDevice>>,
    entry: ash::Entry,
) -> Result<Surface, String> {
    let window = old.window.0.clone();
    let settings = old.settings.clone();
    drop(old);
    if let Some(device) = shared {
        match Surface::with_shared(window.clone(), &settings, device) {
            Ok(again) => {
                log::info!("second display rebuilt: shown straight from the GPU");
                return Ok(again);
            }
            Err(error) => log::warn!("second display rebuild falls back to GPU readback, {error}"),
        }
    }
    let again = Surface::new(window, &settings, entry)?;
    log::info!("second display rebuilt on GPU readback");
    Ok(again)
}

fn request_frame_rate(window: &Window, rate: f32) {
    // Exported by libnativewindow, not libandroid; ndk-sys alone leaves it unresolved at dlopen.
    #[link(name = "nativewindow")]
    extern "C" {
        fn ANativeWindow_setFrameRate(window: *mut ndk_sys::ANativeWindow, rate: f32, compatibility: i8) -> i32;
    }
    let result = unsafe { ANativeWindow_setFrameRate(window.0.ptr().as_ptr(), rate, 1) };
    log::info!("ANativeWindow_setFrameRate({rate}, fixed_source) = {result}");
}
impl HasWindowHandle for Window {
    fn window_handle(&self) -> Result<WindowHandle<'_>, HandleError> {
        self.0.window_handle()
    }
}
impl HasDisplayHandle for Window {
    fn display_handle(&self) -> Result<DisplayHandle<'_>, HandleError> {
        Ok(unsafe { DisplayHandle::borrow_raw(AndroidDisplayHandle::new().into()) })
    }
}
struct Surface {
    presenter: VulkanPresenter,
    window: Window,
    /// the frame rate asked of the window.
    rate: f32,
    shared: bool,
    settings: Advanced,
    cursor_texture: bool,
    cpu_images: [Option<zakuro_core::Screen>; 3],
    /// the renderer's pictures the last present showed (top, bottom, right eye), when all of
    /// its screens came straight from the GPU: a present with the same ones only repeats it.
    last_pictures: Option<[Option<(u64, [u32; 4], u64)>; 3]>,
}
impl Surface {
    fn new(window: NativeWindow, settings: &Advanced, entry: ash::Entry) -> Result<Self, String> {
        let window = Window(window);
        request_frame_rate(&window, 60.0);
        let size = (
            window.0.width().max(1) as u32,
            window.0.height().max(1) as u32,
        );
        let presenter = VulkanPresenter::with_entry(&window, size, entry).map_err(|e| {
            format!("Could not start Vulkan. Zakuro needs a Vulkan 1.3 capable driver. {e}")
        })?;
        let mut surface = Self {
            presenter,
            window,
            rate: 60.0,
            shared: false,
            settings: settings.clone(),
            cursor_texture: false,
            cpu_images: [None, None, None],
            last_pictures: None,
        };
        surface.configure(settings);
        Ok(surface)
    }
    /// A second-display surface on the device the main one shares with the renderer,
    /// so it shows the renderer's images straight from the GPU instead of reading
    /// each frame back to the host (plan R05).
    fn with_shared(
        window: NativeWindow,
        settings: &Advanced,
        shared: std::sync::Arc<zakuro_gpu::SharedDevice>,
    ) -> Result<Self, String> {
        let window = Window(window);
        request_frame_rate(&window, 60.0);
        let size = (window.0.width().max(1) as u32, window.0.height().max(1) as u32);
        let presenter = VulkanPresenter::with_shared(&window, size, shared).map_err(|e| e.to_string())?;
        let mut surface = Self {
            presenter,
            window,
            rate: 60.0,
            shared: true,
            settings: settings.clone(),
            cursor_texture: false,
            cpu_images: [None, None, None],
            last_pictures: None,
        };
        surface.configure(settings);
        Ok(surface)
    }
    /// Presents to Android's next window on the same Vulkan device, so the renderer's
    /// images stay shared at full resolution after an app switch.
    fn reattach(&mut self, window: NativeWindow) -> Result<(), String> {
        let window = Window(window);
        request_frame_rate(&window, self.rate);
        let size = (window.0.width().max(1) as u32, window.0.height().max(1) as u32);
        self.presenter.attach_surface(&window, size).map_err(|e| e.to_string())?;
        self.window = window;
        Ok(())
    }
    fn set_rate(&mut self, rate: f32) {
        if self.rate != rate {
            self.rate = rate;
            request_frame_rate(&self.window, rate);
        }
    }
    fn configure(&mut self, settings: &Advanced) {
        self.settings = settings.clone();
        self.presenter.set_layout(geometry::layout(settings));
        self.presenter.set_top_width(settings.top_width);
        self.presenter
            .set_scaling(geometry::filter(settings), settings.integer_scale);
        self.presenter.set_stereo(geometry::stereo(settings));
        self.presenter
            .set_geometry(settings.stretch, settings.swap_screens, settings.dock_bottom);
    }
    fn resize(&mut self) {
        self.presenter.resize(
            self.window.0.width().max(1) as u32,
            self.window.0.height().max(1) as u32,
        );
    }
    fn touch(&self, x: f32, y: f32) -> Option<(u16, u16)> {
        geometry::touch(
            &self.settings,
            self.window.0.width().max(1) as u32,
            self.window.0.height().max(1) as u32,
            x,
            y,
        )
    }
    /// presents the screens, or leaves out (Ok(false)) a present that would show exactly the
    /// pictures the last one did, as `repeats` says.
    fn present(
        &mut self,
        system: &mut System,
        cursor: Option<[f32; 2]>,
        repeats: Repeats,
    ) -> Result<bool, PresentError> {
        let shown = geometry::places(
            &self.settings,
            self.window.0.width().max(1) as u32,
            self.window.0.height().max(1) as u32,
            system.draws_in_3d(),
        );
        let empty = (std::sync::Arc::new(Vec::new()), 0, 0);
        let (top, top_gpu) = if shown
            .iter()
            .any(|(_, s)| matches!(s, zakuro_gpu::Shown::Top | zakuro_gpu::Shown::Both))
        {
            picture(system, Screen::Top, self.shared)
        } else {
            (empty.clone(), None)
        };
        let (bottom, bottom_gpu) = if shown.iter().any(|(_, s)| *s == zakuro_gpu::Shown::Bottom) {
            picture(system, Screen::Bottom, self.shared)
        } else {
            (empty.clone(), None)
        };
        // with no stereo mode on, the title's copies into the right eye's
        // buffers are left out
        system.gpu.right_eye_shown = shown
            .iter()
            .any(|(_, s)| matches!(s, zakuro_gpu::Shown::Right | zakuro_gpu::Shown::Both));
        let right = if system.gpu.right_eye_shown {
            right_picture(system, self.shared)
        } else {
            None
        };
        let (right, right_gpu) = right
            .as_ref()
            .map(|(image, gpu)| (image, *gpu))
            .unwrap_or((&empty, None));
        let all_gpu = [(top.1, top_gpu), (bottom.1, bottom_gpu), (right.1, right_gpu)]
            .iter()
            .all(|(width, gpu)| gpu.is_some() || *width == 0)
            && (top_gpu.is_some() || bottom_gpu.is_some());
        let key = [top_gpu, bottom_gpu, right_gpu].map(|gpu| gpu.map(|g| g.picture_key()));
        let skip = match repeats {
            Repeats::Show => false,
            Repeats::SkipWhileBehind => self.presenter.behind(),
            Repeats::Skip => true,
        };
        if skip && cursor.is_none() && all_gpu && self.last_pictures == Some(key) {
            REPEATS_SKIPPED.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
            return Ok(false);
        }
        let top_pixels = cpu_pixels(&mut self.cpu_images[0], &top, top_gpu.is_some());
        let bottom_pixels = cpu_pixels(&mut self.cpu_images[1], &bottom, bottom_gpu.is_some());
        let right_pixels = cpu_pixels(&mut self.cpu_images[2], right, right_gpu.is_some());
        let mut overlay = Overlay::default();
        if let Some(cursor) = cursor {
            self.cursor(cursor, &mut overlay);
        }
        let result = self.presenter.present(
            ScreenImage {
                pixels: top_pixels,
                width: top.1,
                height: top.2,
                gpu: top_gpu,
            },
            ScreenImage {
                pixels: bottom_pixels,
                width: bottom.1,
                height: bottom.2,
                gpu: bottom_gpu,
            },
            ScreenImage {
                pixels: right_pixels,
                width: right.1,
                height: right.2,
                gpu: right_gpu,
            },
            &overlay,
        );
        if result.is_err() {
            self.cpu_images = [None, None, None];
        }
        self.last_pictures = (result.is_ok() && all_gpu).then_some(key);
        result.map(|()| true)
    }
    fn cursor(&mut self, cursor: [f32; 2], overlay: &mut Overlay) {
        let width = self.window.0.width().max(1) as u32;
        let height = self.window.0.height().max(1) as u32;
        let id = u64::MAX;
        if !self.cursor_texture {
            overlay.textures.push(OverlayTexture {
                id,
                offset: None,
                size: [1, 1],
                pixels: vec![255; 4],
                linear: false,
            });
            self.cursor_texture = true;
        }
        for (v, shown) in geometry::places(&self.settings, width, height, true) {
            if shown != zakuro_gpu::Shown::Bottom {
                continue;
            }
            let x = v.x + cursor[0] / 320.0 * v.width;
            let y = v.y + cursor[1] / 240.0 * v.height;
            let mut mesh = OverlayMesh {
                texture: id,
                clip: [
                    v.x.max(0.0) as u32,
                    v.y.max(0.0) as u32,
                    (v.x + v.width).min(width as f32) as u32,
                    (v.y + v.height).min(height as f32) as u32,
                ],
                vertices: Vec::new(),
                indices: Vec::new(),
            };
            for [left, top, right, bottom] in [
                [x - 7.0, y - 1.5, x + 7.0, y + 1.5],
                [x - 1.5, y - 7.0, x + 1.5, y + 7.0],
            ] {
                let base = mesh.vertices.len() as u32;
                for position in [[left, top], [right, top], [right, bottom], [left, bottom]] {
                    mesh.vertices.push(OverlayVertex {
                        position,
                        uv: [0.5; 2],
                        color: [255, 220, 64, 255],
                    });
                }
                mesh.indices
                    .extend([base, base + 1, base + 2, base, base + 2, base + 3]);
            }
            overlay.meshes.push(mesh);
        }
    }
}
fn right_picture(
    system: &mut System,
    shared: bool,
) -> Option<(zakuro_core::Screen, Option<GpuScreen>)> {
    if shared {
        if let Some(gpu) = system.gpu_right_eye() {
            let scale = system.gpu.scale();
            return Some((
                (std::sync::Arc::new(Vec::new()), 400 * scale, 240 * scale),
                Some(gpu),
            ));
        }
    }
    system.read_right_eye_scaled().map(|screen| (screen, None))
}
fn picture(
    system: &mut System,
    screen: Screen,
    shared: bool,
) -> (zakuro_core::Screen, Option<GpuScreen>) {
    if shared {
        if let Some(gpu) = system.gpu_screen(screen) {
            let scale = system.gpu.scale();
            return (
                (
                    std::sync::Arc::new(Vec::new()),
                    screen.width() * scale,
                    screen.height() * scale,
                ),
                Some(gpu),
            );
        }
    }
    // Counted for the benchmark line: each fallback copies the screen on the CPU at render scale.
    CPU_SCREENS[screen as usize].fetch_add(1, std::sync::atomic::Ordering::Relaxed);
    (system.read_screen_scaled(screen), None)
}
/// presents left out because they would only repeat the last picture.
static REPEATS_SKIPPED: std::sync::atomic::AtomicU32 = std::sync::atomic::AtomicU32::new(0);
static CPU_SCREENS: [std::sync::atomic::AtomicU32; 2] = [std::sync::atomic::AtomicU32::new(0), std::sync::atomic::AtomicU32::new(0)];

impl Input {
    /// `paused`: the app's menu has the game paused; every event goes on to Java (ExaltDS's menu on the bottom screen
    /// takes no input focus, so its keys come through the game's window).
    fn read(&mut self, app: &AndroidApp, surface: Option<&Surface>, settings: &Advanced, paused: bool) {
        let Ok(mut events) = app.input_events_iter() else {
            return;
        };
        let mut menu = false;
        while events.next(|event| {
            if paused {
                return InputStatus::Unhandled;
            }
            match event {
                InputEvent::KeyEvent(key) => {
                    let code = u32::from(key.key_code()) as i32;
                    if code == 4 {
                        menu |= key.action() == KeyAction::Up;
                        return InputStatus::Handled;
                    }
                    if settings.binding(code).is_none()
                        && settings.tilt_button.keycode() != Some(code)
                    {
                        return InputStatus::Unhandled;
                    }
                    match key.action() {
                        KeyAction::Down => {
                            self.keys.insert(code);
                            self.latched.insert(code);
                        }
                        KeyAction::Up => {
                            self.keys.remove(&code);
                        }
                        _ => return InputStatus::Unhandled,
                    }
                }
                InputEvent::MotionEvent(motion) => {
                    let source: u32 = motion.source().into();
                    if source & u32::from(Source::Joystick) == u32::from(Source::Joystick) {
                        if motion.pointer_count() == 0 {
                            return InputStatus::Unhandled;
                        }
                        let p = motion.pointer_at_index(0);
                        self.state.circle_x = p.axis_value(Axis::X);
                        self.state.circle_y = -p.axis_value(Axis::Y);
                        self.state.c_stick_x = p.axis_value(Axis::Z);
                        self.state.c_stick_y = -p.axis_value(Axis::Rz);
                        self.axes.clear();
                        for (pressed, bit) in [
                            (p.axis_value(Axis::HatX) < -0.5, 21),
                            (p.axis_value(Axis::HatX) > 0.5, 22),
                            (p.axis_value(Axis::HatY) < -0.5, 19),
                            (p.axis_value(Axis::HatY) > 0.5, 20),
                            (
                                p.axis_value(Axis::Ltrigger).max(p.axis_value(Axis::Brake)) > 0.5,
                                104,
                            ),
                            (
                                p.axis_value(Axis::Rtrigger).max(p.axis_value(Axis::Gas)) > 0.5,
                                105,
                            ),
                        ] {
                            if pressed {
                                self.axes.insert(bit);
                                self.latched.insert(bit);
                            }
                        }
                    } else if source & u32::from(Source::Touchscreen)
                        == u32::from(Source::Touchscreen)
                    {
                        match motion.action() {
                            MotionAction::Cancel | MotionAction::Up => {
                                self.finger = None;
                                self.state.touch = None;
                            }
                            MotionAction::PointerUp => {
                                if motion.pointer_index() < motion.pointer_count()
                                    && Some(
                                        motion
                                            .pointer_at_index(motion.pointer_index())
                                            .pointer_id(),
                                    ) == self.finger
                                {
                                    self.finger = None;
                                    self.state.touch = None;
                                }
                            }
                            MotionAction::Down | MotionAction::PointerDown | MotionAction::Move => {
                                for p in motion.pointers() {
                                    let position = surface.and_then(|s| s.touch(p.x(), p.y()));
                                    if self.finger == Some(p.pointer_id())
                                        || (self.finger.is_none() && position.is_some())
                                    {
                                        self.finger = Some(p.pointer_id());
                                        self.state.touch = position;
                                        self.latched_touch = position.or(self.latched_touch);
                                        break;
                                    }
                                }
                            }
                            _ => return InputStatus::Unhandled,
                        }
                    } else {
                        return InputStatus::Unhandled;
                    }
                }
                _ => return InputStatus::Unhandled,
            }
            InputStatus::Handled
        }) {}
        if menu {
            platform::pause_menu(app);
        }
    }
}

/// the longest the first frame waits for shader warm-up.
const WARM_HOLD_CAP: Duration = Duration::from_secs(30);

/// pictures that went up on the top screen: the game's own that were not replaced first, and generated ones.
fn pictures_shown() -> u64 {
    use std::sync::atomic::Ordering::Relaxed;
    (zakuro_core::DISTINCT_PICTURES.load(Relaxed) + framegen::GENERATED_SHOWN.load(Relaxed)).saturating_sub(framegen::REAL_DROPPED.load(Relaxed))
}

pub fn run(app: &AndroidApp) -> Result<(), String> {
    // Rayon defaults to one worker per core (8 on Snapdragon 8 Gen 2); idle workers spin in the
    // kernel on the cores the emulation thread needs. Three cover the big cores beside it.
    if std::env::var_os("RAYON_NUM_THREADS").is_none() {
        std::env::set_var("RAYON_NUM_THREADS", "3");
    }
    // Android has no XDG_CACHE_HOME or HOME, so the GPU pipeline cache would never persist.
    if std::env::var_os("XDG_CACHE_HOME").is_none() {
        if let Some(files) = app.internal_data_path() {
            let cache = files.join("cache");
            if std::fs::create_dir_all(&cache).is_ok() {
                std::env::set_var("XDG_CACHE_HOME", &cache);
            }
        }
    }
    let launch = platform::launch(app)?;
    let _session = bridge::Session::start(app);
    let mut settings = launch.advanced.clone();
    // The stock Qualcomm driver throws a C++ exception from pipeline creation for
    // translated vertex shaders, which Rust cannot unwind: the process aborts.
    // shortcut: "no custom driver" stands for "stock Qualcomm"; check the device name if other SoCs matter.
    if settings.safe_gpu_shaders && !settings.custom_driver && settings.shader_mode == crate::settings::ShaderMode::Gpu {
        log::warn!("GPU vertex shaders on the system driver: using Auto (safe_gpu_shaders)");
        platform::message(app, "GPU vertex shaders crash the system driver, using Auto. Turn off the guard in Performance settings to test.");
        settings.shader_mode = crate::settings::ShaderMode::Auto;
    }
    // The game runs as if the switch were off, on the renderer's side too.
    if settings.frame_generation && !app.internal_data_path().is_some_and(|files| framegen::shaders_ready(&files.join("lsfg"))) {
        log::warn!("frame generation is on with no imported shaders: off for this run");
        platform::message(app, "Frame generation is off for this game: no Lossless.dll has been imported. Import yours in Performance settings.");
        settings.frame_generation = false;
    }
    // Read by Mesa when the custom driver creates its device, which happens below.
    if settings.custom_driver && settings.turnip_sysmem {
        std::env::set_var("TU_DEBUG", "sysmem");
        log::info!("custom driver: TU_DEBUG=sysmem");
    }
    zakuro_gpu::backend::set_renderer_options(settings.renderer_options());
    // Declared before surfaces/core so custom libraries outlive every Vulkan object.
    let driver = crate::driver::Driver::load(launch.driver.as_ref())?;
    let mut paused = false;
    let (mut keyboard_shown, mut keyboard_refused) = (false, false);
    for axis in [
        Axis::Z,
        Axis::Rz,
        Axis::HatX,
        Axis::HatY,
        Axis::Ltrigger,
        Axis::Rtrigger,
        Axis::Brake,
        Axis::Gas,
    ] {
        app.enable_motion_axis(axis);
    }
    let mut surface: Option<Surface> = None;
    let mut second: Option<Surface> = None;
    // whether this second-display window already tried joining the renderer's device
    let mut second_join_tried = false;
    // how often this second-display window's surface was rebuilt after a present error
    let mut second_rebuilds = 0u32;
    // which of Game's second-display surfaces `second` draws to (closeSecondDisplay names it)
    let mut second_generation = 0i32;
    // development A/B switch: adb shell setprop debug.zakuro.second_readback 1
    let force_second_readback = platform::system_property(c"debug.zakuro.second_readback").as_deref() == Some("1");
    let mut recall = crate::recall::Recall::new(launch.recall_fate);
    // The main presenter while Android has taken its window away (app switch).
    let mut parked: Option<Surface> = None;
    let mut system: Option<System> = None;
    let mut hold: Option<Instant> = None;
    let (mut pace_since, mut pace_frames, mut panel_outruns_60) = (Instant::now(), 0u32, false);
    let mut audio: Option<Audio> = None;
    let mut sensors = Sensors::new();
    let mut input = Input::default();
    let (mut resumed, mut focused, mut destroy) = (false, false, false);
    let mut rotation = platform::rotation(app).unwrap_or(0);
    let mut failure = None;
    let frame_time = Duration::from_secs_f64(zakuro_core::CYCLES_PER_FRAME as f64 / 268_111_856.0);
    let mut emulation_interval = settings.emulation_interval(frame_time);
    let mut effective_speed = settings.speed_limit;
    let mut display_paced = effective_speed == 100 && settings.frame_cap == 60;
    let present_interval = settings.presentation_interval();
    let mut next_present = Instant::now();
    let mut present_switches = 0u32;
    // the last iteration left out a repeat, so the timer, not FIFO, paces this pair of refreshes
    let mut after_skip = false;
    let mut stats_start = Instant::now();
    let mut stats_frames = 0u32;
    let mut stats_cycles = 0u64;
    let mut next_frame = Instant::now();
    let mut retry_audio = Instant::now();
    let mut benchmark_start = Instant::now();
    let mut benchmark_frames = 0u32;
    let mut benchmark_cycles = 0u64;
    let mut benchmark_presented = 0u32;
    let mut core_time = Duration::ZERO;
    // Averages hide hitches: track the worst frame and frames over budget.
    let (mut worst_core, mut worst_frame, mut slow_frames) = (Duration::ZERO, Duration::ZERO, 0u32);
    let mut present_time = Duration::ZERO;
    let mut last_hitch_log: Option<Instant> = None;
    // The HUD's second: emulation work, worst whole frame, frames over 20 ms (vsync frames are ~16.7 ms).
    let (mut hud_work, mut hud_worst, mut hud_frames, mut hud_slow) = (Duration::ZERO, Duration::ZERO, 0u32, 0u32);
    // Shader compiles (pipelines, vertex programs) at the last hitch line and HUD update.
    let compiles = || {
        let load = |counter: &std::sync::atomic::AtomicU32| counter.load(std::sync::atomic::Ordering::Relaxed);
        (load(&zakuro_gpu::PIPELINES_COMPILED), load(&zakuro_gpu::PROGRAMS_COMPILED))
    };
    let (mut hitch_compiles, mut hud_compiles) = (compiles(), compiles());
    // Textures read ahead of their draws at the last hitch line: read, drawn, written over, waited for.
    let textures_ahead = || zakuro_gpu::TEXTURES_AHEAD.each_ref().map(|counter| counter.load(std::sync::atomic::Ordering::Relaxed));
    let mut hitch_ahead = textures_ahead();
    let mut hud_game = zakuro_core::GAME_FRAMES.load(std::sync::atomic::Ordering::Relaxed);
    // the performance overlay's frame times: the time between the game's own pictures
    let (mut overlay_game, mut overlay_at) = (hud_game, Instant::now());
    let mut hud_distinct = pictures_shown();
    let mut told_frame_generation_failed = false;
    let mut frame_generation = app.internal_data_path().map(|files| framegen::FrameGenOptions {
        multiplier: if settings.frame_generation_multiplier >= 4 { 4 } else { 2 },
        flow_percent: settings.frame_generation_flow.clamp(25, 100) as u32,
        dir: files.join("lsfg"),
    });
    // Benchmark window baselines: game pictures, distinct pictures, interpolation counts (between, rough, off beat).
    let (mut bench_game, mut bench_distinct, mut bench_counts) = (hud_game, hud_distinct, (0u64, 0u64, 0u64));
    let hint_target = if emulation_interval.is_zero() { frame_time / 4 } else { emulation_interval };
    platform::start_performance_hints(app, hint_target.as_nanos() as i64);
    // what keeps the game from running, logged on every change: a screen that stays black after the lid or an app switch
    // otherwise leaves no trace of which of the four was missing
    let mut logged_run_state = None;
    loop {
        let active = resumed && focused && !paused && surface.is_some();
        let timeout = if active {
            // ms-granular wakeup: stop 1 ms short, the tail is spun below.
            next_frame
                .saturating_duration_since(Instant::now())
                .saturating_sub(Duration::from_millis(1))
        } else {
            Duration::from_millis(250)
        };
        app.poll_events(Some(timeout), |event| {
            let PollEvent::Main(event) = event else {
                return;
            };
            match event {
                MainEvent::InitWindow { .. } => {
                    // Back from an app switch: same device, so GPU images stay shared at full resolution.
                    let reattached = match (parked.take(), app.native_window()) {
                        (Some(mut s), Some(window)) => match s.reattach(window) {
                            Ok(()) => {
                                surface = Some(s);
                                next_frame = Instant::now();
                                true
                            }
                            Err(e) => {
                                log::warn!("could not reattach the window ({e}), starting a new presenter");
                                false
                            }
                        },
                        _ => false,
                    };
                    if let (false, Some(window)) = (reattached, app.native_window()) {
                        match Surface::new(window, &geometry::display(&settings, false, second.is_some()), driver.entry.clone()) {
                            Ok(s) => {
                                // Keep the default mailbox path at every speed; the guest timer controls game speed.
                                if system.is_some() {
                                    // Only when reattaching failed: the renderer keeps its device, so screens are read back.
                                    log::warn!("window recreated: presentation now uses GPU readback on the new Vulkan device");
                                }
                                surface = Some(s);
                                next_frame = Instant::now();
                            }
                            Err(e) => failure = Some(e),
                        }
                    }
                }
                MainEvent::TerminateWindow { .. } => {
                    // Keep the presenter's device while a game runs; only the surface goes with the window.
                    if let (Some(mut s), true) = (surface.take(), system.is_some()) {
                        s.presenter.detach_surface();
                        parked = Some(s);
                    }
                    audio = None;
                    input = Input::default();
                    bridge::clear_input();
                }
                MainEvent::WindowResized { .. } | MainEvent::ContentRectChanged { .. } => {
                    if let Some(s) = &mut surface {
                        s.resize();
                    }
                    input.state.touch = None;
                    input.finger = None;
                }
                MainEvent::ConfigChanged { .. } => {
                    rotation = platform::rotation(app).unwrap_or(rotation);
                    if let Some(s) = &mut surface {
                        s.resize();
                    }
                }
                MainEvent::Resume { .. } => {
                    resumed = true;
                    next_frame = Instant::now();
                }
                MainEvent::GainedFocus => {
                    focused = true;
                    next_frame = Instant::now();
                }
                MainEvent::LostFocus => {
                    focused = false;
                    audio = None;
                    input = Input::default();
                    bridge::clear_input();
                }
                MainEvent::Pause | MainEvent::Stop => {
                    resumed = false;
                    audio = None;
                    input = Input::default();
                    bridge::clear_input();
                }
                MainEvent::Destroy => {
                    destroy = true;
                    surface = None;
                    parked = None;
                    audio = None;
                }
                MainEvent::InputAvailable => input.read(app, surface.as_ref(), &settings, paused),
                MainEvent::RedrawNeeded { .. } => {
                    if let (Some(s), Some(system)) = (&mut surface, &mut system) {
                        if let Err(e) = s.present(system, (settings.right_stick == RightStick::Cursor).then_some(input.cursor), Repeats::Show) {
                            if !matches!(e, PresentError::OutOfDate) {
                                failure = Some(e.to_string());
                            }
                        }
                    }
                }
                _ => {}
            }
            if let Some(sensors) = &mut sensors {
                sensors.set_active(resumed && focused && !paused && settings.motion_enabled && surface.is_some());
            }
            if !(resumed && focused && !paused && surface.is_some()) {
                benchmark_frames = 0;
                benchmark_cycles = 0;
                benchmark_presented = 0;
                stats_cycles = 0;
                stats_frames = 0;
                stats_start = Instant::now();
                (hud_work, hud_worst, hud_frames, hud_slow) = (Duration::ZERO, Duration::ZERO, 0, 0);
                core_time = Duration::ZERO;
                present_time = Duration::ZERO;
            }
        });
        let run_state = (resumed, focused, paused, surface.is_some());
        if logged_run_state != Some(run_state) {
            log::info!(
                "run state: resumed={} focused={} menu_paused={} has_surface={} -> {}",
                run_state.0, run_state.1, run_state.2, run_state.3,
                if resumed && focused && !paused && run_state.3 { "running" } else { "not running" }
            );
            logged_run_state = Some(run_state);
        }
        for command in bridge::pending() {
            match command {
                Command::Pause => {
                    paused = true;
                    audio = None;
                    input = Input::default();
                    bridge::clear_input();
                }
                Command::Resume => {
                    paused = false;
                    next_frame = Instant::now();
                    overlay_at = next_frame; // the pause is not a frame
                }
                Command::Exit => destroy = true,
                Command::Restart => {
                    system = None;
                    if let Some(s) = &mut surface {
                        s.cpu_images = [None, None, None];
                    }
                    if let Some(s) = &mut second {
                        s.cpu_images = [None, None, None];
                    }
                    audio = None;
                    input = Input::default();
                    bridge::clear_input();
                    next_frame = Instant::now();
                    platform::message(app, "Restarting game");
                }
                Command::Recalibrate => {
                    if let Some(sensors) = &mut sensors {
                        sensors.recalibrate();
                    }
                    platform::message(app, "Hold the device still briefly to recalibrate motion");
                }
                Command::Swap => {
                    settings.swap_screens = !settings.swap_screens;
                    if let Some(surface) = &mut surface {
                        surface.configure(&geometry::display(&settings, false, second.is_some()));
                    }
                    if let Some(external) = &mut second {
                        external.configure(&geometry::display(&settings, true, true));
                    }
                    input.state.touch = None;
                    input.finger = None;
                    bridge::clear_input();
                }
                Command::Recall(turn) => {
                    if let Some(system) = &mut system {
                        match recall.recall(system, turn) {
                            Ok(()) => platform::message(app, &format!("Back to turn {turn}")),
                            Err(error) => platform::message(app, &error),
                        }
                        audio = None;
                        input = Input::default();
                        bridge::clear_input();
                        next_frame = Instant::now();
                    }
                }
                Command::Save(slot) | Command::Load(slot) | Command::LoadAnyway(slot) => {
                    let loading = !matches!(command, Command::Save(_));
                    if loading {
                        recall.reset();
                    }
                    if let Some(system) = &mut system {
                        let id = system
                            .title
                            .as_ref()
                            .map(|title| title.program_id())
                            .unwrap_or(0);
                        let path = crate::storage::state_path(&launch.data, id, slot);
                        let files = if matches!(command, Command::LoadAnyway(_)) {
                            zakuro_core::state::Files::Trust
                        } else {
                            zakuro_core::state::Files::Check
                        };
                        let result = if loading {
                            crate::storage::load(&path)
                                .map_err(zakuro_core::state::LoadError::Refused)
                                .and_then(|bytes| system.load_state_with(&bytes, files))
                        } else {
                            system
                                .save_state()
                                .and_then(|bytes| crate::storage::save(&path, &bytes))
                                .map_err(zakuro_core::state::LoadError::Refused)
                        };
                        match result {
                            Ok(()) => platform::message(
                                app,
                                &format!("{} slot {slot}", if loading { "Loaded" } else { "Saved" }),
                            ),
                            // the player decides: Game asks, and sends LoadAnyway(slot) on yes
                            Err(zakuro_core::state::LoadError::FilesChanged(why)) => {
                                platform::ask_load_anyway(app, slot, &why)
                            }
                            Err(zakuro_core::state::LoadError::Refused(error)) => {
                                platform::message(app, &error)
                            }
                        }
                        audio = None;
                        input = Input::default();
                        bridge::clear_input();
                        next_frame = Instant::now();
                    } else {
                        platform::message(app, "Game has not started yet");
                    }
                }
            }
        }
        // a title waiting on the software keyboard gets an Android text dialog
        if let Some(system) = &mut system {
            if let Some((text, button)) = bridge::keyboard_answer() {
                let refused = system.keyboard_request().is_some_and(|request| {
                    button + 1 >= request.buttons.len() && !request.accepts(&text)
                });
                if refused {
                    keyboard_shown = false;
                } else {
                    system.answer_keyboard(&text, button);
                }
                keyboard_refused = refused;
            }
            match system.keyboard_request() {
                Some(request) if !keyboard_shown => {
                    platform::show_keyboard(app, request, keyboard_refused);
                    keyboard_shown = true;
                }
                None => (keyboard_shown, keyboard_refused) = (false, false),
                _ => {}
            }
        }
        if let Some((window, generation)) = bridge::second_surface() {
            second = None;
            second_generation = generation;
            second_join_tried = false;
            second_rebuilds = 0;
            if settings.dual_display {
                if let Some(window) = window {
                    let external_settings = geometry::display(&settings, true, true);
                    let device = surface
                        .as_ref()
                        .filter(|_| !settings.gpu_readback && !force_second_readback)
                        .and_then(|main| main.presenter.shared_device());
                    let made = match device {
                        Some(device) => match Surface::with_shared(window.clone(), &external_settings, device) {
                            Ok(external) => {
                                log::info!("second display shows the renderer's images straight from the GPU");
                                Ok(external)
                            }
                            Err(error) => {
                                log::warn!("second display falls back to GPU readback, {error}");
                                Surface::new(window, &external_settings, driver.entry.clone())
                            }
                        },
                        None => Surface::new(window, &external_settings, driver.entry.clone()),
                    };
                    match made {
                        Ok(external) => second = Some(external),
                        Err(error) => {
                            platform::close_second_display(app, second_generation, &format!("Second display unavailable: {error}"));
                        }
                    }
                }
            }
            if let Some(main) = &mut surface {
                main.configure(&geometry::display(&settings, false, second.is_some()));
            }
            input.state.touch = None;
            input.finger = None;
            bridge::clear_input();
        }
        // The second display's window can arrive before the main surface (and its shared
        // device) exists; join the renderer's device once it does (plan R05).
        if !second_join_tried && !settings.gpu_readback && !force_second_readback {
            let shared = surface.as_ref().and_then(|main| main.presenter.shared_device());
            if let (Some(device), Some(external)) = (shared, second.as_ref()) {
                second_join_tried = true;
                if !external.shared {
                    let window = external.window.0.clone();
                    let external_settings = external.settings.clone();
                    // the old presenter (and its own device) goes first
                    second = None;
                    match Surface::with_shared(window.clone(), &external_settings, device) {
                        Ok(joined) => {
                            log::info!("second display joined the renderer's device: shown straight from the GPU");
                            second = Some(joined);
                        }
                        Err(error) => {
                            log::warn!("second display stays on GPU readback, {error}");
                            match Surface::new(window, &external_settings, driver.entry.clone()) {
                                Ok(again) => second = Some(again),
                                Err(error) => {
                                    platform::close_second_display(app, second_generation, &format!("Second display unavailable: {error}"));
                                    if let Some(main) = &mut surface {
                                        main.configure(&geometry::display(&settings, false, false));
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if let Some(sensors) = &mut sensors {
            sensors.set_active(
                resumed && focused && !paused && settings.motion_enabled && surface.is_some(),
            );
        }
        if let Some(error) = failure.take() {
            return Err(error);
        }
        if destroy {
            break;
        }
        if !(resumed && focused && !paused && surface.is_some()) {
            continue;
        }
        let s = surface.as_mut().unwrap();
        if system.is_none() {
            let device = s.presenter.shared_device();
            if settings.custom_driver && settings.hardware_renderer && device.is_none() {
                return Err("The selected custom driver cannot supply the Vulkan device required by this renderer. Choose Software 3D rendering or System driver.".into());
            }
            s.shared = device.is_some() && !settings.gpu_readback;
            let config = Config {
                recompiled: settings.aot.then(|| launch.code.clone()),
                require_recompiled: settings.aot,
                new3ds: settings.new_3ds,
                language: settings.language as u8,
                slider_3d: settings.slider_3d,
                skip_idle_loops: settings.skip_idle_loops,
                request_wait_idle: settings.request_wait_idle,
                interpolate: settings.interpolate_on_main(second.is_some()) && s.shared,
                data_dir: Some(launch.data.clone()),
                // DLC CIAs ExaltDS's setup put beside the game: launch.game is <version>/game/game.3ds, the DLC
                // is in <version>/dlc
                dlc: launch.game.parent().and_then(std::path::Path::parent).map(|version| dlc_files(&version.join("dlc"))).unwrap_or_default(),
                hardware_renderer: settings.hardware_renderer,
                texture_packs: launch.texture_packs,
                resolution: launch.resolution,
                device,
                ..Config::default()
            };
            // HD movies the player imported decode with MediaCodec
            crate::movie_codec::install();
            let mut loaded =
                zakuro_core::loader::load(&launch.game, config).map_err(|e| e.to_string())?;
            if settings.region >= 0 {
                loaded.config.region = settings.region as u8;
            }
            BONUS_BOX.store(settings.bonus_box, std::sync::atomic::Ordering::Release);
            // The loader selected only enhancements matching this title/build.
            for cheat in loaded.cheats.iter_mut().filter(|cheat| cheat.builtin) {
                cheat.enabled = settings.enhancements.contains(&cheat.name);
            }
            for name in &settings.enhancements {
                if !loaded
                    .cheats
                    .iter()
                    .any(|cheat| cheat.builtin && &cheat.name == name)
                {
                    platform::message(
                        app,
                        &format!("Enhancement unavailable for this title/build: {name}"),
                    );
                }
            }
            let available: Vec<_> = loaded
                .cheats
                .iter()
                .filter(|cheat| cheat.builtin)
                .take(32)
                .map(
                    |cheat| serde_json::json!({"name": cheat.name, "note": cheat.notes.join("\n")}),
                )
                .collect();
            let metadata = serde_json::to_vec(&available).map_err(|e| e.to_string())?;
            if metadata.len() <= 64 * 1024 {
                if let Err(error) = crate::storage::save(
                    &launch.data.join("available-enhancements.json"),
                    &metadata,
                ) {
                    platform::message(
                        app,
                        &format!("Could not publish available enhancements: {error}"),
                    );
                }
            }
            if settings.interpolate
                && (!settings.interpolate_on_main(second.is_some())
                    || !s.shared
                    || !loaded.gpu.interpolates())
            {
                platform::message(app, "Frame interpolation requires shared GPU presentation");
            }
            if settings.hardware_renderer && !loaded.gpu.draws_on_gpu() {
                return Err("Could not start the Vulkan hardware renderer. Select Software 3D rendering to troubleshoot, or use a compatible Vulkan 1.3 driver.".into());
            }
            if !loaded.gpu.shows_directly() {
                log::warn!("Vulkan renderer is not sharing the presentation device");
            }
            system = Some(loaded);
            next_frame = Instant::now();
            hold = settings.warm_before_start.then(Instant::now);
        }
        // the first frame waits for the launch warm-up (30 s at most), the window staying alive meanwhile
        if let Some(since) = hold {
            use std::sync::atomic::Ordering::Relaxed;
            let left = zakuro_gpu::WARM_LEFT.each_ref().map(|n| n.load(Relaxed));
            if left != [0, 0] && since.elapsed() < WARM_HOLD_CAP {
                platform::stats(app, &format!("Preparing shaders... {} left", left[0] + left[1]));
                next_frame = Instant::now() + Duration::from_millis(100);
                continue;
            }
            let queued = zakuro_gpu::WARM_QUEUED.each_ref().map(|n| n.load(Relaxed));
            log::info!("held the first frame {:?} for shader warm-up: programs {}/{} warmed, pipelines {}/{} warmed{}",
                since.elapsed(), queued[0].saturating_sub(left[0]), queued[0], queued[1].saturating_sub(left[1]), queued[1],
                if left == [0, 0] { "" } else { " (cap reached)" });
            platform::stats(app, "");
            hold = None;
            next_frame = Instant::now();
        }
        if Instant::now() + Duration::from_millis(2) < next_frame {
            continue;
        }
        // FIFO already waits for vsync; spinning here would only burn the main core.
        if !(s.presenter.waits_for_display() && display_paced) {
            while Instant::now() < next_frame {
                std::thread::yield_now();
            }
        }
        input.read(app, Some(s), &settings, paused);
        let motion = if settings.motion_enabled {
            sensors.as_mut().and_then(|s| s.sample(rotation))
        } else {
            None
        };
        let system = system.as_mut().unwrap();
        let interpolate = settings.interpolate_on_main(second.is_some())
            && s.shared
            && system.gpu.shows_directly();
        if system.gpu.interpolates() != interpolate {
            system.set_interpolation(interpolate);
        }
        let virtual_input = bridge::input();
        let speed = if input.fast_forward(&settings, &virtual_input) { settings.fast_forward_speed } else { settings.speed_limit };
        if speed != effective_speed {
            effective_speed = speed;
            let mut paced = settings.clone();
            paced.speed_limit = speed;
            emulation_interval = paced.emulation_interval(frame_time);
            display_paced = speed == 100 && settings.frame_cap == 60;
            next_frame = Instant::now();
            let target = if emulation_interval.is_zero() { frame_time / 4 } else { emulation_interval };
            platform::start_performance_hints(app, target.as_nanos() as i64);
            log::info!("Fast-forward speed changed: {}%", speed);
        }
        let mut configured = input.configured(&settings, &virtual_input, motion);
        if let (Some(external), Some((x, y, width, height))) = (&second, bridge::second_touch()) {
            configured.touch =
                geometry::touch(&external.settings, width, height, x, y).or(configured.touch);
        }
        system.set_input(configured);
        if benchmark_frames == 0 {
            benchmark_start = Instant::now();
        }
        let core_start = Instant::now();
        let usage_before = ThreadUsage::now();
        for part in &zakuro_gpu::FRAME_NS {
            part.store(0, std::sync::atomic::Ordering::Relaxed);
        }
        let cycles_before = system.cpu.cycles;
        let outcome = system.run_frame();
        // Recall Fate asked for from the game's own map menu
        if let Some(outcome) = recall.after_frame(system) {
            match outcome {
                Ok(text) => platform::message(app, &text),
                Err(error) => platform::message(app, &error),
            }
            audio = None;
            input = Input::default();
            bridge::clear_input();
            next_frame = Instant::now();
        }
        let cycles = system.cpu.cycles.saturating_sub(cycles_before);
        stats_cycles += cycles;
        benchmark_cycles += cycles;
        let work = core_start.elapsed();
        let usage = ThreadUsage::now().since(usage_before);
        core_time += work;
        // Emulation work only: under FIFO the present below includes the vsync wait,
        // which would read as a full 16.7 ms frame and over-boost the clocks.
        platform::report_frame(app, work.as_nanos() as i64);
        {
            let drawn = zakuro_core::GAME_FRAMES.load(std::sync::atomic::Ordering::Relaxed);
            let new = drawn.wrapping_sub(overlay_game);
            if new > 0 {
                let now = Instant::now();
                // several pictures in one loop (fast-forward) share the time evenly; a paused stretch is one long frame
                let each = now.duration_since(overlay_at) / new.min(8) as u32;
                for _ in 0..new.min(8) {
                    bridge::record_frame(each);
                }
                (overlay_game, overlay_at) = (drawn, now);
            }
        }
        worst_core = worst_core.max(core_start.elapsed());
        let sound = system.take_audio();
        if audio.as_ref().is_some_and(Audio::disconnected) {
            audio = None;
        }
        if audio.is_none() && Instant::now() >= retry_audio {
            audio = Audio::open(settings.audio_queue_managed, settings.low_latency_audio)
                .inspect_err(|e| log::warn!("AAudio: {e}"))
                .ok();
            retry_audio = Instant::now() + Duration::from_secs(2);
        }
        if let Some(audio) = &audio {
            audio.push(&sound, if settings.mute { 0.0 } else { settings.volume });
        }
        match outcome {
            FrameOutcome::Completed => {}
            FrameOutcome::Exited => break,
            FrameOutcome::Faulted => return Err(format!("game faulted: {}", system.debug_output)),
        }
        let present_start = Instant::now();
        // Under FIFO the display is the cap; a timer gate would drop frames that arrive a hair early.
        // fast-forward and other frame caps go without: the panel paces the generated pictures
        let failed = s.presenter.frame_generation_failed();
        if failed && !told_frame_generation_failed {
            told_frame_generation_failed = true;
            platform::message(app, "Frame generation could not start on this device or driver. The game goes on without it.");
        }
        let generating = settings.frame_generation && !failed && display_paced && s.shared && settings.frame_cap == 60;
        let generation = frame_generation.as_ref().filter(|_| generating);
        s.presenter.set_frame_generation(generation);
        s.set_rate(generation.map_or(60.0, |options| options.per_tick() as f32 * 60.0));
        s.presenter.set_vsync((settings.vsync_pacing || generating) && display_paced);
        s.presenter.set_short_queue(settings.short_vsync_queue);
        s.presenter.set_extra_images(u32::from(present_switches & 2 != 0));
        let vsync = s.presenter.waits_for_display() && display_paced;
        let repeats = Repeats::chosen(present_switches, generating);
        let mut skipped_repeat = false;
        if vsync || present_start >= next_present {
            match s.present(
                system,
                (settings.right_stick == RightStick::Cursor).then_some(input.cursor),
                repeats,
            ) {
                Ok(false) => skipped_repeat = true,
                Ok(true) => {
                    let extra = framegen::EXTRA_PRESENTS.swap(0, std::sync::atomic::Ordering::Relaxed) as u32;
                    stats_frames += 1 + extra;
                    benchmark_presented += 1 + extra;
                },
                Err(PresentError::OutOfDate) => {}
                Err(e) => return Err(e.to_string()),
            }
            if let Some(external) = &mut second {
                // Separate Vulkan devices cannot consume the main renderer's image views.
                let presented = external.present(
                    system,
                    (settings.right_stick == RightStick::Cursor).then_some(input.cursor),
                    repeats,
                );
                // OutOfDate already recreated the swapchain
                if let Some(error) = presented.err().filter(|e| !matches!(e, PresentError::OutOfDate)) {
                    // A lost surface (VK_ERROR_SURFACE_LOST_KHR) is usually recoverable: make a new
                    // VkSurfaceKHR and swapchain on the same window, on GPU readback if the shared
                    // device will not take it again. Only a few times per window, so a dead
                    // display cannot rebuild every frame.
                    let old = second.take().expect("the second display is presenting");
                    let rebuilt = (second_rebuilds < SECOND_REBUILDS)
                        .then(|| {
                            second_rebuilds += 1;
                            log::warn!("second display: {error}; rebuilding its surface ({second_rebuilds}/{SECOND_REBUILDS})");
                            let shared = (old.shared && !settings.gpu_readback && !force_second_readback)
                                .then(|| s.presenter.shared_device())
                                .flatten();
                            rebuild_second(old, shared, driver.entry.clone())
                        });
                    match rebuilt {
                        Some(Ok(again)) => second = Some(again),
                        rebuilt => {
                            let reason = match rebuilt {
                                Some(Err(rebuild)) => format!("{error}; rebuilding it failed: {rebuild}"),
                                _ => error.to_string(),
                            };
                            s.configure(&geometry::display(&settings, false, false));
                            bridge::clear_input();
                            platform::close_second_display(app, second_generation, &format!("Second display disconnected: {reason}"));
                        }
                    }
                }
            }
            next_present = (next_present + present_interval).max(present_start);
        }
        let present = present_start.elapsed();
        present_time += present;
        let frame = core_start.elapsed();
        (hud_work, hud_worst, hud_frames) = (hud_work + work, hud_worst.max(frame), hud_frames + 1);
        hud_slow += u32::from(frame > Duration::from_millis(20));
        worst_frame = worst_frame.max(frame);
        slow_frames += u32::from(frame > Duration::from_micros(16_000));
        if frame > Duration::from_millis(25)
            && last_hitch_log.is_none_or(|last| last.elapsed() >= Duration::from_secs(1))
        {
            last_hitch_log = Some(Instant::now());
            let timestamp_ms = SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default().as_millis();
            // Compiles since the previous hitch line: tells shader work from other stalls.
            let now = compiles();
            let since = (now.0.wrapping_sub(hitch_compiles.0), now.1.wrapping_sub(hitch_compiles.1));
            hitch_compiles = now;
            log::info!("frame hitch timestamp_ms={timestamp_ms} core_ms={:.2} present_ms={:.2} total_ms={:.2} core_over_budget={} present_over_budget={} pipelines_compiled={} programs_compiled={}",
                work.as_secs_f64() * 1000.0, present.as_secs_f64() * 1000.0, frame.as_secs_f64() * 1000.0,
                work > Duration::from_nanos(16_666_667), present > Duration::from_nanos(16_666_667),
                since.0, since.1);
            // where this frame's emulation time went (nested: gpu holds decode/vertices/upload/submit)
            let parts: Vec<String> = zakuro_gpu::FRAME_PARTS.iter().zip(&zakuro_gpu::FRAME_NS)
                .map(|(name, ns)| format!("{name}_ms={:.2}", ns.load(std::sync::atomic::Ordering::Relaxed) as f64 / 1e6)).collect();
            let ahead = textures_ahead();
            let since: Vec<String> = ahead.iter().zip(hitch_ahead).map(|(now, then)| now.wrapping_sub(then).to_string()).collect();
            hitch_ahead = ahead;
            log::info!("frame hitch parts {} textures_ahead={}", parts.join(" "), since.join("/"));
            // the emulation thread's own CPU time against the frame's: far less means it waited,
            // was preempted (involuntary switches) or paged in (major faults) rather than worked
            log::info!("frame hitch thread cpu_ms={:.2} voluntary_switches={} involuntary_switches={} minor_faults={} major_faults={}",
                usage.cpu.as_secs_f64() * 1000.0, usage.voluntary, usage.involuntary, usage.minor_faults, usage.major_faults);
        }
        benchmark_frames += 1;
        if stats_start.elapsed() >= Duration::from_secs(1) {
            let elapsed = stats_start.elapsed();
            let (fps, speed) = emulation_rates(stats_cycles, elapsed);
            // pictures the game itself drew: Ultra Moon shows 60 refreshes but 30 of these
            let game = zakuro_core::GAME_FRAMES.load(std::sync::atomic::Ordering::Relaxed);
            let game_fps = game.wrapping_sub(hud_game) as f64 / elapsed.as_secs_f64();
            hud_game = game;
            let distinct = pictures_shown();
            let distinct_fps = distinct.wrapping_sub(hud_distinct) as f64 / elapsed.as_secs_f64();
            hud_distinct = distinct;
            if settings.show_fps {
                let now = compiles();
                let new = now.0.wrapping_sub(hud_compiles.0) + now.1.wrapping_sub(hud_compiles.1);
                hud_compiles = now;
                platform::stats(
                    app,
                    &format!(
                        "{:.1} FPS ({:.0}%) | {:.0} game | {:.0} distinct | {:.1} shown\nemu {:.1} ms | worst {:.1} ms | {} slow | {} compiles",
                        fps, speed, game_fps, distinct_fps, f64::from(stats_frames) / elapsed.as_secs_f64(),
                        hud_work.as_secs_f64() * 1000.0 / f64::from(hud_frames.max(1)), hud_worst.as_secs_f64() * 1000.0, hud_slow, new
                    ),
                );
            }
            (hud_work, hud_worst, hud_frames, hud_slow) = (Duration::ZERO, Duration::ZERO, 0, 0);
            stats_frames = 0;
            stats_cycles = 0;
            stats_start = Instant::now();
        }
        if benchmark_frames == 300 {
            let waits = zakuro_gpu::take_wait_stats();
            let by = zakuro_gpu::take_caller_stats();
            let ms = |i: usize| format!("{}/{:.1}ms", by[i].0, by[i].1.as_secs_f64() * 1000.0);
            let elapsed = benchmark_start.elapsed().as_secs_f64();
            let (audio_ms, underruns) = audio.as_ref().map_or((0.0, 0), Audio::take_stats);
            let short_presses = std::mem::take(&mut input.short_presses);
            let (fps, speed) = emulation_rates(benchmark_cycles, benchmark_start.elapsed());
            let (game_now, distinct_now) = (
                zakuro_core::GAME_FRAMES.load(std::sync::atomic::Ordering::Relaxed),
                pictures_shown(),
            );
            let bench_game_fps = game_now.wrapping_sub(bench_game) as f64 / elapsed;
            let bench_distinct_fps = distinct_now.wrapping_sub(bench_distinct) as f64 / elapsed;
            let counts = system.interpolation_counts();
            let fg = framegen::take_stats();
            // development A/B switch, see zakuro_gpu::EXPERIMENT
            let experiment = platform::system_property(c"debug.zakuro.experiment").and_then(|text| text.parse::<u32>().ok()).unwrap_or(0);
            if zakuro_gpu::EXPERIMENT.swap(experiment, std::sync::atomic::Ordering::Relaxed) != experiment {
                log::info!("experiment {experiment} from the next benchmark window (debug.zakuro.experiment)");
            }
            // present scheduling switches: 1 always leave out presents that repeat the last
            // picture, 4 always show them (default: left out while the GPU is behind), 2 one
            // more swapchain image
            let switches = platform::system_property(c"debug.zakuro.present").and_then(|text| text.parse::<u32>().ok()).unwrap_or(0);
            if switches != present_switches {
                log::info!("present switches {switches} from the next benchmark window (debug.zakuro.present)");
                present_switches = switches;
            }
            let (present_parts, presents) = zakuro_gpu::backend::vulkan::take_present_stats();
            log::info!("present timing presents={} repeats_skipped={} fence_ms={:.3} acquire_ms={:.3} submit_ms={:.3} queue_present_ms={:.3} switches={}",
                presents, REPEATS_SKIPPED.swap(0, std::sync::atomic::Ordering::Relaxed),
                present_parts[0], present_parts[1], present_parts[2], present_parts[3], present_switches);
            log::info!("benchmark frames=300 fps={:.2} speed_percent={:.1} presented_fps={:.2} speed_limit={} core_ms={:.3} present_ms={:.3} worst_core_ms={:.1} worst_frame_ms={:.1} slow={} vsync={} cpu_top={} cpu_bottom={} resolution={} textures={} shared={} gpu_waits={:.2} gpu_wait_ms={:.3} readbacks={:.2} readback_ms={:.3} wb[sync={} fill={} rows={} read={} flush={} pic={} room={}] audio_queue_ms={:.0} audio_underruns={} short_presses={} game_fps={:.2} distinct_fps={:.2} between={} rough={} off_beat={} fg_gpu_ms={:.2} fg_cpu_ms={:.2} fg_passes={}",
                fps, speed,
                f64::from(benchmark_presented) / elapsed, effective_speed,
                core_time.as_secs_f64() * 1000.0 / 300.0,
                present_time.as_secs_f64() * 1000.0 / 300.0, worst_core.as_secs_f64() * 1000.0, worst_frame.as_secs_f64() * 1000.0,
                slow_frames, vsync, CPU_SCREENS[0].swap(0, std::sync::atomic::Ordering::Relaxed), CPU_SCREENS[1].swap(0, std::sync::atomic::Ordering::Relaxed), launch.resolution, launch.texture_packs, s.shared,
                waits.0 as f64 / 300.0, waits.1.as_secs_f64() * 1000.0 / 300.0, waits.2 as f64 / 300.0, waits.3.as_secs_f64() * 1000.0 / 300.0,
                ms(0), ms(1), ms(2), ms(3), ms(4), ms(5), ms(6), audio_ms, underruns, short_presses,
                bench_game_fps, bench_distinct_fps, counts.0.saturating_sub(bench_counts.0), counts.1.saturating_sub(bench_counts.1), counts.2.saturating_sub(bench_counts.2), fg.0, fg.1, fg.2);
            (bench_game, bench_distinct, bench_counts) = (game_now, distinct_now, counts);
            (worst_core, worst_frame, slow_frames) = (Duration::ZERO, Duration::ZERO, 0);
            benchmark_frames = 0;
            benchmark_cycles = 0;
            benchmark_presented = 0;
            core_time = Duration::ZERO;
            present_time = Duration::ZERO;
        }
        // Keep one step of debt for alternating heavy/cheap guest ticks; lifecycle resets above.
        // With vsync pacing the timer is only a ceiling above a 60 Hz panel. A panel that stays
        // at 120 Hz lets that ceiling set the pace, so it becomes exactly 60 Hz once measured.
        if vsync {
            pace_frames += 1;
            if pace_frames == PACE_WINDOW {
                panel_outruns_60 |= outruns_60(pace_frames, pace_since.elapsed());
                if settings.frame_generation && held_at_60(pace_frames, pace_since.elapsed()) {
                    if let Some(options) = frame_generation.as_mut().filter(|options| options.multiplier == 4) {
                        options.multiplier = 2;
                        platform::message(app, "This screen is set to 60 Hz, so frame generation uses 2× instead of 4×. Allow 120 Hz in the Android display settings for 4×.");
                    }
                }
                (pace_since, pace_frames) = (Instant::now(), 0);
            }
        } else {
            (pace_since, pace_frames, panel_outruns_60) = (Instant::now(), 0, false);
        }
        // A repeat left out has no FIFO wait to pace it: it and the present after it each take one
        // 60 Hz refresh by the timer. Both, not only the skipped one: a 1/61 s ceiling on the other
        // makes each pair 0.27 ms short of two refreshes, and the pictures' phase against vsync
        // then wraps every ~2 s, showing one picture for 1 refresh and the next for 3.
        let timed = skipped_repeat || after_skip;
        after_skip = skipped_repeat;
        let step = if !vsync { emulation_interval } else { Duration::from_secs_f64(1.0 / if panel_outruns_60 || timed { 60.0 } else { 61.0 }) };
        next_frame = next_deadline(next_frame, Instant::now(), step);
    }
    Ok(())
}

/// the .cia files in a folder, sorted (none when there is no such folder)
fn dlc_files(dir: &std::path::Path) -> Vec<std::path::PathBuf> {
    let mut files: Vec<std::path::PathBuf> = std::fs::read_dir(dir)
        .map(|entries| entries.filter_map(Result::ok).map(|e| e.path()).filter(|p| p.extension().is_some_and(|x| x.eq_ignore_ascii_case("cia"))).collect())
        .unwrap_or_default();
    files.sort();
    log::error!("DLC: {} .cia file(s) in {}", files.len(), dir.display());
    files
}

/// the calling thread's CPU time, context switches and page faults (getrusage RUSAGE_THREAD),
/// to tell a frame that worked long from one that waited, was preempted or paged in.
#[derive(Clone, Copy, Default)]
struct ThreadUsage {
    cpu: Duration,
    voluntary: i64,
    involuntary: i64,
    minor_faults: i64,
    major_faults: i64,
}

impl ThreadUsage {
    fn now() -> Self {
        #[repr(C)]
        struct Timeval {
            seconds: i64,
            micros: i64,
        }
        /// bionic's struct rusage on 64-bit Android
        #[repr(C)]
        struct Rusage {
            user: Timeval,
            system: Timeval,
            counts: [i64; 14],
        }
        extern "C" {
            fn getrusage(who: i32, usage: *mut Rusage) -> i32;
        }
        const RUSAGE_THREAD: i32 = 1;
        // SAFETY: getrusage only writes the struct it is given, laid out as bionic's
        let mut usage: Rusage = unsafe { std::mem::zeroed() };
        if unsafe { getrusage(RUSAGE_THREAD, &mut usage) } != 0 {
            return Self::default();
        }
        let time = |t: &Timeval| Duration::from_micros((t.seconds * 1_000_000 + t.micros).max(0) as u64);
        // counts: maxrss ixrss idrss isrss minflt majflt nswap inblock oublock msgsnd msgrcv nsignals nvcsw nivcsw
        Self {
            cpu: time(&usage.user) + time(&usage.system),
            minor_faults: usage.counts[4],
            major_faults: usage.counts[5],
            voluntary: usage.counts[12],
            involuntary: usage.counts[13],
        }
    }

    fn since(self, before: Self) -> Self {
        Self {
            cpu: self.cpu.saturating_sub(before.cpu),
            voluntary: self.voluntary - before.voluntary,
            involuntary: self.involuntary - before.involuntary,
            minor_faults: self.minor_faults - before.minor_faults,
            major_faults: self.major_faults - before.major_faults,
        }
    }
}
