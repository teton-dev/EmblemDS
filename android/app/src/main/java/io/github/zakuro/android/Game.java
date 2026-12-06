package io.github.zakuro.android;

import android.app.NativeActivity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.KeyEvent;
import android.content.DialogInterface;

/** Lifecycle and controller events remain owned by NativeActivity and the runtime. */
public final class Game extends NativeActivity {
    // Register bridge exports with ART as well as NativeActivity's native loader.
    static { System.loadLibrary("zakuro_android"); }
    // Shared with bridge.rs.
    static final int PAUSE=0, SAVE=1, LOAD=2, RESTART=3, RECALIBRATE=4, SWAP=5, RESUME=6, EXIT=7, RECALL=8, LOAD_ANYWAY=9;
    private native void nativeCommand(int command);
    private native int nativeFrameTimes(int[] out);
    private native int nativeRecallTurns(int[] out);
    /** Recall Fate (Fire Emblem Awakening): the turns whose player phase can be gone back to, newest first */
    int[] recallTurns() { int[] out=new int[16]; int n=Math.min(nativeRecallTurns(out), out.length); return java.util.Arrays.copyOf(out, n); }
    void command(int command) { nativeCommand(command); }
    Palette palette() { return palette; }
    // ExaltDS: the sidebar replaces the pause grid, and a performance monitor sits in the top-left corner
    private boolean exalt;
    private Sidebar sidebar;
    private PerfOverlay perf;
    /** the performance monitor inside the bottom screen's device HUD bar, shown in place of {@link #perf} while that bar is */
    private PerfOverlay dockedPerf;
    private int perfLevel;
    void setPerfLevel(int level) { perfLevel = level; placePerf(); }
    /** One performance monitor at a time: in the device HUD bar while the bottom screen shows it, else the top-left corner. */
    private void placePerf() {
        boolean inBar = dockedPerf != null && secondDisplay != null && hudBar != null && hudBar.getVisibility() == android.view.View.VISIBLE;
        setPerfLevel(perf, inBar ? 0 : perfLevel);
        setPerfLevel(dockedPerf, inBar ? perfLevel : 0);
    }
    private static void setPerfLevel(PerfOverlay overlay, int level) { if (overlay != null && overlay.level() != level) overlay.setLevel(level); }
    /** ExaltDS's sidebar switch for the device HUD: shown or hidden from the next tick. */
    void setDeviceHud(boolean on) { if (settings != null) settings.values.put("device_hud", on); }
    /** ExaltDS's device HUD on the bottom screen of the second display (the latest one made; see the clock tick). */
    private HudBar hudBar;
    private int batteryLevel = -1;
    private boolean batteryCharging;
    private ExaltTelemetry telemetry;
    /** ExaltDS's opt-in diagnostics, started or stopped when the player changes the switch. */
    void telemetry(boolean on) {
        if (!exalt) return;
        if (on) { if (telemetry == null) telemetry = new ExaltTelemetry(this, this::nativeFrameTimes); telemetry.start(); }
        else if (telemetry != null) telemetry.stop();
    }
    @Override protected void onPause() {
        super.onPause();
        if (telemetry != null) telemetry.pause();
    }
    @Override protected void onActivityResult(int request, int result, android.content.Intent data) {
        super.onActivityResult(request, result, data);
        if (sidebar != null) sidebar.result(request, result, data);
    }
    /** Starts the game again from its saved settings (the sidebar's Apply and restart). */
    void relaunch() {
        String id=getIntent().getStringExtra("game_id");
        android.content.Intent next=new android.content.Intent(getIntent());
        try { GameSettings.load(this,id).apply(next,GameImport.active(this,id)); pendingRestart=next; finish(); }
        catch(Exception e) { showNativeMessage(e.getMessage()); nativeCommand(RESUME); }
    }
    /**
     * EmblemDS: what opens once the game has closed: this game's page (ExaltHome: set it up again, saves) or the game
     * picker (GamePicker: switch or add a game). Null: nothing.
     */
    private android.content.Intent pendingHome;
    void confirmHome() {
        confirmHome("Set up the game again?", "The game closes and the setup screen opens. Unsaved progress is lost; in-game saves, save states, mods and textures are kept.");
    }
    /** Closes the game for its start screen, after asking: title and message say why. */
    void confirmHome(String title, String message) {
        confirmLeave(title, message, new android.content.Intent(getApplicationContext(), ExaltHome.class)
                .putExtra("home", true).putExtra(ExaltHome.EXTRA_GAME, getIntent().getStringExtra("game_id")));
    }
    /** Closes the game for the game picker, after warning that unsaved progress is lost. */
    void confirmPicker() {
        confirmLeave("Switch or add a game?", "The game closes and the game picker opens. Unsaved progress will be lost; in-game saves, save states, mods and textures are kept.",
                new android.content.Intent(getApplicationContext(), GamePicker.class).putExtra(GamePicker.EXTRA_CHOOSE, true));
    }
    private void confirmLeave(String title, String message, android.content.Intent next) {
        confirm(new AlertDialog.Builder(this,palette.dialogTheme()).setTitle(title).setMessage(message)
                .setPositiveButton("Continue",(d,w) -> { pendingHome=next; finish(); }).setNegativeButton("Cancel",null)
                .setOnDismissListener(d -> { if (pendingHome == null) nativeCommand(RESUME); }));
    }
    void confirmQuit() {
        confirm(new AlertDialog.Builder(this,palette.dialogTheme()).setTitle("Quit EmblemDS?").setMessage("Unsaved progress is lost. In-game saves and save states are kept.")
                .setPositiveButton("Quit",(d,w) -> { nativeCommand(EXIT); finishAndRemoveTask(); }).setNegativeButton("Cancel",null)
                .setOnDismissListener(d -> nativeCommand(RESUME)));
    }
    /**
     * When the last edge swipe on the bottom screen was. Where the system has a back gesture there, it also sends Back for
     * the same swipe (to the game, while the game's screen has the keys): that Back is the same request and is ignored.
     */
    private long edgeSwiped = -SWIPE_BACK_MS;
    private static final long SWIPE_BACK_MS = 1000;
    private boolean backOfSwipe() { return android.os.SystemClock.uptimeMillis() - edgeSwiped < SWIPE_BACK_MS; }
    /** A swipe in from an edge of the bottom screen (Game's or the menu's): opens or closes the menu. */
    void edgeSwipe() { edgeSwiped = android.os.SystemClock.uptimeMillis(); toggleMenu(); }
    private void menu() { if (!backOfSwipe()) toggleMenu(); }
    private void toggleMenu() { if (exalt && sidebar != null) { if (sidebar.isOpen()) sidebar.close(); else if (!menuOpen && errorDialog==null) sidebar.open(); } else pauseMenu(); }
    private native void nativeButton(int keyCode, boolean pressed);
    private native void nativeStick(int stick, float x, float y);
    private native void nativeTouch(int mask, float x, float y);
    private native void nativeSecondSurface(android.view.Surface surface, int generation);
    private native void nativeSecondTouch(boolean pressed, float x, float y, int width, int height);
    private native void nativeKeyboard(String text, int button);
    private android.hardware.display.DisplayManager displays;
    private android.app.Presentation secondDisplay;
    /**
     * The bottom screen's display after a failure (a lost Vulkan surface on a custom driver can be transient): the
     * Presentation is made again a few times, further apart each time, while the game is on screen. A failure streak
     * ends with a new foreground session (onStart) or when displays are added, removed or the failed one changes state;
     * its message shows once. Each Presentation's surface has a generation, which native passes back with its failure,
     * so a late failure of a replaced surface can't close the new one. Apart from Game (no native library) so the
     * host's tests can check it. UI thread only.
     */
    static final class SecondDisplayRetry {
        static final int RETRIES = 5;
        static final long FIRST_DELAY_MS = 1000, MAX_DELAY_MS = 16000;
        private int generation, failures;
        private boolean told;
        /** A new Presentation: its surface's generation. */
        int next() { return ++generation; }
        /** Whether a failure is of a surface since replaced: then it is ignored. */
        boolean stale(int failed) { return failed != generation; }
        /** Counts a failure: the delay before trying again, or -1 once the streak has had its tries. */
        long failed() { failures++; return failures > RETRIES ? -1 : Math.min(MAX_DELAY_MS, FIRST_DELAY_MS << (failures - 1)); }
        /** Whether to tell the player: the first failure of a streak. */
        boolean tell() { boolean first = !told; told = true; return first; }
        boolean givenUp() { return failures > RETRIES; }
        void reset() { failures = 0; told = false; }
    }
    private final SecondDisplayRetry secondRetry = new SecondDisplayRetry();
    /** the display the latest Presentation went to, and the state the failed one was in (a change ends the streak) */
    private int secondTarget = -1, failedDisplay = -1, failedDisplayState;
    /** the generation of the surface native was given last: only its own end clears native's window */
    private int secondSurfaceGeneration;
    private boolean secondRetryPending;
    private final Runnable retrySecondDisplay = () -> { secondRetryPending = false; updateSecondDisplay(); };
    /** JNI signature (ILjava/lang/String;)V: native gave up on surface generation; reason is for the player. */
    public void closeSecondDisplay(int generation, String reason) { runOnUiThread(() -> secondDisplayFailed(generation, reason)); }
    private void secondDisplayFailed(int generation, String reason) {
        if (secondRetry.stale(generation)) { android.util.Log.i("Zakuro", "Ignored a failure of replaced second-display surface " + generation + ": " + reason); return; }
        if (secondDisplay != null) { secondDisplay.dismiss(); secondDisplay = null; }
        failedDisplay = secondTarget;
        android.view.Display failed = displays == null ? null : displays.getDisplay(failedDisplay);
        failedDisplayState = failed == null ? android.view.Display.STATE_UNKNOWN : failed.getState();
        long delay = secondRetry.failed();
        android.util.Log.w("Zakuro", "Second display " + failedDisplay + " closed after a failure (" + reason + "); "
                + (delay < 0 ? "not tried again until the game is on screen again or a display changes" : "trying again in " + delay + " ms"));
        if (secondRetry.tell()) showNativeMessage(reason);
        if (delay >= 0 && visible) { secondRetryPending = true; hud.postDelayed(retrySecondDisplay, delay); }
    }
    /** A new failure streak: what failed before is tried again now. */
    private void resetSecondDisplay() {
        secondRetry.reset();
        hud.removeCallbacks(retrySecondDisplay); secondRetryPending = false;
    }
    private final android.hardware.display.DisplayManager.DisplayListener displayListener = new android.hardware.display.DisplayManager.DisplayListener() {
        public void onDisplayAdded(int id) { resetSecondDisplay(); updateSecondDisplay(); }
        public void onDisplayRemoved(int id) { resetSecondDisplay(); updateSecondDisplay(); }
        // changes come often (and from showing the bottom screen itself): only the failed display's state ends a streak
        public void onDisplayChanged(int id) {
            android.view.Display changed = displays.getDisplay(id);
            if (id == failedDisplay && changed != null && changed.getState() != failedDisplayState) resetSecondDisplay();
            updateSecondDisplay();
        }
    };
    /** True from onStart to onStop: the bottom screen only exists while the game is on screen, so Home frees that display. */
    private boolean visible;
    @Override protected void onStart() {
        super.onStart();
        visible = true;
        resetSecondDisplay();
        updateSecondDisplay();
    }
    @Override protected void onStop() {
        visible = false;
        hud.removeCallbacks(retrySecondDisplay); secondRetryPending = false;
        if (secondDisplay != null) { secondDisplay.dismiss(); secondDisplay = null; }
        super.onStop();
    }
    /** The display the bottom screen is shown on, or null when there is only one screen. */
    android.view.Display bottomDisplay() { return secondDisplay == null ? null : secondDisplay.getDisplay(); }
    private void updateSecondDisplay() {
        if (displays == null || settings == null || isFinishing() || !visible) return;
        // Settings are read at launch and every change from the pause menu restarts the game, so this only matters
        // if a setting ever turns live; the presentation must still go with the switch.
        if (!settings.flag("dual_display")) { if (secondDisplay != null) { secondDisplay.dismiss(); secondDisplay = null; } return; }
        android.view.Display[] available = displays.getDisplays(android.hardware.display.DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        int own=getDisplay()==null ? android.view.Display.DEFAULT_DISPLAY : getDisplay().getDisplayId();
        android.view.Display target=null;
        for(android.view.Display candidate:available) if(candidate.getDisplayId()!=own && candidate.isValid()) { target=candidate; break; }
        if(target==null) for(android.view.Display candidate:displays.getDisplays())
            if(candidate.getDisplayId()!=own && candidate.isValid()) { target=candidate; break; }
        if (secondDisplay != null && target != null && secondDisplay.getDisplay().getDisplayId() == target.getDisplayId() && target.isValid()) return;
        if (secondDisplay != null) { secondDisplay.dismiss(); secondDisplay = null; }
        if (target == null || !target.isValid()) { android.util.Log.i("Zakuro", "No second display for the bottom screen"); return; }
        if (secondRetryPending || secondRetry.givenUp()) { android.util.Log.i("Zakuro", "Second display " + target.getDisplayId() + " failed; " + (secondRetryPending ? "tried again shortly" : "not tried again for now")); return; }
        android.util.Log.i("Zakuro", "Bottom screen goes to display " + target.getDisplayId() + " (" + target.getName() + ")");
        android.app.Presentation presentation = new android.app.Presentation(this,target);
        int generation = secondRetry.next();
        secondTarget = target.getDisplayId();
        android.view.SurfaceView surface = new android.view.SurfaceView(presentation.getContext());
        surface.getHolder().addCallback(new android.view.SurfaceHolder.Callback() {
            public void surfaceCreated(android.view.SurfaceHolder holder) { secondSurfaceGeneration = generation; nativeSecondSurface(holder.getSurface(), generation); }
            public void surfaceChanged(android.view.SurfaceHolder holder,int format,int width,int height) { secondSurfaceGeneration = generation; nativeSecondSurface(holder.getSurface(), generation); }
            // a replaced Presentation's surface ending late must not take the new one's away
            public void surfaceDestroyed(android.view.SurfaceHolder holder) { if (generation == secondSurfaceGeneration) nativeSecondSurface(null, generation); }
        });
        // the bottom screen has no system back gesture of its own: a swipe in from either edge opens the menu
        EdgeSwipe back = new EdgeSwipe(getResources().getDisplayMetrics().density, () -> runOnUiThread(this::edgeSwipe));
        surface.setOnTouchListener((v,event) -> {
            // before the focus check: touching the bottom screen can leave the top screen's window without focus
            if (back.onTouch(event, v.getWidth())) return true;
            if (!hasWindowFocus()) return true;
            int action=event.getActionMasked();
            boolean pressed=action != android.view.MotionEvent.ACTION_UP && action != android.view.MotionEvent.ACTION_CANCEL;
            nativeSecondTouch(pressed,event.getX(),event.getY(),v.getWidth(),v.getHeight());
            return true;
        });
        if (exalt) {
            // the device HUD over the space the bottom screen leaves free at the top (the picture is docked to the
            // bottom: geometry.rs), or along the bottom edge where the screen is 4:3 or the picture fills it
            android.widget.FrameLayout screen = new android.widget.FrameLayout(presentation.getContext());
            screen.addView(surface, new android.widget.FrameLayout.LayoutParams(-1, -1));
            HudBar bar = new HudBar(presentation.getContext());
            bar.setVisibility(android.view.View.GONE);
            screen.addView(bar, new android.widget.FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM));
            PerfOverlay barPerf = new PerfOverlay(presentation.getContext(), this::nativeFrameTimes);
            screen.addView(barPerf, new android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.BOTTOM | android.view.Gravity.START));
            screen.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                int width = r - l, height = b - t, free = settings.flag("external_stretch") ? 0 : height - width * 3 / 4;
                float barPx = HudBar.HEIGHT_DP * getResources().getDisplayMetrics().density;
                boolean room = free >= barPx;
                // where the screen leaves room above the picture (the AYN Thor), the bar is a little larger, up to 1.4×
                bar.setScale(room ? Math.min(1.4f, free / barPx) : 1f);
                android.widget.FrameLayout.LayoutParams params = (android.widget.FrameLayout.LayoutParams) bar.getLayoutParams();
                int gravity = room ? android.view.Gravity.TOP : android.view.Gravity.BOTTOM;
                if (params.gravity != gravity) { params.gravity = gravity; bar.post(() -> bar.setLayoutParams(params)); }
                // the performance monitor follows the bar and spans the room between its time and its icons
                barPerf.post(() -> {
                    int left = Math.round(bar.leftSide());
                    barPerf.dock(bar.scale(), width - left - Math.round(bar.rightSide()), bar.barHeight());
                    android.widget.FrameLayout.LayoutParams perfParams = (android.widget.FrameLayout.LayoutParams) barPerf.getLayoutParams();
                    if (perfParams.gravity != (gravity | android.view.Gravity.START) || perfParams.leftMargin != left) {
                        perfParams.gravity = gravity | android.view.Gravity.START; perfParams.leftMargin = left;
                        barPerf.setLayoutParams(perfParams);
                    }
                });
            });
            hudBar = bar;
            dockedPerf = barPerf;
            presentation.setContentView(screen);
        } else presentation.setContentView(surface);
        presentation.getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        try { presentation.show(); secondDisplay=presentation; }
        catch (WindowManager.InvalidDisplayException e) {
            android.util.Log.w("Zakuro", "Second display " + target.getDisplayId() + " refused the bottom screen", e);
            presentation.dismiss(); secondDisplayFailed(generation, "The second display refused the bottom screen. Using the main display.");
        }
    }
    private android.content.Intent pendingRestart;
    private int touchMask;
    private android.hardware.input.InputManager inputManager;
    private String batteryText = "";
    private float batteryVolts;
    private boolean currentInMicroamps, hudWarned;
    /** the power the battery gives or takes now, or "" where the device doesn't say. */
    private String batteryPower() {
        android.os.BatteryManager manager=(android.os.BatteryManager)getSystemService(BATTERY_SERVICE);
        int micro=manager==null ? Integer.MIN_VALUE : manager.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
        if(micro==Integer.MIN_VALUE || micro==0 || batteryVolts<=0) return "";
        // ponytail: the unit is learned from the first reading of 20000 or more (that is µA; no phone draws 20 A),
        // and below that a reading could be µA or mA, so it shows no watts. A device that reports mA and never
        // reaches 20000 never shows watts; ask the device for its unit if one turns up that matters.
        if(Math.abs(micro)>=20000) currentInMicroamps=true;
        if(!currentInMicroamps) return "";
        return String.format(java.util.Locale.ROOT," %.1f W",Math.abs(micro)/1e6f*batteryVolts);
    }
    /** HUD windows of their own: NativeActivity takes this window's surface, so views added to it never draw. */
    private final java.util.List<android.view.View> panels = new java.util.ArrayList<>();
    private void panel(android.view.View view, int gravity, boolean touchable) { panel(view, gravity, touchable, -2, -2, dp(8), dp(8)); }
    private void panel(android.view.View view, int gravity, boolean touchable, int width, int height, int x, int y) {
        getWindow().getDecorView().post(() -> {
            if (isFinishing() || isDestroyed()) return;
            WindowManager.LayoutParams params = new WindowManager.LayoutParams(width, height, WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | (touchable ? WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL : WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
                android.graphics.PixelFormat.TRANSLUCENT);
            params.gravity = gravity; params.x = x; params.y = y;
            params.token = getWindow().getDecorView().getWindowToken();
            try { getWindowManager().addView(view, params); panels.add(view); }
            catch (RuntimeException e) {
                android.util.Log.w("Zakuro", "Could not show a HUD window", e);
                if (!hudWarned) { hudWarned = true; showNativeMessage("This device refused the on-screen controls and info. They will not be shown."); }
            }
            if (touchViews.contains(view)) updateTouchVisibility();
        });
    }
    /** the touch controls' windows; hidden ones also stop taking touches, which then reach the game. */
    private final java.util.List<android.view.View> touchViews = new java.util.ArrayList<>();
    private boolean touchShown = true;
    private boolean batteryRegistered;
    private final android.content.BroadcastReceiver batteryReceiver = new android.content.BroadcastReceiver() {
        public void onReceive(android.content.Context context, android.content.Intent battery) {
            int level=battery.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL,-1), scale=battery.getIntExtra(android.os.BatteryManager.EXTRA_SCALE,-1);
            int status=battery.getIntExtra(android.os.BatteryManager.EXTRA_STATUS,-1), tenths=battery.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE,Integer.MIN_VALUE);
            batteryVolts=battery.getIntExtra(android.os.BatteryManager.EXTRA_VOLTAGE,0)/1000f;
            batteryLevel=level>=0 && scale>0 ? Math.round(level*100f/scale) : -1;
            batteryCharging=status==android.os.BatteryManager.BATTERY_STATUS_CHARGING || status==android.os.BatteryManager.BATTERY_STATUS_FULL;
            batteryText=level>=0 && scale>0 ? Math.round(level*100f/scale)+"%" + ((status==android.os.BatteryManager.BATTERY_STATUS_CHARGING || status==android.os.BatteryManager.BATTERY_STATUS_FULL) ? " charging" : "")
                + (tenths!=Integer.MIN_VALUE ? String.format(java.util.Locale.ROOT," %.1f°C",tenths/10f) : "") : "";
        }
    };
    private final android.hardware.input.InputManager.InputDeviceListener inputListener = new android.hardware.input.InputManager.InputDeviceListener() {
        public void onInputDeviceAdded(int id) { updateTouchVisibility(); }
        public void onInputDeviceRemoved(int id) { updateTouchVisibility(); }
        public void onInputDeviceChanged(int id) { updateTouchVisibility(); }
    };
    private void updateTouchVisibility() {
        if(touchViews.isEmpty() || settings==null) return;
        boolean gamepad=false;
        if(inputManager!=null) for(int id:inputManager.getInputDeviceIds()) {
            android.view.InputDevice device=inputManager.getInputDevice(id);
            if(device!=null && !device.isVirtual() && (device.supportsSource(android.view.InputDevice.SOURCE_GAMEPAD) || device.supportsSource(android.view.InputDevice.SOURCE_JOYSTICK))) { gamepad=true; break; }
        }
        boolean visible=settings.flag("touch_controls") && !(settings.flag("touch_auto_hide") && gamepad);
        if(!visible && touchShown) {
            touchMask=0; nativeTouch(0,-1,-1); nativeButton(106,false); nativeButton(107,false);
            nativeStick(0,Float.NaN,Float.NaN); nativeStick(1,Float.NaN,Float.NaN);
        }
        touchShown=visible;
        for(android.view.View view:touchViews) {
            view.setVisibility(visible ? android.view.View.VISIBLE : android.view.View.GONE);
            if(!(view.getLayoutParams() instanceof WindowManager.LayoutParams) || !view.isAttachedToWindow()) continue;
            WindowManager.LayoutParams params=(WindowManager.LayoutParams)view.getLayoutParams();
            int before=params.flags;
            params.flags=visible ? params.flags & ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE : params.flags | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            if(params.flags!=before) getWindowManager().updateViewLayout(view,params);
        }
    }
    private AlertDialog pauseDialog;
    private Palette palette;
    private boolean menuOpen;
    private android.widget.TextView stats;
    private final android.os.Handler hud = new android.os.Handler(android.os.Looper.getMainLooper());
    private String nativeStats = "";
    private GameSettings settings;
    private final Runnable clock = new Runnable() {
        public void run() {
            if (stats != null && settings != null) {
                String now = android.text.format.DateFormat.getTimeFormat(Game.this).format(new java.util.Date());
                String text;
                if (exalt) {
                    // ExaltDS: the device HUD, in its bar on the bottom screen, or here (top right) on one screen
                    boolean on = settings.flag("device_hud");
                    HudBar bar = secondDisplay != null ? hudBar : null; // the bar of the bottom screen that is shown
                    if (bar != null) {
                        bar.setVisibility(on ? android.view.View.VISIBLE : android.view.View.GONE);
                        if (on) bar.update(now, batteryLevel, batteryCharging);
                    }
                    placePerf();
                    text = on && bar == null ? now + (batteryLevel >= 0 ? "  " + batteryLevel + "%" + (batteryCharging ? "+" : "") : "") : "";
                } else {
                    text = settings.flag("show_clock") ? now : "";
                    if (settings.flag("show_battery")) text += "  " + batteryText + batteryPower();
                }
                if ((settings.flag("show_fps") || settings.flag("warm_before_start")) && !nativeStats.isEmpty()) text += "\n" + nativeStats;
                stats.setText(text.trim());
                stats.setVisibility(text.trim().isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
            }
            hud.postDelayed(this, 1000);
        }
    };
    public void updateNativeStats(String text) { runOnUiThread(() -> nativeStats = text == null ? "" : text); }
    /** The game's software keyboard: buttons one per line, left to right, the last confirms. */
    public void showKeyboard(String hint, String text, int maxLength, String buttons, boolean refused) { runOnUiThread(() -> {
        android.widget.EditText edit = new android.widget.EditText(this);
        edit.setSingleLine(); edit.setText(text); edit.setSelection(edit.length());
        if (maxLength > 0) edit.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(maxLength)});
        String[] labels = buttons.isEmpty() ? new String[]{"OK"} : buttons.split("\n", -1);
        int last = labels.length - 1;
        AlertDialog.Builder builder = new AlertDialog.Builder(this, palette.dialogTheme()).setCancelable(false).setView(edit)
                .setTitle(hint.isEmpty() ? "Enter text" : hint).setMessage(refused ? "That text isn't accepted. Try again." : null)
                .setPositiveButton(labels[last].isEmpty() ? "OK" : labels[last], (d, w) -> nativeKeyboard(edit.getText().toString(), last));
        // ponytail: a middle button (three-button keyboards) shows as neutral, Android has no fourth slot
        if (last >= 1) builder.setNegativeButton(labels[0], (d, w) -> nativeKeyboard(edit.getText().toString(), 0));
        if (last >= 2) builder.setNeutralButton(labels[1], (d, w) -> nativeKeyboard(edit.getText().toString(), 1));
        AlertDialog dialog = builder.create();
        if (dialog.getWindow() != null) dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.show();
        edit.requestFocus();
    }); }
    public void showNativeMessage(String text) { runOnUiThread(() -> android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show()); }
    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    private void overlays() {
        String id = getIntent().getStringExtra("game_id");
        if (id == null) return;
        settings = GameSettings.load(this, id);
        String orientation=(String)settings.values.get("orientation");
        setRequestedOrientation(orientation.equals("portrait") ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                : orientation.equals("auto") ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        if(settings.flag("show_battery") || exalt) {
            registerReceiver(batteryReceiver,new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED)); batteryRegistered=true;
        }
        android.widget.Button menu = new android.widget.Button(this); menu.setText("Pause");
        menu.setContentDescription("Open game pause menu"); menu.setOnClickListener(v -> pauseMenu());
        if (settings.flag("show_pause_button")) panel(menu, android.view.Gravity.TOP | android.view.Gravity.END, true);
        stats = new android.widget.TextView(this); stats.setTextColor(0xffffffff); stats.setBackgroundColor(0x99000000); stats.setTextSize(13); stats.setTypeface(android.graphics.Typeface.MONOSPACE);
        stats.setPadding(dp(6), dp(3), dp(6), dp(3)); stats.setVisibility(android.view.View.GONE);
        // ExaltDS keeps the top-left corner for its performance monitor
        panel(stats, android.view.Gravity.TOP | (exalt ? android.view.Gravity.END : android.view.Gravity.START), false);
        if (exalt) {
            sidebar = new Sidebar(this, id);
            perf = new PerfOverlay(this, this::nativeFrameTimes);
            perfLevel = Exalt.perfLevel(this);
            placePerf();
            panel(perf, android.view.Gravity.TOP | android.view.Gravity.START, false, -2, -2, dp(6), dp(6));
            telemetry(ExaltTelemetry.enabled(this));
        }
        if (settings.flag("touch_controls")) {
            android.widget.LinearLayout controls = new android.widget.LinearLayout(this);
            String[] labels={"L","↑","↓","←","→","Select","Start","Y","X","B","A","R","ZL","ZR","L3","R3"};
            int[] keys={512,64,128,32,16,4,8,2048,1024,2,1,256,16384,32768,-106,-107};
            android.widget.HorizontalScrollView scroll = new android.widget.HorizontalScrollView(this);
            for(int i=0;i<labels.length;i++) {
                android.widget.Button key=new android.widget.Button(this); key.setText(labels[i]); key.setContentDescription("Game button " + labels[i]);
                final int code=keys[i]; key.setOnTouchListener((v,event) -> {
                    if(event.getActionMasked()==android.view.MotionEvent.ACTION_DOWN) { if (code < 0) nativeButton(-code,true); else { touchMask |= code; nativeTouch(touchMask,-1,-1); } return true; }
                    if(event.getActionMasked()==android.view.MotionEvent.ACTION_UP || event.getActionMasked()==android.view.MotionEvent.ACTION_CANCEL) { if (code < 0) nativeButton(-code,false); else { touchMask &= ~code; nativeTouch(touchMask,-1,-1); } if(event.getActionMasked()==android.view.MotionEvent.ACTION_UP) v.performClick(); return true; }
                    return true;
                });
                controls.addView(key,new android.widget.LinearLayout.LayoutParams(dp(56),dp(56)));
            }
            scroll.addView(controls); touchViews.add(scroll); panel(scroll, android.view.Gravity.BOTTOM, true, -1, -2, 0, 0);
            for(int i=0;i<2;i++) {
                final int index=i;
                android.widget.TextView stick=new android.widget.TextView(this); stick.setText(i==0 ? "Circle Pad" : "C-stick"); stick.setGravity(android.view.Gravity.CENTER); stick.setTextColor(0xffffffff); stick.setBackgroundColor(0x99555555);
                stick.setContentDescription(i==0 ? "Touch Circle Pad" : "Touch C-stick");
                stick.setOnTouchListener((v,e) -> {
                    int action=e.getActionMasked();
                    if(action==android.view.MotionEvent.ACTION_UP || action==android.view.MotionEvent.ACTION_CANCEL) nativeStick(index,Float.NaN,Float.NaN);
                    else nativeStick(index,Math.max(-1,Math.min(1,(e.getX()/v.getWidth()*2-1))),Math.max(-1,Math.min(1,1-e.getY()/v.getHeight()*2)));
                    return true;
                });
                touchViews.add(stick); panel(stick, android.view.Gravity.BOTTOM | (i==0 ? android.view.Gravity.START : android.view.Gravity.END), true, dp(100), dp(100), 0, dp(64));
            }
        }
        inputManager=(android.hardware.input.InputManager)getSystemService(INPUT_SERVICE);
        inputManager.registerInputDeviceListener(inputListener,hud); updateTouchVisibility();
        hud.post(clock);
    }
    @Override public void onBackPressed() { menu(); }
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode()==KeyEvent.KEYCODE_BACK && backOfSwipe()) return true;
        // the menu on the bottom screen takes no input focus: its keys come through here
        if (exalt && sidebar != null && sidebar.onKey(event)) return true;
        // R3 opens the menu from the game at any time (the Sidebar's own key handler closes it)
        if((event.getKeyCode()==KeyEvent.KEYCODE_BACK || event.getKeyCode()==KeyEvent.KEYCODE_BUTTON_MODE || (exalt && event.getKeyCode()==KeyEvent.KEYCODE_BUTTON_THUMBR)) && !menuOpen && errorDialog==null) {
            if(event.getAction()==KeyEvent.ACTION_UP) menu(); return true;
        }
        return super.dispatchKeyEvent(event);
    }
    public void showPauseMenu() { runOnUiThread(this::menu); }
    private void pauseMenu() {
        if(menuOpen || errorDialog!=null || isFinishing()) return;
        menuOpen=true; nativeCommand(PAUSE);
        // Grid order (index = switch case below): Resume|Save, Load|Swap, Save slot|Load slot, Recalibrate|Settings, Restart|Exit.
        String[] entries={"Resume","Save state","Load state","Restart game","Swap screens","Recalibrate motion","Settings…","Exit to library","Save to slot…","Load from slot…"};
        int[] grid={0,1,2,4,8,9,5,6,3,7};
        Palette p=palette;
        android.widget.LinearLayout card=new android.widget.LinearLayout(this);
        card.setOrientation(android.widget.LinearLayout.VERTICAL); card.setPadding(p.dp(24),p.dp(22),p.dp(24),p.dp(22));
        android.widget.LinearLayout head=new android.widget.LinearLayout(this); head.setGravity(android.view.Gravity.CENTER_VERTICAL);
        android.widget.TextView title=new android.widget.TextView(this); title.setText("Paused"); title.setTextSize(24); title.setTextColor(p.ink);
        android.widget.TextView name=new android.widget.TextView(this); name.setText(getIntent().getStringExtra("game_name")); name.setTextSize(14); name.setTextColor(p.muted);
        name.setSingleLine(true); name.setEllipsize(android.text.TextUtils.TruncateAt.END); name.setGravity(android.view.Gravity.END);
        head.addView(title); head.addView(name,new android.widget.LinearLayout.LayoutParams(0,android.view.ViewGroup.LayoutParams.WRAP_CONTENT,1));
        card.addView(head);
        android.widget.Button first=null;
        android.widget.LinearLayout line=null;
        pauseDialog=new AlertDialog.Builder(this,p.dialogTheme()).setView(card).create();
        for(int i=0;i<grid.length;i++) {
            final int which=grid[i];
            if(i%2==0) { line=new android.widget.LinearLayout(this); card.addView(line,new android.widget.LinearLayout.LayoutParams(-1,-2)); }
            android.widget.Button tile=new android.widget.Button(this);
            tile.setText(entries[which]); tile.setAllCaps(false); tile.setTextSize(17); tile.setStateListAnimator(null);
            tile.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
            tile.setMinHeight(p.dp(66)); tile.setBackground(p.button(Palette.SECONDARY)); tile.setPadding(p.dp(23),0,p.dp(18),0); // after the background: its inset would replace the padding
            tile.setTextColor(p.label(which==3 || which==7 ? p.danger : p.ink));
            tile.setOnClickListener(v -> { pauseAction(which); pauseDialog.dismiss(); });
            line.addView(tile,new android.widget.LinearLayout.LayoutParams(0,-2,1));
            if(first==null) first=tile;
        }
        card.addView(p.legend("A Select · B Resume · ✚ Move"));
        pauseDialog.setOnDismissListener(d -> { pauseDialog=null; if(!menuOpen) return; menuOpen=false; nativeCommand(RESUME); });
        pauseDialog.setOnKeyListener((d,code,event) -> {
            if(code==KeyEvent.KEYCODE_BUTTON_B) { if(event.getAction()==KeyEvent.ACTION_UP) d.cancel(); return true; }
            if(code==KeyEvent.KEYCODE_BUTTON_A) {
                if(event.getAction()==KeyEvent.ACTION_UP) {
                    if(pauseDialog.getCurrentFocus()!=null) pauseDialog.getCurrentFocus().performClick();
                }
                return true;
            }
            return false;
        });
        pauseDialog.show();
        p.dialog(pauseDialog,false); pauseDialog.getWindow().setLayout(p.dp(560),-2); android.widget.Button focus=first; focus.setFocusableInTouchMode(true); focus.post(focus::requestFocus); // lit on open even in touch mode, once the window is shown
    }
    private void pauseAction(int which) {
        switch(which) {
            case 1: nativeCommand(SAVE); break;
            case 2: confirmLoad(); break;
            case 3: confirmRestart(); break;
            case 4: nativeCommand(SWAP); break;
            case 5: nativeCommand(RECALIBRATE); break;
            case 6: openSettings(); break;
            case 7: confirmExit(); break;
            case 8: slotMenu(true); break;
            case 9: slotMenu(false); break;
        }
    }
    void confirmRestart() {
        menuOpen=false;
        confirm(new AlertDialog.Builder(this,palette.dialogTheme()).setTitle("Restart game?").setMessage("Unsaved progress will be lost. Saved states and in-game saves are kept.")
                // Relaunch from saved settings: a core-only restart would keep this launch's options (e.g. HD textures).
                .setPositiveButton("Restart",(d,w) -> {
                    String id=getIntent().getStringExtra("game_id");
                    android.content.Intent next=new android.content.Intent(getIntent());
                    try { GameSettings.load(this,id).apply(next,GameImport.active(this,id)); pendingRestart=next; finish(); }
                    catch(Exception e) { nativeCommand(RESTART); }
                }).setNegativeButton("Cancel",null)
                .setOnDismissListener(d -> nativeCommand(RESUME)));
    }
    void confirmLoad() {
        menuOpen=false;
        confirm(new AlertDialog.Builder(this,palette.dialogTheme()).setTitle("Load quick state?").setMessage("Progress since it was saved is lost.")
                .setPositiveButton("Load",(d,w) -> nativeCommand(LOAD)).setNegativeButton("Cancel",null)
                .setOnDismissListener(d -> nativeCommand(RESUME)));
    }
    /**
     * Native: a state of slot was not loaded only because the game, update, DLC or mod files it had open changed since it
     * was saved (why names one). The player may load it anyway; the game waits paused while they choose.
     */
    public void askLoadAnyway(int slot, String why) {
        runOnUiThread(() -> {
            nativeCommand(PAUSE);
            confirm(new AlertDialog.Builder(this,palette.dialogTheme()).setTitle((slot==0 ? "Quick state" : "Slot "+slot)+" was saved with other game files")
                .setMessage("The game, update, DLC or mods changed since this state was saved: "+why+".\n\n"
                    +"Loading it anyway may crash the game or make it act strangely until you load an in-game save. Your in-game saves are not changed unless you save.")
                .setPositiveButton("Load anyway",(d,w) -> nativeCommand(LOAD_ANYWAY | slot<<4)).setNegativeButton("Cancel",null)
                .setOnDismissListener(d -> nativeCommand(RESUME)));
        });
    }
    /** Slot files sit beside the quick state (slot 0), named <n>.state; the native side builds the same path. */
    private java.io.File stateFile(int slot) {
        return new java.io.File(getIntent().getStringExtra("data"),"states/"+getIntent().getStringExtra("game_id")+"/"+slot+".state");
    }
    /** Lists slots 1-9 with their save time (load: only filled ones). D-pad moves, A picks, B closes. Overwrite and load ask first. */
    void slotMenu(boolean save) {
        menuOpen=false;
        java.text.DateFormat when=java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM,java.text.DateFormat.SHORT);
        java.util.List<String> rows=new java.util.ArrayList<>(); java.util.List<Integer> slots=new java.util.ArrayList<>(); java.util.List<String> dates=new java.util.ArrayList<>();
        for(int n=1;n<=9;n++) {
            java.io.File f=stateFile(n); boolean used=f.isFile();
            if(!save && !used) continue;
            String date=used ? when.format(new java.util.Date(f.lastModified())) : null;
            rows.add("Slot "+n+"   "+(used ? date : "Empty")); slots.add(n); dates.add(date);
        }
        if(rows.isEmpty()) { showNativeMessage("No saved slots yet"); nativeCommand(RESUME); return; }
        boolean[] chained={false}; // a confirm took over: it resumes the game, not this list
        AlertDialog d=new AlertDialog.Builder(this,palette.dialogTheme()).setTitle(save ? "Save to slot" : "Load from slot")
            .setItems(rows.toArray(new String[0]),(dd,i) -> {
                int n=slots.get(i); String date=dates.get(i);
                int command=(save ? SAVE : LOAD) | n<<4;
                if(save && date==null) { nativeCommand(command); return; }
                chained[0]=true;
                confirm(new AlertDialog.Builder(this,palette.dialogTheme()).setTitle((save ? "Overwrite slot " : "Load slot ")+n+"?")
                    .setMessage(save ? "It holds the state saved "+date+"." : "Progress since it was saved ("+date+") is lost.")
                    .setPositiveButton(save ? "Overwrite" : "Load",(c,w) -> nativeCommand(command)).setNegativeButton("Cancel",null)
                    .setOnDismissListener(c -> nativeCommand(RESUME)));
            }).setNegativeButton("Cancel",null).create();
        d.setOnDismissListener(dd -> { if(!chained[0]) nativeCommand(RESUME); });
        d.setOnKeyListener((dd,code,event) -> {
            if(code!=KeyEvent.KEYCODE_BUTTON_A && code!=KeyEvent.KEYCODE_BUTTON_B) return false;
            if(event.getAction()==KeyEvent.ACTION_UP) {
                android.widget.ListView list=d.getListView(); int at=list.getSelectedItemPosition();
                if(code==KeyEvent.KEYCODE_BUTTON_B) d.cancel();
                else if(at>=0) list.performItemClick(list.getSelectedView(),at,list.getItemIdAtPosition(at));
            }
            return true;
        });
        d.show(); palette.dialog(d,false);
        android.widget.ListView list=d.getListView(); list.setItemsCanFocus(false); list.setFocusableInTouchMode(true); list.post(() -> { list.requestFocusFromTouch(); list.setSelection(0); }); // FromTouch: in touch mode a plain requestFocus leaves no row selected, so A did nothing until the D-pad moved
    }
    private void confirmExit() {
        menuOpen=false;
        confirm(new AlertDialog.Builder(this,palette.dialogTheme()).setTitle("Exit to library?").setMessage("Unsaved progress is lost. In-game saves are kept.")
                .setPositiveButton("Exit",(d,w) -> { nativeCommand(EXIT); finish(); }).setNegativeButton("Cancel",null)
                .setOnDismissListener(d -> nativeCommand(RESUME)));
    }
    /** Shows a confirmation with Cancel focused; A clicks the focused button, B cancels. */
    private void confirm(AlertDialog.Builder b) {
        AlertDialog d=b.create();
        d.setOnKeyListener((dd,code,event) -> {
            if(code!=KeyEvent.KEYCODE_BUTTON_A && code!=KeyEvent.KEYCODE_BUTTON_B) return false;
            if(event.getAction()==KeyEvent.ACTION_UP) {
                if(code==KeyEvent.KEYCODE_BUTTON_B) dd.cancel();
                else if(d.getCurrentFocus()!=null) d.getCurrentFocus().performClick();
            }
            return true;
        });
        d.show(); palette.dialog(d,true); android.widget.Button cancel=d.getButton(AlertDialog.BUTTON_NEGATIVE); cancel.setFocusableInTouchMode(true); cancel.post(cancel::requestFocus);
    }
    @Override protected void onNewIntent(android.content.Intent next) {
        super.onNewIntent(next);
        if (java.util.Objects.equals(getIntent().getStringExtra("game_id"),next.getStringExtra("game_id"))) return;
        nativeCommand(PAUSE);
        confirm(new AlertDialog.Builder(this,palette.dialogTheme()).setTitle("Switch games?")
            .setMessage("Unsaved progress in the current game will be lost. In-game saves are kept.")
            .setPositiveButton("Switch",(d,w)->{ pendingRestart=next; finish(); })
            .setNegativeButton("Cancel",null).setOnDismissListener(d->nativeCommand(RESUME)));
    }
    void openSettings() {
        menuOpen=false;
        String id=getIntent().getStringExtra("game_id");
        try {
            SettingsDialog.show(this,id,GameImport.active(this,id),getIntent().getStringExtra("game_name"),true,
                () -> {
                    android.content.Intent next=new android.content.Intent(getIntent());
                    try { GameSettings.load(this,id).apply(next,GameImport.active(this,id)); }
                    catch(Exception e) { showNativeMessage(e.getMessage()); nativeCommand(RESUME); return; }
                    pendingRestart = next; finish();
                }, () -> nativeCommand(RESUME),null,null,null);
        } catch(Exception e) { showNativeMessage(e.getMessage()); nativeCommand(RESUME); }
    }
    /** Called by the native runtime at launch: Recall Fate saves battles only with this game's Naga's Tear layer on. */
    public boolean recallFate() {
        Exalt.Layer naga = Exalt.naga(this, getIntent().getStringExtra("game_id"));
        return naga != null && naga.on;
    }
    private String runtimeError;
    private volatile SaveArchive.Guard saveGuard;
    /** How long a game must keep running for its start to count as done (EmblemGames.setLaunchAttempt). */
    private static final long LAUNCH_SETTLE_MS = 20000;
    /** Called before the native runtime opens any save files. */
    public String prepareSaves() {
        try {
            String id = getIntent().getStringExtra("game_id");
            saveGuard = SaveArchive.lock(getFilesDir(), id);
            SaveArchive.recover(getFilesDir(), id);
            applyPendingSaves(id);
            if (exalt) {
                // a game process that dies in its start (a native crash reports nothing) leaves this set: the picker then
                // opens the game's page instead of starting it again on every open
                EmblemGames.setLaunchAttempt(this, id, true);
                hud.postDelayed(() -> EmblemGames.setLaunchAttempt(this, id, false), LAUNCH_SETTLE_MS);
            }
            return null;
        } catch (Exception e) {
            return "Cannot open saves. " + e.getMessage();
        }
    }
    /**
     * A saves ZIP the sidebar's Import saves confirmed; restored under the save lock before any save is opened. A refused
     * file leaves the saves as they were. Throws only when the request itself can't be read or taken.
     */
    private void applyPendingSaves(String id) throws java.io.IOException {
        // up to 0.1.6 the request was one file for every game, written before the player confirmed: never restore it
        new java.io.File(getFilesDir(), "pending-saves.zip").delete();
        String note = null;
        if (SaveArchive.dropInterruptedImport(getFilesDir(), id))
            note = "A save import was interrupted when the app closed. Check your saves; the copy from before it is kept as a recovery copy.";
        java.nio.file.Path taken = SaveArchive.takeImport(getFilesDir(), id);
        if (taken != null) {
            try (java.io.InputStream in = java.nio.file.Files.newInputStream(taken)) {
                SaveArchive.restoreZip(getFilesDir(), id, in);
                note = "Saves imported. Your previous saves are kept as a recovery copy.";
            } catch (Exception e) { note = "Saves were not imported: " + e.getMessage(); }
            java.nio.file.Files.deleteIfExists(taken);
        }
        if (note == null) return;
        String shown = note;
        runOnUiThread(() -> android.widget.Toast.makeText(this, shown, android.widget.Toast.LENGTH_LONG).show());
    }
    private AlertDialog errorDialog;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        exalt=Exalt.is(this);
        palette=new Palette(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        fullscreen();
        overlays();
        displays = (android.hardware.display.DisplayManager)getSystemService(DISPLAY_SERVICE);
        displays.registerDisplayListener(displayListener,hud); updateSecondDisplay();
        if (exalt) LogExporter.checkPreviousRun(this); // saves the log after a crash, ANR or kill last time
        if (state != null && state.getString("runtimeError") != null)
            showRuntimeError(state.getString("runtimeError"));
    }
    /** JNI signature: (Ljava/lang/String;)V. Finish only after acknowledgment. */
    public void showRuntimeError(String message) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed() || errorDialog != null) return;
            runtimeError = message == null || message.trim().isEmpty()
                    ? "The game could not start. Please check the imported build." : message;
            // EmblemDS starts straight into the game; after a failure the game's own page shows instead, to fix the files
            if (exalt) EmblemGames.setLaunchFailed(this, getIntent().getStringExtra("game_id"), true);
            errorDialog = new AlertDialog.Builder(this, palette.dialogTheme())
                    .setTitle("Game stopped")
                    .setMessage(runtimeError)
                    .setCancelable(false)
                    .setPositiveButton(exalt ? "Close" : "Return to library", (dialog, which) -> finish())
                    .create();
            errorDialog.setCanceledOnTouchOutside(false);
            errorDialog.setOnKeyListener((dialog, code, event) -> {
                if (code != KeyEvent.KEYCODE_BUTTON_A && code != KeyEvent.KEYCODE_BUTTON_B) return false;
                if (event.getAction() == KeyEvent.ACTION_UP) finish();
                return true;
            });
            errorDialog.show(); palette.dialog(errorDialog, false);
            errorDialog.getButton(DialogInterface.BUTTON_POSITIVE).requestFocus();
        });
    }
    /** Compatibility with the current native report_error call site. */
    public void showNativeError(String message) { showRuntimeError(message); }
    @Override protected void onSaveInstanceState(Bundle state) {
        if (runtimeError != null) state.putString("runtimeError", runtimeError);
        super.onSaveInstanceState(state);
    }
    private android.os.PerformanceHintManager.Session hintSession;
    /** The target follows the selected emulation speed; unlimited aims for 4x. */
    public void startPerformanceHints(int[] tids, long targetNanos) {
        if (android.os.Build.VERSION.SDK_INT < 31) return;
        try {
            if(hintSession != null) { hintSession.updateTargetWorkDuration(Math.max(1,targetNanos)); return; }
            android.os.PerformanceHintManager manager = getSystemService(android.os.PerformanceHintManager.class);
            if (manager != null) hintSession = manager.createHintSession(tids, Math.max(1, targetNanos));
        } catch (Throwable e) { android.util.Log.w("Zakuro", "PerformanceHintManager", e); }
    }
    public void reportFrame(long actualNanos) {
        android.os.PerformanceHintManager.Session session = hintSession;
        if (session == null) return;
        try { session.reportActualWorkDuration(actualNanos); }
        catch (Throwable e) { android.util.Log.w("Zakuro", "reportActualWorkDuration", e); hintSession = null; }
    }
    @Override protected void onDestroy() {
        // closed by the player (or by the error dialog, which marks the failure itself) before the settle time
        if (exalt && isFinishing() && getIntent().getStringExtra("game_id") != null) EmblemGames.setLaunchAttempt(this, getIntent().getStringExtra("game_id"), false);
        if (hintSession != null) {
            try { hintSession.close(); } catch (Throwable e) { android.util.Log.w("Zakuro", "Closing hint session", e); }
            hintSession = null;
        }
        if (inputManager != null) inputManager.unregisterInputDeviceListener(inputListener);
        if (batteryRegistered) { unregisterReceiver(batteryReceiver); batteryRegistered=false; }
        if (displays != null) displays.unregisterDisplayListener(displayListener);
        if (secondDisplay != null) { secondDisplay.dismiss(); secondDisplay=null; }
        nativeSecondSurface(null, secondSurfaceGeneration);
        hud.removeCallbacksAndMessages(null);
        for (android.view.View view : panels) {
            try { getWindowManager().removeViewImmediate(view); } catch (RuntimeException e) { android.util.Log.w("Zakuro", "Removing a HUD window", e); }
        }
        panels.clear();
        if (pauseDialog != null) pauseDialog.dismiss();
        if (sidebar != null) sidebar.dismissNow();
        if (telemetry != null) telemetry.stop();
        if (errorDialog != null) { errorDialog.dismiss(); errorDialog = null; }
        // NativeActivity unload joins android_main; only then may a new native session start.
        super.onDestroy();
        if (saveGuard != null) {
            try { saveGuard.close(); } catch (java.io.IOException e) { android.util.Log.w("Zakuro", "Closing save lock", e); }
            saveGuard = null;
        }
        if (pendingHome != null) {
            android.content.Intent home = pendingHome.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            pendingHome = null;
            android.content.Context application = getApplicationContext();
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> application.startActivity(home));
        }
        if (pendingRestart != null) {
            android.content.Intent next = pendingRestart;
            pendingRestart = null;
            next.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            android.content.Context application = getApplicationContext();
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> GameLaunch.start(application, next));
        }
    }
    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) fullscreen();
        else touchMask=0;
    }
    @Override protected void onResume() {
        super.onResume();
        updateSecondDisplay();
        fullscreen();
    }
    private void fullscreen() {
        getWindow().setDecorFitsSystemWindows(false);
        WindowInsetsController controller = getWindow().getInsetsController();
        if (controller != null) {
            controller.hide(WindowInsets.Type.systemBars());
            controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }
}
