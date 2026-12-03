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
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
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
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Set;

/**
 * EmblemDS's launcher: the game picker (after the goldenrod-eterna/SinjohDS picker). The games are 3DS cartridges in
 * a row on the top screen (CartStage), each with a label made from its own icon and banner, and a list on the bottom
 * screen (or beside the carts on a device with one screen): the games, then "Automatically start the last game on
 * boot". A game that isn't set up is greyed out; choosing it offers to set it up (ExaltHome).
 *
 * <p>Opening the app starts a game straight away when only one is set up, or the last one played when the player
 * ticked the box; the game's menu ("Switch or add game") opens the picker with {@link #EXTRA_CHOOSE}, after warning
 * that unsaved progress will be lost.
 *
 * <p>The game runs in a process of its own (":game", the manifest). Starting another game while one is still running
 * there (left with Home rather than through its menu) ends that process first, after the same warning.
 */
public final class GamePicker extends Activity implements DisplayManager.DisplayListener {
    private static final String TAG = "EmblemDS";
    /** Opened to choose: never starts a game by itself. */
    static final String EXTRA_CHOOSE = "emblem_choose";
    private static final int BACKGROUND = 0xFF0C1124;
    private static final int STATUS_BAR = 0x8C070A16;
    /** A game starts this long after it is chosen even if the cart's seating never reports back. */
    private static final int SEAT_TIMEOUT_MS = 1200;

    private DisplayManager displayManager;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private ListPresentation lowerScreen;
    private boolean resumed, starting;
    private CartStage cartStage;

