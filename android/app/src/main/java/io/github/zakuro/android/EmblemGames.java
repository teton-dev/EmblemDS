package io.github.zakuro.android;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.SortedSet;

/**
 * The games EmblemDS plays, in the picker's order, and which of them is the current one. Setup's native side
 * (crates/zakuro-android/src/setup.rs, enum Game) recognises the same games; this adds what the picker and the menu
 * show and which of EmblemDS's own mods a game has.
 *
 * <p>A game's title ID is known once it is set up (setup reads it from the player's file). Fates Special Edition is
 * recognised by its product code until a dump confirms its title ID, so its entry has none: an installed game whose
 * ID matches no entry with an ID is that one.
 */
final class EmblemGames {
    private EmblemGames() { }

    static final class Entry {
        /** The title ID, or null when it is only known from the player's file (Fates Special Edition). */
        final String id;
        final String name;
        /** The few words the picker writes under it before it is set up. */
        final String note;
        /** The cartridge's code, printed on the back of its cart in the picker. */
        final String code;
        /** EmblemDS's Awakening mods: the feet, Naga's Tear and Recall Fate, Bonus Box, combat at 60 fps, HD movies. */
        final boolean awakeningMods;

        Entry(String id, String name, String note, String code, boolean awakeningMods) {
            this.id = id; this.name = name; this.note = note; this.code = code; this.awakeningMods = awakeningMods;
        }
    }

    static final Entry AWAKENING = new Entry("00040000000A0500", "Fire Emblem Awakening", "US release", "CTR-P-AFEE", true);
    static final Entry ECHOES = new Entry("00040000001B4000", "Fire Emblem Echoes: Shadows of Valentia", "US release", "CTR-P-AJJE", false);
    static final Entry FATES = new Entry(null, "Fire Emblem Fates", "Special Edition (US): all three paths", "CTR-P-BFZE", false);
    static final Entry[] ALL = {AWAKENING, ECHOES, FATES};

    /** Whether a title is Awakening (the only one with EmblemDS's own mods). */
    static boolean isAwakening(String id) { return AWAKENING.id.equals(id); }

    /** The installed games' title IDs. */
    static SortedSet<String> installed(Context c) { return GameImport.importedIds(c.getFilesDir()); }

    /** The entry a title ID belongs to: the one with that ID, else (an installed title no entry names) Fates. */
    static Entry entry(String id) {
        if (id == null) return null;
        for (Entry e : ALL) if (id.equals(e.id)) return e;
        return FATES;
    }

    /** The installed title of an entry, or null when it isn't set up. */
    static String installedId(Context c, Entry e) {
        for (String id : installed(c)) if (entry(id) == e) return id;
        return null;
    }

    /** The games in the picker's order, each with its installed title ID (null when not set up). */
    static List<String> installedIds(Context c) {
        List<String> ids = new ArrayList<>();
        for (Entry e : ALL) ids.add(installedId(c, e));
        return ids;
    }

    // ---- the current game: the one played last ----

    private static SharedPreferences prefs(Context c) { return Exalt.prefs(c); }

    /** The game played last if it is still installed, else the first installed one, else null. */
    static String current(Context c) {
        SortedSet<String> ids = installed(c);
        String last = prefs(c).getString("last_game", null);
        if (last != null && ids.contains(last)) return last;
        for (Entry e : ALL) { String id = installedId(c, e); if (id != null) return id; }
        return null;
    }

    static void setCurrent(Context c, String id) { prefs(c).edit().putString("last_game", id).commit(); }

    /** Whether opening the app starts the game played last instead of the picker (with one game it always does). */
    static boolean autoStart(Context c) { return prefs(c).getBoolean("auto_start_last", false); }
    static void setAutoStart(Context c, boolean on) { prefs(c).edit().putBoolean("auto_start_last", on).apply(); }

    // ---- a game's start failed last time (per game) ----

    static boolean launchFailed(Context c, String id) { return prefs(c).getBoolean("launch_failed_" + id, false); }
    static void setLaunchFailed(Context c, String id, boolean failed) { prefs(c).edit().putBoolean("launch_failed_" + id, failed).commit(); }

    /**
     * Carries settings from ExaltDS (one game, Awakening) over: its "launch_failed" becomes Awakening's own. Once; any
     * time before the first use of the per-game value is fine.
     */
    static void migrate(Context c) {
        SharedPreferences p = prefs(c);
        if (!p.contains("launch_failed")) return;
        p.edit().putBoolean("launch_failed_" + AWAKENING.id, p.getBoolean("launch_failed", false)).remove("launch_failed").commit();
    }

    /** The installed game's folder, or null. */
    static File version(Context c, String id) {
        try { return GameImport.active(c, id); } catch (Exception e) { return null; }
    }
}
