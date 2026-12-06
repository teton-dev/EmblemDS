package io.github.zakuro.android;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.AlertDialog;
import android.app.Presentation;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.hardware.display.DisplayManager;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateFormat;
import android.util.Log;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * EmblemDS's launcher: the game picker (after the goldenrod-eterna/SinjohDS picker). On the main (touch) screen the
 * games are 3DS cartridges in a row (CartStage), each with a label made from its own icon and banner, and beside them,
 * on glass, a strip with the chosen game between its neighbours, then what can be done with it (play or set up, an
 * icon on the home screen, moving its files to or from a microSD card, its saves and setup), then "Automatically
 * start the last game on boot". A game that isn't set up is greyed out. A device with a second screen shows the
 * chosen game there (Showcase): its blurred backdrop, its logo and what it is, read from the player's own game file
 * (Backdrop). Both screens stand on the same ground, that game's blurred backdrop (Glass).
 *
 * <p>The pictures are loaded once while the picker is open and let go when a game starts, so the picker costs the
 * game nothing.
 *
 * <p>Opening the app starts a game straight away when only one is set up, or the last one played when the player
 * ticked the box; a game's home-screen icon starts that game ({@link #EXTRA_LAUNCH}); the game's menu ("Switch or add
 * game") opens the picker with {@link #EXTRA_CHOOSE}, after warning that unsaved progress will be lost.
 *
 * <p>The game runs in a process of its own (":game", the manifest). Starting another game while one is still running
 * there (left with Home rather than through its menu) ends that process first, after the same warning.
 */
public final class GamePicker extends Activity implements DisplayManager.DisplayListener {
    private static final String TAG = "EmblemDS";
    /** Opened to choose: never starts a game by itself. */
    static final String EXTRA_CHOOSE = "emblem_choose";
    /** Opened from a game's icon on the home screen (addToLauncher): start that game (its title ID). */
    static final String EXTRA_LAUNCH = "emblem_launch";
    /** A game starts this long after it is chosen even if the cart's seating never reports back. */
    private static final int SEAT_TIMEOUT_MS = 1200;

    private DisplayManager displayManager;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private SecondScreen lowerScreen;
    private boolean resumed, starting;
    private CartStage cartStage;
    /** The second screen's view while it is shown, else null. */
    private Showcase showcase;
    /** The screens' ground: the chosen game's blurred backdrop (here, and under the strip on a second screen). */
    private final Glass.Ground ground = new Glass.Ground(), secondGround = new Glass.Ground();
    /** Each set-up game's pictures and details, by title ID, loaded while the picker is open (releaseArt). */
    private final Map<String, Bitmap> backdrops = new HashMap<>(), logos = new HashMap<>();
    private final Map<String, Map<String, String>> details = new HashMap<>();

    /** The games in the row's order: their installed title IDs (null: not set up). */
    private List<String> ids = new ArrayList<>();
    /** The chosen game: its index in EmblemGames.ALL, in the strip's middle and on the top screen. */
    private int game;
    /** The lower screen's lines for the chosen game (then the auto-start option), what each does, and the pointed-at one. */
    private final List<View> rows = new ArrayList<>();
    private final List<Runnable> rowActions = new ArrayList<>();
    private int selected;
    private LinearLayout listColumn;
    /** The note under the strip: a move's question, progress or outcome, or what an action said; null for none. */
    private String note;
    private TextView noteText;
    /** A move waiting to be confirmed: to the card (true) or to internal storage (false); null for none. */
    private Boolean confirmMove;
    private boolean bPressedHere;
    /** The move's warning is shown (askMove measured), and whether it said the game is running (runMove rechecks). */
    private boolean moveReady, moveWarnedRunning;
    private boolean moving;
    /** Play the chosen game once the picker shows (its home-screen icon was tapped while another game ran). */
    private boolean playWhenShown;
    private TextView statusName, statusClock;
    private final BroadcastReceiver statusReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { showStatus(); }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EmblemGames.migrate(this);
        displayManager = getSystemService(DisplayManager.class);
        displayManager.registerDisplayListener(this, handler);
        boolean choosing = getIntent() != null && getIntent().getBooleanExtra(EXTRA_CHOOSE, false);
        Set<String> installed = EmblemGames.installed(this);
        String direct = launchRequest(getIntent());
        String current = direct != null ? direct : EmblemGames.current(this);
        // Straight into a game: the one whose home-screen icon was tapped, the only one, or the last one played when
        // the player asked for that. Not after a failed start, when the game's page shows instead to fix its files; not
        // with its card out; and from an icon, not over another game still running (the picker asks first).
        if ((direct != null || !choosing && current != null && (installed.size() == 1 || EmblemGames.autoStart(this)))
                && GameStorage.place(this, current) != GameStorage.Place.CARD_MISSING) {
            if (EmblemGames.launchFailed(this, current) || EmblemGames.setupUnfinished(this, current)) {
                startActivity(new Intent(this, ExaltHome.class).putExtra(ExaltHome.EXTRA_GAME, current));
                finish();
                return;
            }
            String running = runningGame(this);
            if (direct == null || running == null || running.equals(direct)) {
                if (!askDiagnostics(() -> launchNow(current))) launchNow(current);
                return;
            }
            playWhenShown = true;
        }
        loadGames();
        String pointAt = current;
        game = 0;
        for (int i = 0; i < ids.size(); i++) if (pointAt != null && pointAt.equals(ids.get(i))) game = i;
        moveToMainDisplay();
        askDiagnostics(null);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // a game's home-screen icon while the picker is open: that game, started as with Play (onResume)
        String direct = launchRequest(intent);
        if (direct != null && !moving) {
            loadGames();
            game = Math.max(0, ids.indexOf(direct));
            confirmMove = null; note = null;
            playWhenShown = true;
        }
    }

    /** The installed game a home-screen icon asks for, or null. */
    private String launchRequest(Intent intent) {
        String id = intent == null ? null : intent.getStringExtra(EXTRA_LAUNCH);
        return id != null && EmblemGames.installed(this).contains(id) ? id : null;
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        starting = false;
        loadGames();
        loadArt();
        placeList();
        if (lowerScreen != null || listColumn != null) refill();
        if (playWhenShown) { playWhenShown = false; handler.post(this::play); }
        IntentFilter status = new IntentFilter(Intent.ACTION_TIME_TICK);
        status.addAction(Intent.ACTION_TIME_CHANGED);
        status.addAction(Intent.ACTION_BATTERY_CHANGED);
        registerReceiver(statusReceiver, status);
        showStatus();
    }

    @Override
    protected void onPause() {
        resumed = false;
        unregisterReceiver(statusReceiver);
        dismissLowerScreen();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        displayManager.unregisterDisplayListener(this);
        dismissLowerScreen();
        handler.removeCallbacksAndMessages(null);
        releaseArt();
        super.onDestroy();
    }

    @Override public void onConfigurationChanged(Configuration c) { super.onConfigurationChanged(c); placeList(); }
    @Override public void onDisplayAdded(int id) { placeList(); }
    @Override public void onDisplayRemoved(int id) { placeList(); }
    @Override public void onDisplayChanged(int id) { placeList(); }

    /** Asks once (in a build with a diagnostics server) whether to share anonymous diagnostics; true while it asks. */
    private boolean askDiagnostics(Runnable then) {
        if (!ExaltTelemetry.available(this) || ExaltTelemetry.consent(this) != null) return false;
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Share anonymous diagnostics?")
                .setMessage(ExaltTelemetry.QUESTION).setCancelable(false)
                .setPositiveButton("Share", (x, w) -> { ExaltTelemetry.setConsent(this, true); if (then != null) then.run(); })
                .setNegativeButton("No thanks", (x, w) -> { ExaltTelemetry.setConsent(this, false); if (then != null) then.run(); })
                .show();
        return true;
    }

    // --- the games --------------------------------------------------------------------------------

    private void loadGames() {
        ids = EmblemGames.installedIds(this);
        // Art the picker has not read yet (a game set up before EmblemDS, or before the showcase): read now, off the
        // main thread
        for (String id : ids) {
            if (id != null && !CartArt.extracted(this, id)) {
                Context app = getApplicationContext();
                new Thread(() -> {
                    String problem = CartArt.extract(app, id);
                    if (problem != null) Log.w(TAG, "Cart art of " + id + ": " + problem);
                    else handler.post(() -> { if (!isDestroyed()) refreshCarts(); });
                }, "emblem-cart-art").start();
            }
            // not read yet, or read before the game's texture pack changed (shown meanwhile)
            if (id != null && !Backdrop.current(this, id)) {
                Context app = getApplicationContext();
                new Thread(() -> {
                    if (Backdrop.extract(app, id) == null) handler.post(() -> {
                        if (isDestroyed() || starting) return;
                        // the old pictures may still be on screen: dropped, not recycled
                        backdrops.remove(id); logos.remove(id); details.remove(id);
                        loadArt();
                        showGame();
                        if (listColumn != null && !moving && confirmMove == null) fillList();
                    });
                }, "emblem-backdrop").start();
            }
        }
    }

    /** Loads the set-up games' pictures and details that aren't loaded yet (small: a few hundred kilobytes). */
    private void loadArt() {
        for (String id : ids) {
            if (id == null || !Backdrop.extracted(this, id) || details.containsKey(id)) continue;
            Bitmap backdrop = Backdrop.backdrop(this, id), logo = Backdrop.logo(this, id);
            if (backdrop != null) backdrops.put(id, backdrop);
            if (logo != null) logos.put(id, logo);
            details.put(id, Backdrop.info(this, id));
        }
    }

    /** Lets go of every picture the picker holds: a game is starting, or the picker is closing. */
    private void releaseArt() {
        if (showcase != null) showcase.clear();
        ground.set(null);
        secondGround.set(null);
        if (cartStage != null) cartStage.release();
        if (listColumn != null) listColumn.removeAllViews(); // the strip shows the logos
        for (Bitmap b : backdrops.values()) b.recycle();
        for (Bitmap b : logos.values()) b.recycle();
        backdrops.clear();
        logos.clear();
        details.clear();
    }

    private List<CartStage.Card> cards(CartStage stage) {
        List<CartStage.Card> cards = new ArrayList<>();
        for (int i = 0; i < EmblemGames.ALL.length; i++) {
            EmblemGames.Entry game = EmblemGames.ALL[i];
            String id = ids.get(i);
            boolean art = id != null && CartArt.extracted(this, id);
            cards.add(new CartStage.Card(game.code + (id == null ? "" : art ? "/art" : "/set"),
                    CartArt.label(this, game, id, stage.labelAspect()), CartArt.backCode(game.code)));
        }
        return cards;
    }

    private void refreshCarts() {
        if (cartStage != null) cartStage.setCarts(cards(cartStage), game);
    }

    // --- screens ----------------------------------------------------------------------------------

    /** Opened on the lower panel (a launcher there), the picker asks for the main display, as the game does. */
    private void moveToMainDisplay() {
        if (getDisplay() == null || getDisplay().getDisplayId() == Display.DEFAULT_DISPLAY) return;
        Display main = displayManager.getDisplay(Display.DEFAULT_DISPLAY);
        if (main == null || !main.isValid() || main.getState() == Display.STATE_OFF) return;
        try {
            startActivity(new Intent(this, getClass()).putExtras(getIntent()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle());
            finish();
        } catch (SecurityException | android.content.ActivityNotFoundException e) {
            Log.w(TAG, "Could not move the picker to the main display: " + e);
        }
    }

    /**
     * Devices whose main display (where Android puts the picker's window) is their bottom screen, by Build.MODEL. Android
     * says nothing of where a screen sits, and both screens of these devices take touch, so it is known per device:
     * the Retroid Pocket Duo's main display is its 1920x1080 bottom screen, the 1280x960 one above it the second. On
     * any other device (the AYN Thor) the main display is the top screen.
     */
    private static final java.util.Set<String> MAIN_AT_BOTTOM = java.util.Collections.singleton("Retroid Pocket Duo");

    /** Whether the main display is the device's bottom screen. */
    private static boolean mainIsBottom() {
        return MAIN_AT_BOTTOM.contains(android.os.Build.MODEL);
    }

    /** The second built-in panel: the lowest-numbered public display other than the main one (a TV added later is higher). */
    private Display lowerDisplay() {
        int own = getDisplay() != null ? getDisplay().getDisplayId() : Display.DEFAULT_DISPLAY;
        Display lowest = null;
        for (Display d : displayManager.getDisplays()) {
            int id = d.getDisplayId();
            if (id == own || id == Display.DEFAULT_DISPLAY || !d.isValid() || (d.getFlags() & Display.FLAG_PRIVATE) != 0) continue;
            if (lowest == null || id < lowest.getDisplayId()) lowest = d;
        }
        return lowest != null && lowest.getState() != Display.STATE_OFF ? lowest : null;
    }

    /**
     * The strip and its lines go on the bottom screen and the chosen game on the top one. With the main display at the
     * bottom (mainIsBottom): the carts beside the strip here, the showcase on the other screen. With it on top: the
     * carts here, the strip on the other screen. With one screen: the carts beside the strip.
     */
    private void placeList() {
        if (!resumed || isFinishing() || starting) { dismissLowerScreen(); return; }
        Display lower = lowerDisplay();
        if (lowerScreen != null && lower != null && lowerScreen.getDisplay().getDisplayId() == lower.getDisplayId()) return;
        dismissLowerScreen();
        if (lower != null) {
            boolean bottomHere = mainIsBottom();
            try {
                lowerScreen = new SecondScreen(this, lower, !bottomHere);
                lowerScreen.show();
                setContentView(mainScreen(!bottomHere, bottomHere));
                fullscreen(getWindow());
                showGame();
                return;
            } catch (WindowManager.InvalidDisplayException | WindowManager.BadTokenException e) {
                Log.w(TAG, "Could not show the picker on display " + lower.getDisplayId() + ": " + e);
                lowerScreen = null;
                showcase = null;
                listColumn = null;
            }
        }
        setContentView(mainScreen(true, true));
        fullscreen(getWindow());
        showGame();
    }

    private void dismissLowerScreen() {
        if (lowerScreen != null) {
            if (showcase != null) showcase.clear();
            try { lowerScreen.dismiss(); } catch (RuntimeException ignored) { }
            lowerScreen = null;
            showcase = null;
        }
    }

    private static void fullscreen(Window window) {
        if (window == null) return;
        window.setDecorFitsSystemWindows(false);
        WindowInsetsController c = window.getInsetsController();
        if (c != null) { c.hide(WindowInsets.Type.systemBars()); c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE); }
    }

    /**
     * The carts on the chosen game's ground; withList: the strip and its lines beside them; withStatus: the status
     * strip above them (else the showcase has it). The cart stage is drawn over the window, so nothing may overlap it.
     */
    private View mainScreen(boolean withStatus, boolean withList) {
        LinearLayout screen = new LinearLayout(this);
        screen.setOrientation(LinearLayout.VERTICAL);
        screen.setBackground(ground);
        int pad = dp(this, 18);
        screen.setPadding(pad, pad, pad, pad);
        statusName = statusClock = null;
        if (withStatus) {
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, -2);
            sp.bottomMargin = dp(this, 12);
            screen.addView(statusBar(), sp);
        }
        // A phone held upright: the carts above the strip and its lines, which need the height more than the carts do
        boolean upright = withList && getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
        LinearLayout across = new LinearLayout(this);
        across.setOrientation(upright ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams cartsLp = upright ? new LinearLayout.LayoutParams(-1, 0, 0.8f) : new LinearLayout.LayoutParams(0, -1, 1.15f);
        cartStage = CartStage.create(this);
        if (cartStage != null) {
            across.addView(cartStage, cartsLp);
            refreshCarts();
        } else {
            TextView name = Glass.text(this, "EmblemDS", 40, Glass.INK, true);
            name.setGravity(Gravity.CENTER);
            across.addView(name, cartsLp);
        }
        if (withList) {
            LinearLayout.LayoutParams lp = upright ? new LinearLayout.LayoutParams(-1, 0, 1.2f) : new LinearLayout.LayoutParams(0, -1, 1f);
            if (upright) lp.topMargin = dp(this, 12); else lp.leftMargin = dp(this, 16);
            across.addView(listScreen(this), lp);
        }
        screen.addView(across, new LinearLayout.LayoutParams(-1, 0, 1));
        return screen;
    }

    /** The chosen game's name on the left; the time and the battery's charge on the right. */
    private View statusBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(Glass.panel(this, Glass.CHIP_RADIUS + 4));
        bar.setPadding(dp(this, 18), dp(this, 8), dp(this, 18), dp(this, 8));
        statusName = Glass.text(this, "", 16, Glass.INK, true);
        statusName.setSingleLine(true);
        statusName.setEllipsize(android.text.TextUtils.TruncateAt.END); // a long name beside the clock on a phone held upright
        bar.addView(statusName, new LinearLayout.LayoutParams(0, -2, 1));
        statusClock = Glass.text(this, "", 16, Glass.INK, true);
        statusClock.setSingleLine(true);
        bar.addView(statusClock);
        showStatus();
        return bar;
    }

    private void showStatus() {
        if (statusName != null) statusName.setText(EmblemGames.ALL[game].name);
        String time = DateFormat.getTimeFormat(this).format(new Date()).replace(' ', '\u202F');
        Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        int level = battery == null ? -1 : battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = battery == null ? -1 : battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        String text = level >= 0 && scale > 0 ? time + "    " + Math.round(100f * level / scale) + "%" : time;
        if (statusClock != null) statusClock.setText(text);
        if (showcase != null) showcase.status(text);
    }

    /** The chosen game on both screens: its ground here, everything about it on the showcase. */
    private void showGame() {
        EmblemGames.Entry entry = EmblemGames.ALL[game];
        String id = game < ids.size() ? ids.get(game) : null;
        Bitmap backdrop = id == null ? null : backdrops.get(id);
        ground.set(backdrop);
        secondGround.set(backdrop);
        if (showcase != null) {
            Map<String, String> info = id == null ? null : details.get(id);
            GameStorage.Place place = id == null ? null : GameStorage.place(this, id);
            String where = place == null ? null : place == GameStorage.Place.INTERNAL ? Showcase.INTERNAL
                    : place == GameStorage.Place.CARD ? "On microSD card" : "microSD card not in";
            File version = id == null ? null : EmblemGames.version(this, id);
            showcase.show(new Showcase.Shown(entry, id, backdrop, id == null ? null : logos.get(id),
                    info == null ? null : info.get("name"), info == null ? null : info.get("publisher"),
                    info == null ? null : info.get("product"), where, id != null && EmblemGames.launchFailed(this, id),
                    id != null && GameSettings.hasTextures(version, id), id != null && GameSettings.hasMovies(version, id)));
        }
        showStatus();
    }

    /**
     * The pane beside the carts: a strip with the chosen game in the middle and its neighbours beside it (left and
     * right change the game, and the carts and the showcase follow), then what can be done with the chosen game, then
     * the auto-start option. Up and down move along those lines.
     */
    private View listScreen(Context context) {
        FrameLayout screen = new FrameLayout(context);
        screen.setBackground(Glass.panel(context));
        listColumn = new LinearLayout(context);
        listColumn.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(context, 20);
        listColumn.setPadding(pad, pad, pad, pad);
        listColumn.setClipToPadding(false);
        ScrollView scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(listColumn);
        screen.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        fillList();
        return screen;
    }

    private void fillList() {
        rows.clear();
        rowActions.clear();
        if (listColumn == null) return;
        Context context = listColumn.getContext();
        listColumn.removeAllViews();
        listColumn.addView(strip(context));
        String id = ids.get(game);
        EmblemGames.Entry entry = EmblemGames.ALL[game];
        noteText = Glass.text(context, "", 13, Glass.MUTED, false);
        noteText.setPadding(dp(context, 4), dp(context, 12), dp(context, 4), dp(context, 2));
        listColumn.addView(noteText);
        if (moving) {
            noteText.setText(note);
            action(context, "Stop", () -> { GameStorage.stop = true; noteText.setText("Stopping…"); });
            return;
        }
        if (confirmMove != null) {
            boolean toCard = confirmMove;
            noteText.setText(note);
            action(context, toCard ? "Move to microSD card" : "Move to Internal Storage", () -> { if (moveReady) runMove(id, toCard); });
            action(context, "Cancel", () -> { confirmMove = null; note = null; refill(); });
            return;
        }
        if (id == null) {
            noteText.setText("Not set up yet. Setting it up takes about 5 to 15 minutes, from your own copy of the game.");
            action(context, "Set up " + entry.name, () -> {
                startActivity(new Intent(this, ExaltHome.class).putExtra(ExaltHome.EXTRA_ENTRY, game));
                finish();
            });
        } else {
            GameStorage.Place place = GameStorage.place(this, id);
            boolean card = GameStorage.card(this) != null;
            // no caption for a game that is ready: only why Play is missing or what happened last time
            String text = ((place == GameStorage.Place.CARD_MISSING ? GameStorage.CARD_OUT + " " : "")
                    + (EmblemGames.setupUnfinished(this, id) ? "Setup didn't finish." : EmblemGames.launchFailed(this, id) ? "It stopped last time." : "")).trim();
            String shown = note == null ? text : text.isEmpty() ? note : note + "\n" + text;
            noteText.setText(shown);
            if (shown.isEmpty()) noteText.setVisibility(View.GONE);
            if (place != GameStorage.Place.CARD_MISSING) action(context, "Play", this::play);
            action(context, "Add icon to launcher", () -> addToLauncher(id));
            if (place == GameStorage.Place.INTERNAL && card) action(context, "Move to microSD card", () -> askMove(id, true));
            if (place == GameStorage.Place.CARD) action(context, "Move to Internal Storage", () -> askMove(id, false));
            action(context, "Saves and setup", () -> openPage(id));
        }
        CheckBox auto = new CheckBox(context);
        auto.setText("Automatically start the last game on boot");
        auto.setTextColor(Glass.INK); auto.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        auto.setButtonTintList(ColorStateList.valueOf(Glass.GOLD));
        auto.setChecked(EmblemGames.autoStart(this));
        auto.setClickable(false); auto.setFocusable(false); // the line takes the tap and A
        auto.setPadding(dp(context, 10), dp(context, 12), dp(context, 14), dp(context, 12));
        auto.setBackground(Glass.row(context, true));
        addRow(auto, 16, () -> {
            EmblemGames.setAutoStart(this, !EmblemGames.autoStart(this));
            auto.setChecked(EmblemGames.autoStart(this));
        });
        TextView hint = Glass.text(context, "With one game set up, EmblemDS always starts it.   Left/right: game   A: choose   B: close",
                12, Glass.MUTED, false);
        hint.setPadding(dp(context, 4), dp(context, 14), 0, 0);
        listColumn.addView(hint);
        showSelection();
    }

    // --- the strip: which game is chosen ---------------------------------------------------------------

    /** [ the game before | the chosen game, at half the width, its logo (its name without one) | the game after ], going round. */
    private View strip(Context context) {
        LinearLayout strip = new LinearLayout(context);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setGravity(Gravity.CENTER_VERTICAL);
        strip.setClipChildren(false); strip.setClipToPadding(false);
        int count = EmblemGames.ALL.length;
        int before = (game - 1 + count) % count, after = (game + 1) % count;
        strip.addView(stripCell(context, before, false), new LinearLayout.LayoutParams(0, dp(context, 72), 1));
        LinearLayout.LayoutParams middle = new LinearLayout.LayoutParams(0, dp(context, 72), 2);
        middle.setMargins(dp(context, 8), dp(context, 6), dp(context, 8), dp(context, 6));
        strip.addView(stripCell(context, game, true), middle);
        strip.addView(stripCell(context, after, false), new LinearLayout.LayoutParams(0, dp(context, 72), 1));
        return strip;
    }

    private View stripCell(Context context, int index, boolean chosen) {
        EmblemGames.Entry entry = EmblemGames.ALL[index];
        String id = ids.get(index);
        LinearLayout cell = new LinearLayout(context);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER);
        int pad = dp(context, 6);
        cell.setPadding(pad, pad, pad, pad);
        // gold glass for the chosen game, plain glass for its neighbours
        Drawable back = Glass.row(context, id != null);
        if (chosen) back.setState(new int[]{android.R.attr.state_activated});
        cell.setBackground(chosen ? back.getCurrent() : back);
        if (chosen) {
            // the glow: a gold shadow round the chosen game
            cell.setElevation(dp(context, 10));
            cell.setOutlineAmbientShadowColor(Glass.GOLD);
            cell.setOutlineSpotShadowColor(Glass.GOLD);
        }
        ImageView picture = new ImageView(context);
        // the logo from the game's title screen (Backdrop), else its banner's (CartArt)
        Bitmap logo = !chosen || id == null ? null : logos.containsKey(id) ? logos.get(id) : CartArt.logo(context, id);
        Bitmap icon = id == null ? null : CartArt.icon(context, id);
        int size = dp(context, 32);
        if (logo != null) {
            // the logo names the game
            picture.setImageBitmap(logo);
            picture.setAdjustViewBounds(true);
            cell.addView(picture, new LinearLayout.LayoutParams(-2, dp(context, 42)));
        } else if (icon != null) {
            picture.setImageBitmap(icon);
            picture.getDrawable().setFilterBitmap(false);
            cell.addView(picture, new LinearLayout.LayoutParams(size, size));
        }
        if (logo == null) {
            TextView name = new TextView(context);
            name.setText(chosen ? entry.name : EmblemGames.shortName(entry));
            name.setTextColor(chosen ? Glass.INK : Glass.MUTED);
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, chosen ? 14 : 12);
            name.setTypeface(chosen ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            name.setGravity(Gravity.CENTER);
            name.setSingleLine(true); name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            cell.addView(name, new LinearLayout.LayoutParams(-2, -2));
        }
        cell.setAlpha(id != null ? (chosen ? 1f : 0.75f) : (chosen ? 0.8f : 0.45f));
        if (!chosen) cell.setOnClickListener(v -> chooseGame(index));
        return cell;
    }

    /** The chosen game becomes index: the strip, its lines and the cart on the top screen follow. */
    private void chooseGame(int index) {
        if (moving || starting) return;
        game = (index + EmblemGames.ALL.length) % EmblemGames.ALL.length;
        confirmMove = null; note = null;
        refill();
        showGame();
    }

    // --- the chosen game's lines ------------------------------------------------------------------------

    private void action(Context context, String label, Runnable run) {
        TextView line = Glass.text(context, label, 16, Glass.INK, true);
        int pad = dp(context, 13);
        line.setPadding(pad, pad, pad, pad);
        line.setBackground(Glass.row(context, true));
        addRow(line, 10, run);
    }

    /** Shows the lower screen again as it is now, its first line pointed at. */
    private void refill() {
        selected = 0;
        fillList();
        showSelection();
    }

    private void openPage(String id) {
        startActivity(new Intent(this, ExaltHome.class).putExtra(ExaltHome.EXTRA_GAME, id));
        finish();
    }

    /** The move's question: how much it copies, the free space, and that a running game ends. */
    private void askMove(String id, boolean toCard) {
        confirmMove = toCard;
        moveReady = false;
        note = "Measuring the game's files…";
        refill();
        int asked = game;
        Context app = getApplicationContext();
        new Thread(() -> {
            String text;
            boolean[] warned = {false};
            try {
                long size = GameStorage.size(app, id);
                long free = toCard ? GameStorage.cardFree(app) : GameStorage.internalFree(app);
                text = String.format(java.util.Locale.ROOT, "Moves %.1f GB of the game's files (the game file, DLC, textures, HD movies and mods) to %s, which has %.1f GB free. "
                        + "Its code and saves stay on internal storage.", size / 1e9, toCard ? "the microSD card" : "internal storage", free / 1e9);
                String running = runningGame(app);
                warned[0] = id.equals(running);
                if (warned[0]) text += "\n\n" + name(id) + " is running: moving its files ends it. Unsaved progress will be lost; in-game saves and save states are kept.";
            } catch (Exception e) { text = e.getMessage(); }
            String measured = text;
            handler.post(() -> {
                if (isDestroyed() || game != asked || confirmMove == null || moving) return;
                moveReady = true; moveWarnedRunning = warned[0];
                note = measured;
                if (noteText != null) noteText.setText(measured);
            });
        }, "emblem-measure").start();
    }

    private void runMove(String id, boolean toCard) {
        moving = true; confirmMove = null;
        note = "Starting…";
        refill();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Context app = getApplicationContext();
        new Thread(() -> {
            String done;
            try {
                if (id.equals(runningGame(app))) {
                    // it started after the warning was shown: the player hasn't been told it ends
                    if (!moveWarnedRunning) throw new java.io.IOException(name(id) + " is running now: moving its files ends it. Choose the move again to confirm.");
                    endGame(app);
                }
                GameStorage.move(app, id, toCard, (copied, total) -> handler.post(() -> {
                    String text = String.format(java.util.Locale.ROOT, "Copying… %.1f of %.1f GB", copied / 1e9, total / 1e9);
                    note = text;
                    if (noteText != null && moving) noteText.setText(text);
                }));
                done = toCard ? "Moved to the microSD card." : "Moved to internal storage.";
            } catch (Exception e) {
                done = e.getMessage() == null ? e.toString() : e.getMessage();
                Log.w(TAG, "Moving " + id + (toCard ? " to the card" : " to internal storage"), e);
            }
            String result = done;
            handler.post(() -> {
                moving = false;
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                if (isDestroyed()) return;
                note = result;
                refill();
            });
        }, "emblem-move").start();
    }

    // --- an icon on the home screen that starts one game ---------------------------------------------

    /**
     * Asks the launcher to pin an icon that starts the game straight away (EXTRA_LAUNCH), with the game's own HOME
     * Menu icon from the player's file and its name. The launcher shows its own confirmation.
     */
    private void addToLauncher(String id) {
        android.content.pm.ShortcutManager shortcuts = getSystemService(android.content.pm.ShortcutManager.class);
        if (shortcuts == null || !shortcuts.isRequestPinShortcutSupported()) {
            showNote("This device's launcher can't add icons for apps.");
            return;
        }
        EmblemGames.Entry entry = EmblemGames.entry(id);
        Bitmap icon = CartArt.icon(this, id);
        android.graphics.drawable.Icon picture = icon != null
                ? android.graphics.drawable.Icon.createWithBitmap(Bitmap.createScaledBitmap(icon, 192, 192, true))
                : android.graphics.drawable.Icon.createWithResource(this, getApplicationInfo().icon);
        Intent launch = new Intent(Intent.ACTION_MAIN).setClass(this, GamePicker.class).putExtra(EXTRA_LAUNCH, id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        android.content.pm.ShortcutInfo info = new android.content.pm.ShortcutInfo.Builder(this, "game-" + id)
                .setShortLabel(entry.name).setLongLabel(entry.name).setIcon(picture).setIntent(launch).build();
        try {
            // an icon added before keeps its place; its picture and name are brought up to date
            for (android.content.pm.ShortcutInfo pinned : shortcuts.getPinnedShortcuts())
                if (pinned.getId().equals(info.getId())) { shortcuts.updateShortcuts(java.util.Collections.singletonList(info)); showNote(entry.name + " already has an icon on the home screen."); return; }
            if (!shortcuts.requestPinShortcut(info, null)) showNote("The launcher didn't take the icon.");
        } catch (IllegalStateException | IllegalArgumentException e) {
            Log.w(TAG, "Pinning a shortcut for " + id, e);
            showNote("The launcher didn't take the icon: " + e.getMessage());
        }
    }

    private void showNote(String text) {
        note = text;
        if (noteText != null) { noteText.setText(text); noteText.setVisibility(View.VISIBLE); }
    }

    private void addRow(View view, int gapDp, Runnable run) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(view.getContext(), gapDp);
        listColumn.addView(view, params);
        int index = rows.size();
        view.setOnClickListener(v -> { selected = index; showSelection(); activate(); });
        rows.add(view);
        rowActions.add(run);
    }

    private void showSelection() {
        if (cartStage != null) cartStage.choose(game);
        showStatus();
        if (rows.isEmpty()) return;
        selected = Math.max(0, Math.min(selected, rows.size() - 1));
        for (int i = 0; i < rows.size(); i++) rows.get(i).setActivated(i == selected);
        View row = rows.get(selected);
        row.post(() -> row.requestRectangleOnScreen(new Rect(0, 0, row.getWidth(), row.getHeight()), false));
    }

    // --- choosing ---------------------------------------------------------------------------------

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus) bPressedHere = false;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT: case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_BUTTON_L1: case KeyEvent.KEYCODE_BUTTON_R1:
                // the game: the strip on the lower screen and the carts on the top one
                if (down) chooseGame(game + (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_BUTTON_L1 ? -1 : 1));
                return true;
            case KeyEvent.KEYCODE_DPAD_UP: case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down && !rows.isEmpty()) {
                    selected = (selected + (code == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1) + rows.size()) % rows.size();
                    showSelection();
                }
                return true;
            case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER:
                if (down && event.getRepeatCount() == 0) activate();
                return true;
            case KeyEvent.KEYCODE_BUTTON_B:
                // a release acts only on a press that began in this window (not on one held across a window change)
                if (down && event.getRepeatCount() == 0) bPressedHere = true;
                else if (!down) {
                    boolean pressed = bPressedHere; bPressedHere = false;
                    if (!pressed || event.isCanceled()) return true;
                    if (confirmMove != null) { confirmMove = null; note = null; refill(); }
                    else if (!moving) finish();
                }
                return true;
            default:
                return super.dispatchKeyEvent(event);
        }
    }

    /** A or a tap: the pointed-at line. */
    private void activate() {
        if (starting || selected < 0 || selected >= rowActions.size()) return;
        rowActions.get(selected).run();
    }

    /** Play: the chosen game starts (after the switch warning when another game still runs). */
    private void play() {
        String id = ids.get(game);
        if (id == null || starting || moving) return;
        if (GameStorage.place(this, id) == GameStorage.Place.CARD_MISSING) { refill(); return; }
        if (EmblemGames.launchFailed(this, id) || EmblemGames.setupUnfinished(this, id)) { openPage(id); return; }
        String running = runningGame(this);
        if (running != null && !running.equals(id)) { confirmSwitch(this, running, () -> start(id)); return; }
        start(id);
    }

    /** The one warning before a game's process ending (to start another game) throws away its unsaved progress. */
    static void confirmSwitch(Context context, String running, Runnable proceed) {
        new AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Switch games?")
                .setMessage(name(running) + " is still running. Unsaved progress in it will be lost; in-game saves and save states are kept.")
                .setPositiveButton("Switch", (d, w) -> proceed.run())
                .setNegativeButton("Cancel", null).show();
    }

    /**
     * The game starts loading at once: its own process ended first if it runs another game, the files checked, then
     * the game's process started with its code loaded (GameWarmup), all while the cart turns and drops out of sight.
     * The game opens once both are done.
     */
    private void start(String id) {
        starting = true;
        EmblemGames.setCurrent(this, id);
        Intent[] prepared = {null};
        boolean[] cartGone = {false}, opened = {false};
        Runnable openWhenReady = () -> {
            if (opened[0] || prepared[0] == null || !cartGone[0]) return;
            opened[0] = true;
            try { open(prepared[0]); }
            catch (RuntimeException e) { Log.w(TAG, "Starting " + id, e); startFailed(id); }
        };
        Runnable gone = () -> { cartGone[0] = true; openWhenReady.run(); };
        Context app = getApplicationContext();
        new Thread(() -> {
            try { endOtherGame(app, id); }
            catch (java.io.IOException e) {
                Log.w(TAG, "Ending the game's process to start " + id, e);
                handler.post(() -> { opened[0] = true; starting = false; if (cartStage != null) cartStage.unseat(); showNote(e.getMessage()); });
                return;
            }
            Intent intent;
            try { intent = prepare(app, id); }
            catch (Exception e) {
                Log.w(TAG, "Preparing " + id + " to start", e);
                handler.post(() -> { opened[0] = true; startFailed(id); });
                return;
            }
            // after endOtherGame, which would end a warmed process that holds no game yet
            GameWarmup.start(app);
            handler.post(() -> { prepared[0] = intent; openWhenReady.run(); });
        }, "emblem-start").start();
        if (cartStage != null) cartStage.seat(gone);
        handler.postDelayed(gone, SEAT_TIMEOUT_MS);
    }

    /** The auto-start's way in (no cart to watch): ready the game and open it on this thread. */
    private void launchNow(String id) {
        try { open(prepare(this, id)); }
        catch (Exception e) { Log.w(TAG, "Starting " + id, e); startFailed(id); }
    }

    /**
     * Readies a game to open: a setup or move that was cut short is settled, then its files are checked and its
     * Intent made. A few file checks, so any thread.
     */
    private static Intent prepare(Context c, String id) throws Exception {
        GameImport.recoverBeforeLaunch(c, id);
        EmblemGames.setCurrent(c, id);
        return GameLaunch.intent(c, id);
    }

    private void open(Intent game) {
        GameLaunch.start(this, game);
        // the art goes in onDestroy, once the fade to the game is over: let go of it here and the fade starts from a
        // bare navy window
        finish();
    }

    /** The game could not be readied: its card is out (the picker says so), else its page opens to fix its files. */
    private void startFailed(String id) {
        starting = false;
        if (cartStage != null) cartStage.unseat();
        if (GameStorage.place(this, id) == GameStorage.Place.CARD_MISSING) { game = Math.max(0, ids.indexOf(id)); refill(); showGame(); return; }
        EmblemGames.setLaunchFailed(this, id, true);
        startActivity(new Intent(this, ExaltHome.class).putExtra(ExaltHome.EXTRA_GAME, id));
        finish();
    }

    // --- the game's process -----------------------------------------------------------------------

    /** A title's name, or its ID where EmblemDS has no entry for it. */
    private static String name(String id) { EmblemGames.Entry e = EmblemGames.entry(id); return e != null ? e.name : id; }

    /**
     * The game open in the game's process, or null: the title whose save lock that process holds (Game takes it before
     * the game opens a save and keeps it until the game closes). Asked of the system and the lock, not a preference:
     * a preference the other process writes can be stale here. A game still starting has no lock yet and counts as none.
     */
    static String runningGame(Context c) {
        if (processId(c) == -1) return null;
        for (String id : EmblemGames.installed(c)) {
            try { if (SaveArchive.heldElsewhere(c.getFilesDir(), id)) return id; }
            // a lock that can't be checked: the launch that follows reports it (GameImport.recoverBeforeLaunch, Game)
            catch (java.io.IOException e) { Log.w(TAG, "Checking whether " + id + " is running", e); }
        }
        return null;
    }

    private static int processId(Context c) {
        ActivityManager am = c.getSystemService(ActivityManager.class);
        List<ActivityManager.RunningAppProcessInfo> processes = am == null ? null : am.getRunningAppProcesses();
        if (processes == null) return -1;
        String name = c.getPackageName() + ":game";
        for (ActivityManager.RunningAppProcessInfo p : processes) if (name.equals(p.processName)) return p.pid;
        return -1;
    }

    /**
     * Ends the game's process unless it is running this very game (then the game just comes back to the front), so
     * that another game starts in a fresh process with nothing of the last one's code loaded. Blocking (up to
     * END_TIMEOUT_MS): a worker thread. The callers warned about unsaved progress where a game was open.
     */
    static void endOtherGame(Context c, String id) throws java.io.IOException {
        if (processId(c) == -1) return;
        String running = runningGame(c);
        if (id.equals(running)) return;
        Log.i(TAG, "Ending the game's process (" + (running != null ? running : "no game open") + ") to start " + id);
        endGame(c);
    }

    static final long END_TIMEOUT_MS = 5000;

    /**
     * Ends the game's process, whichever game it runs, and returns once it is gone. Blocking (up to END_TIMEOUT_MS): a
     * worker thread. Throws when it is still there then: what was to follow (a launch, a move) must not.
     */
    static void endGame(Context c) throws java.io.IOException {
        int pid = processId(c);
        if (pid == -1) return;
        android.os.Process.killProcess(pid);
        long deadline = android.os.SystemClock.uptimeMillis() + END_TIMEOUT_MS;
        // Android has no wait for another process's end: look until the system no longer lists it
        while (processId(c) == pid) {
            if (android.os.SystemClock.uptimeMillis() >= deadline)
                throw new java.io.IOException("The open game didn't close (process " + pid + " still running after " + END_TIMEOUT_MS / 1000
                        + " s). Close EmblemDS from the recent apps, then try again.");
            try { Thread.sleep(50); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new java.io.IOException("Stopped waiting for the open game to close.", e); }
        }
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    /**
     * The second screen: the showcase (the main display is the bottom one), or the strip and its lines on the chosen
     * game's ground (the main display is the top one). Touchable, never focused: the D-pad and A go to the picker's
     * window.
     */
    private final class SecondScreen extends Presentation {
        private final boolean strip;

        SecondScreen(Context context, Display display, boolean strip) { super(context, display); this.strip = strip; }

        @Override
        protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            Window window = getWindow();
            if (window != null) window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
            if (strip) {
                FrameLayout screen = new FrameLayout(getContext());
                screen.setBackground(secondGround);
                int pad = dp(getContext(), 18);
                screen.setPadding(pad, pad, pad, pad);
                screen.addView(listScreen(getContext()), new FrameLayout.LayoutParams(-1, -1));
                setContentView(screen);
            } else {
                showcase = new Showcase(getContext());
                setContentView(showcase);
            }
            fullscreen(window);
        }
    }
}