    /** The games in the row's order: their installed title IDs (null: not set up). */
    private List<String> ids = new ArrayList<>();
    /** The list's lines: the games, then the option. */
    private final List<View> rows = new ArrayList<>();
    private int selected;
    private LinearLayout listColumn;
    /** The set-up game whose options the list shows instead of the games (Y), or null. */
    private String optionsFor;
    /** What each of the options' lines does, in the lines' order. */
    private final List<Runnable> optionActions = new ArrayList<>();
    /** The options' note under the game's name: where its files are, a move's question, progress or outcome. */
    private String optionsNote;
    /** A move the options asked to confirm: to the card (true) or to internal storage (false); null for none. */
    private Boolean confirmMove;
    private boolean moving;
    private TextView optionsText;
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
        String current = EmblemGames.current(this);
        // Straight into a game: the only one, or the last one played when the player asked for that. Not after a failed
        // start, when the game's page shows instead to fix its files.
        if (!choosing && current != null && (installed.size() == 1 || EmblemGames.autoStart(this))
                && GameStorage.place(this, current) != GameStorage.Place.CARD_MISSING) {
            if (EmblemGames.launchFailed(this, current)) {
                startActivity(new Intent(this, ExaltHome.class).putExtra(ExaltHome.EXTRA_GAME, current));
                finish();
                return;
            }
            if (!askDiagnostics(() -> launchNow(current))) launchNow(current);
            return;
        }
        loadGames();
        String pointAt = current;
        selected = 0;
        for (int i = 0; i < ids.size(); i++) if (pointAt != null && pointAt.equals(ids.get(i))) selected = i;
        moveToMainDisplay();
        askDiagnostics(null);
    }

    @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent); setIntent(intent); }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        starting = false;
        loadGames();
        placeList();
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
        // Art the picker has not read yet (a game set up before EmblemDS): read now, off the main thread
        for (String id : ids) {
            if (id != null && !CartArt.extracted(this, id)) {
                Context app = getApplicationContext();
                new Thread(() -> {
                    String problem = CartArt.extract(app, id);
                    if (problem != null) Log.w(TAG, "Cart art of " + id + ": " + problem);
                    else handler.post(() -> { if (!isDestroyed()) refreshCarts(); });
                }, "emblem-cart-art").start();
            }
        }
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
        if (cartStage != null) cartStage.setCarts(cards(cartStage), selected);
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

    /** The built-in lower panel: the lowest-numbered public display other than the main one (a TV added later is higher). */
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

    /** The carts on this (top) screen and the list on the lower one; with one screen, both here side by side. */
    private void placeList() {
        if (!resumed || isFinishing() || starting) { dismissLowerScreen(); return; }
        Display lower = lowerDisplay();
        if (lowerScreen != null && lower != null && lowerScreen.getDisplay().getDisplayId() == lower.getDisplayId()) return;
        dismissLowerScreen();
        if (lower != null) {
            try {
                lowerScreen = new ListPresentation(this, lower);
                lowerScreen.show();
                setContentView(topScreen(false));
                fullscreen(getWindow());
                return;
            } catch (WindowManager.InvalidDisplayException | WindowManager.BadTokenException e) {
                Log.w(TAG, "Could not show the list on display " + lower.getDisplayId() + ": " + e);
                lowerScreen = null;
            }
        }
        setContentView(topScreen(true));
        fullscreen(getWindow());
    }

    private void dismissLowerScreen() {
        if (lowerScreen != null) {
            try { lowerScreen.dismiss(); } catch (RuntimeException ignored) { }
            lowerScreen = null;
        }
    }

    private static void fullscreen(Window window) {
        if (window == null) return;
        window.setDecorFitsSystemWindows(false);
        WindowInsetsController c = window.getInsetsController();
        if (c != null) { c.hide(WindowInsets.Type.systemBars()); c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE); }
    }

    /** The carts under the status bar; withList: the list beside them (one screen). */
    private View topScreen(boolean withList) {
        FrameLayout screen = new FrameLayout(this);
        screen.setBackgroundColor(BACKGROUND);
        LinearLayout across = new LinearLayout(this);
        across.setOrientation(LinearLayout.HORIZONTAL);
        cartStage = CartStage.create(this, BACKGROUND);
        if (cartStage != null) {
            across.addView(cartStage, new LinearLayout.LayoutParams(0, -1, 1.3f));
            refreshCarts();
        } else {
            TextView name = new TextView(this);
            name.setText("EmblemDS"); name.setTextColor(Exalt.INK); name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 40);
            name.setGravity(Gravity.CENTER);
            across.addView(name, new LinearLayout.LayoutParams(0, -1, 1.3f));
        }
        if (withList) {
            View list = listScreen(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1f);
            lp.topMargin = dp(this, 48);
            across.addView(list, lp);
        }
        screen.addView(across, new FrameLayout.LayoutParams(-1, -1));
        screen.addView(statusBar(), new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        return screen;
    }

    /** The pointed-at game's name on the left; the time and the battery's charge on the right. */
    private View statusBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(STATUS_BAR);
        bar.setPadding(dp(this, 18), dp(this, 8), dp(this, 18), dp(this, 8));
        statusName = statusText();
        bar.addView(statusName, new LinearLayout.LayoutParams(0, -2, 1));
        statusClock = statusText();
        bar.addView(statusClock);
        showStatus();
        return bar;
    }

    private TextView statusText() {
        TextView t = new TextView(this);
        t.setTextColor(Exalt.INK); t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); t.setSingleLine(true);
        return t;
    }

    private void showStatus() {
        if (statusName != null) {
            int game = Math.min(selected, EmblemGames.ALL.length - 1);
            statusName.setText(EmblemGames.ALL[game].name);
        }
        if (statusClock != null) {
            String time = DateFormat.getTimeFormat(this).format(new Date()).replace(' ', ' ');
            Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            int level = battery == null ? -1 : battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = battery == null ? -1 : battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            statusClock.setText(level >= 0 && scale > 0 ? time + "    " + Math.round(100f * level / scale) + "%" : time);
        }
    }

    /** The list: a line per game (greyed when not set up), then the auto-start option, in a column that scrolls. */
    private View listScreen(Context context) {
        FrameLayout screen = new FrameLayout(context);
        screen.setBackgroundColor(BACKGROUND);
        listColumn = new LinearLayout(context);
        listColumn.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(context, 22);
        listColumn.setPadding(pad, pad, pad, pad);
        ScrollView scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(listColumn);
        screen.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        fillList();
        return screen;
    }

    private void fillList() {
        rows.clear();
        if (listColumn == null) return;
        Context context = listColumn.getContext();
        listColumn.removeAllViews();
        optionsText = null;
        if (optionsFor != null) { fillOptions(context); return; }
        listColumn.addView(heading(context, "Choose a game"));
        for (int i = 0; i < EmblemGames.ALL.length; i++) addRow(gameRow(context, i), 12);
        CheckBox auto = new CheckBox(context);
        auto.setText("Automatically start the last game on boot");
        auto.setTextColor(Exalt.INK); auto.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        auto.setButtonTintList(ColorStateList.valueOf(Exalt.GOLD));
        auto.setChecked(EmblemGames.autoStart(this));
        auto.setClickable(false); auto.setFocusable(false); // the line takes the tap and A
        auto.setPadding(dp(context, 10), dp(context, 12), dp(context, 14), dp(context, 12));
        auto.setBackground(rowBackground(context, 0x00000000));
        addRow(auto, 18);
        TextView hint = new TextView(context);
        hint.setText("With one game set up, EmblemDS always starts it. A: choose   Y: the game's options (storage, saves, setup)   B: close");
        hint.setTextColor(Exalt.MUTED); hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hint.setPadding(dp(context, 4), dp(context, 14), 0, 0);
        listColumn.addView(hint);
        showSelection();
    }

    private static TextView heading(Context context, String text) {
        TextView title = new TextView(context);
        title.setText(text); title.setTextColor(Exalt.GOLD); title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        title.setTypeface(Typeface.DEFAULT_BOLD); title.setLetterSpacing(0.1f);
        return title;
    }

    // --- a game's options: where its files are, its page -------------------------------------------

    /** The options of optionsFor, on the list's screen: moving its files between internal storage and a microSD card, its page. */
    private void fillOptions(Context context) {
        optionActions.clear();
        String id = optionsFor;
        EmblemGames.Entry game = EmblemGames.entry(id);
        listColumn.addView(heading(context, game.name));
        optionsText = new TextView(context);
        optionsText.setTextColor(Exalt.INK); optionsText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        optionsText.setPadding(dp(context, 4), dp(context, 10), dp(context, 4), dp(context, 4));
        listColumn.addView(optionsText);
        if (moving) {
            optionsText.setText(optionsNote);
            option(context, "Stop", () -> { GameStorage.stop = true; optionsText.setText("Stopping…"); });
            return;
        }
        if (confirmMove != null) {
            boolean toCard = confirmMove;
            optionsText.setText(optionsNote);
            option(context, toCard ? "Move to microSD card" : "Move to Internal Storage", () -> runMove(id, toCard));
            option(context, "Cancel", () -> { confirmMove = null; optionsNote = null; refill(); });
            return;
        }
        GameStorage.Place place = GameStorage.place(this, id);
        boolean card = GameStorage.card(this) != null;
        String where = place == GameStorage.Place.INTERNAL ? "Its files are on internal storage." + (card ? "" : " Put in a microSD card to move them there.")
                : place == GameStorage.Place.CARD ? "Its files are on the microSD card. Its code and saves are on internal storage."
                : GameStorage.CARD_OUT;
        optionsText.setText(optionsNote != null ? optionsNote + "\n\n" + where : where);
        if (place == GameStorage.Place.INTERNAL && card) option(context, "Move to microSD card", () -> askMove(id, true));
        if (place == GameStorage.Place.CARD) option(context, "Move to Internal Storage", () -> askMove(id, false));
        option(context, "Saves and setup", () -> openPage(id));
        option(context, "Back", this::closeOptions);
    }

    private void option(Context context, String label, Runnable action) {
        TextView line = new TextView(context);
        line.setText(label); line.setTextColor(Exalt.INK); line.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        line.setTypeface(Typeface.DEFAULT_BOLD);
        int pad = dp(context, 14);
        line.setPadding(pad, pad, pad, pad);
        line.setBackground(rowBackground(context, Exalt.FOCUS));
        optionActions.add(action);
        addRow(line, 10);
    }

    /** Shows the list again as it is now (games or options), the first line pointed at. */
    private void refill() {
        selected = 0;
        fillList();
        showSelection();
    }

    private void openOptions(String id, String note) {
        optionsFor = id; optionsNote = note; confirmMove = null;
        refill();
    }

    private void closeOptions() {
        if (moving) return;
        String id = optionsFor;
        optionsFor = null; optionsNote = null; confirmMove = null;
        loadGames();
        fillList();
        selected = Math.max(0, ids.indexOf(id));
        showSelection();
    }

    private void openPage(String id) {
        startActivity(new Intent(this, ExaltHome.class).putExtra(ExaltHome.EXTRA_GAME, id));
        finish();
    }

    /** The move's question: how much it copies, the free space, and that a running game ends. */
    private void askMove(String id, boolean toCard) {
        confirmMove = toCard;
        optionsNote = "Measuring the game's files…";
        refill();
        Context app = getApplicationContext();
        new Thread(() -> {
            String text;
            try {
                long size = GameStorage.size(app, id);
                long free = toCard ? GameStorage.cardFree(app) : GameStorage.internalFree(app);
                text = String.format(java.util.Locale.ROOT, "Moves %.1f GB of the game's files (the game file, DLC, textures, HD movies and mods) to %s, which has %.1f GB free. "
                        + "Its code and saves stay on internal storage.", size / 1e9, toCard ? "the microSD card" : "internal storage", free / 1e9);
                String running = runningGame(app);
                if (id.equals(running)) text += "\n\n" + EmblemGames.entry(id).name + " is running: moving its files ends it. Unsaved progress will be lost; in-game saves and save states are kept.";
            } catch (Exception e) { text = e.getMessage(); }
            String note = text;
            handler.post(() -> {
                if (isDestroyed() || !id.equals(optionsFor) || confirmMove == null || moving) return;
                optionsNote = note;
                if (optionsText != null) optionsText.setText(note);
            });
        }, "emblem-measure").start();
    }

    private void runMove(String id, boolean toCard) {
        moving = true; confirmMove = null;
        optionsNote = "Starting…";
        refill();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Context app = getApplicationContext();
        new Thread(() -> {
            String done;
            try {
                if (id.equals(runningGame(app))) endGame(app);
                GameStorage.move(app, id, toCard, (copied, total) -> handler.post(() -> {
                    String text = String.format(java.util.Locale.ROOT, "Copying… %.1f of %.1f GB", copied / 1e9, total / 1e9);
                    optionsNote = text;
                    if (optionsText != null && moving) optionsText.setText(text);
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
                optionsFor = id; optionsNote = result;
                refill();
            });
        }, "emblem-move").start();
    }

    private View gameRow(Context context, int index) {
        EmblemGames.Entry game = EmblemGames.ALL[index];
        String id = ids.get(index);
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int pad = dp(context, 12);
        row.setPadding(pad, pad, pad, pad);
        row.setBackground(rowBackground(context, id != null ? Exalt.FOCUS : 0xFF161C33));
        ImageView icon = new ImageView(context);
        Bitmap art = id == null ? null : CartArt.icon(context, id);
        if (art != null) { icon.setImageBitmap(art); icon.getDrawable().setFilterBitmap(false); }
        else {
            GradientDrawable blank = new GradientDrawable(); blank.setColor(0xFF242B45); blank.setCornerRadius(dp(context, 6));
            icon.setBackground(blank);
        }
        row.addView(icon, new LinearLayout.LayoutParams(dp(context, 48), dp(context, 48)));
        LinearLayout words = new LinearLayout(context);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(context, 14), 0, 0, 0);
        TextView name = new TextView(context);
        name.setText(game.name); name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        name.setTextColor(id != null ? Exalt.INK : 0xFF7A829C); name.setTypeface(Typeface.DEFAULT_BOLD);
        words.addView(name);
        TextView note = new TextView(context);
        GameStorage.Place place = id == null ? null : GameStorage.place(context, id);
        note.setText(id == null ? "Not set up: choose to set it up" : game.note
                + (place == GameStorage.Place.CARD ? " · on microSD card" : place == GameStorage.Place.CARD_MISSING ? " · microSD card not in" : "")
                + (EmblemGames.launchFailed(context, id) ? " · stopped last time" : ""));
        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13); note.setTextColor(id != null ? Exalt.MUTED : 0xFF59607A);
        words.addView(note);
        row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        row.setAlpha(id != null ? 1f : 0.7f);
        return row;
    }

    private void addRow(View view, int gapDp) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(view.getContext(), gapDp);
        listColumn.addView(view, params);
        int index = rows.size();
        view.setOnClickListener(v -> { selected = index; showSelection(); activate(); });
        view.setOnLongClickListener(v -> { selected = index; showSelection(); manage(); return true; });
        rows.add(view);
    }

    /** "Activated" marks the D-pad's choice: the lower screen's window never takes focus (the keys stay here). */
    private static StateListDrawable rowBackground(Context context, int color) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[] {android.R.attr.state_activated}, rowShape(context, color, true));
        states.addState(new int[] {android.R.attr.state_pressed}, rowShape(context, color, true));
        states.addState(new int[] {}, rowShape(context, color, false));
        return states;
    }

    private static GradientDrawable rowShape(Context context, int color, boolean chosen) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(context, 14));
        if (chosen) shape.setStroke(dp(context, 3), Exalt.GOLD);
        return shape;
    }

    private void showSelection() {
        if (rows.isEmpty()) return;
        selected = Math.max(0, Math.min(selected, rows.size() - 1));
        for (int i = 0; i < rows.size(); i++) rows.get(i).setActivated(i == selected);
        View row = rows.get(selected);
        row.post(() -> row.requestRectangleOnScreen(new Rect(0, 0, row.getWidth(), row.getHeight()), false));
        if (optionsFor != null) return; // the carts stay on the game whose options these are
        if (selected < EmblemGames.ALL.length && cartStage != null) cartStage.choose(selected);
        if (selected < EmblemGames.ALL.length) showStatus();
    }

    // --- choosing ---------------------------------------------------------------------------------

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_DOWN: case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down && !rows.isEmpty()) {
                    // The list runs down the lower screen and the carts across the top one: both ways move along it
                    boolean back = code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_LEFT;
                    selected = (selected + (back ? -1 : 1) + rows.size()) % rows.size();
                    showSelection();
                }
                return true;
            case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER:
                if (down && event.getRepeatCount() == 0) activate();
                return true;
            case KeyEvent.KEYCODE_BUTTON_Y:
                if (down && event.getRepeatCount() == 0) manage();
                return true;
            case KeyEvent.KEYCODE_BUTTON_B:
                if (!down) {
                    if (optionsFor == null) finish();
                    else if (confirmMove != null) { confirmMove = null; optionsNote = null; refill(); }
                    else closeOptions();
                }
                return true;
            default:
                return super.dispatchKeyEvent(event);
        }
    }

    /** A or a tap: a set-up game starts, one that isn't offers setup, the option flips. */
    private void activate() {
        if (starting || selected < 0 || selected >= rows.size()) return;
        if (optionsFor != null) { if (selected < optionActions.size()) optionActions.get(selected).run(); return; }
        if (selected >= EmblemGames.ALL.length) {
            EmblemGames.setAutoStart(this, !EmblemGames.autoStart(this));
            ((CheckBox) rows.get(selected)).setChecked(EmblemGames.autoStart(this));
            return;
        }
        EmblemGames.Entry game = EmblemGames.ALL[selected];
        String id = ids.get(selected);
        if (id == null) {
            int index = selected;
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(game.name + " isn't set up")
                    .setMessage("Set it up now from your own copy of the game? It takes about 5 to 15 minutes.")
                    .setPositiveButton("Set up", (d, w) -> {
                        startActivity(new Intent(this, ExaltHome.class).putExtra(ExaltHome.EXTRA_ENTRY, index));
                        finish();
                    })
                    .setNegativeButton("Not now", null).show();
            return;
        }
        if (GameStorage.place(this, id) == GameStorage.Place.CARD_MISSING) { openOptions(id, null); return; }
        if (EmblemGames.launchFailed(this, id)) { openPage(id); return; }
        String running = runningGame(this);
        if (running != null && !running.equals(id)) {
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Switch games?")
                    .setMessage(EmblemGames.entry(running).name + " is still running. Unsaved progress in it will be lost; in-game saves and save states are kept.")
                    .setPositiveButton("Switch", (d, w) -> start(id))
                    .setNegativeButton("Cancel", null).show();
            return;
        }
        start(id);
    }

    /** Y or a long press: the pointed-at game's options (where its files are, its page), or its setup. */
    private void manage() {
        if (starting || optionsFor != null || selected >= EmblemGames.ALL.length) return;
        String id = ids.get(selected);
        if (id != null) { openOptions(id, null); return; }
        startActivity(new Intent(this, ExaltHome.class).putExtra(ExaltHome.EXTRA_ENTRY, selected));
        finish();
    }

    /** The cart slots in, then the game starts (its own process ended first if it runs another game). */
    private void start(String id) {
        starting = true;
        EmblemGames.setCurrent(this, id);
        boolean[] launched = {false};
        Runnable go = () -> {
            if (launched[0]) return;
            launched[0] = true;
            Context app = getApplicationContext();
            new Thread(() -> {
                endOtherGame(app, id);
                handler.post(() -> launchNow(id));
            }, "emblem-start").start();
        };
        if (cartStage != null) cartStage.seat(go);
        handler.postDelayed(go, SEAT_TIMEOUT_MS);
    }

    private void launchNow(String id) {
        try {
            EmblemGames.setCurrent(this, id);
            GameLaunch.start(this, GameLaunch.intent(this, id));
            finish();
        } catch (Exception e) {
            if (GameStorage.place(this, id) == GameStorage.Place.CARD_MISSING) { starting = false; openOptions(id, null); return; }
            EmblemGames.setLaunchFailed(this, id, true);
            starting = false;
            startActivity(new Intent(this, ExaltHome.class).putExtra(ExaltHome.EXTRA_GAME, id));
            finish();
        }
    }

    // --- the game's process -----------------------------------------------------------------------

    /** The game whose screen (Game) is open in the game's process, or null. Game keeps this up to date. */
    static String runningGame(Context c) {
        String id = Exalt.prefs(c).getString("running_game", null);
        return id != null && processId(c) != -1 ? id : null;
    }

    static void setRunningGame(Context c, String id) {
        if (id == null) Exalt.prefs(c).edit().remove("running_game").commit();
        else Exalt.prefs(c).edit().putString("running_game", id).commit();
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
     * that another game starts in a fresh process with nothing of the last one's code loaded. Blocking (up to a
     * second): a worker thread. The callers warned about unsaved progress where a game was open.
     */
    static void endOtherGame(Context c, String id) {
        String running = Exalt.prefs(c).getString("running_game", null);
        if (processId(c) == -1 || id.equals(running)) return;
        Log.i(TAG, "Ending the game's process (" + running + ") to start " + id);
        endGame(c);
    }

    /** Ends the game's process, whichever game it runs. Blocking (up to a second): a worker thread. */
    static void endGame(Context c) {
        int pid = processId(c);
        if (pid == -1) return;
        android.os.Process.killProcess(pid);
        setRunningGame(c, null);
        for (int i = 0; i < 20 && processId(c) != -1; i++) {
            try { Thread.sleep(50); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
        }
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    /** The list on the lower screen. Touchable, never focused: the D-pad and A go to the picker's window. */
    private final class ListPresentation extends Presentation {
        ListPresentation(Context context, Display display) { super(context, display); }

        @Override
        protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            Window window = getWindow();
            if (window != null) window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
            setContentView(listScreen(getContext()));
            fullscreen(window);
        }
    }
}
