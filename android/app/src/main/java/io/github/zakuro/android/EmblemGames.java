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
 * <p>Setup reads a game's title ID from the player's file and accepts only these IDs, so every installed title has an
 * entry.
 */
final class EmblemGames {
    private EmblemGames() { }

    static final class Entry {
        /** The title ID (16 uppercase hex digits). */
        final String id;
        final String name;
        /** The few words the picker writes under it before it is set up. */
        final String note;
        /** The cartridge's code, printed on the back of its cart in the picker. */
        final String code;
        /** EmblemDS's Awakening-only mods: the feet, Naga's Tear and Recall Fate, Bonus Box. */
        final boolean awakeningMods;
        /**
         * The features each game has its own version of, made at its own addresses (enhancements.txt by title): the
         * 16:9 enhancement's name, or null; the combat speeds beyond the game's own 30 fps, as {menu label, enhancement
         * name}; whether HD movies know the game's movies; whether it has a "No glow" enhancement. A game shows the rows
         * it has, and its first setup turns on what it has (Exalt.firstSetup).
         */
        final String wide;
        final String[][] combat;
        final boolean hdMovies;
        final boolean noGlow;

        Entry(String id, String name, String note, String code, boolean awakeningMods, String wide, String[][] combat, boolean hdMovies,
                boolean noGlow) {
            this.id = id; this.name = name; this.note = note; this.code = code; this.awakeningMods = awakeningMods;
            this.wide = wide; this.combat = combat; this.hdMovies = hdMovies; this.noGlow = noGlow;
        }

        /** The region the release is for ("USA", "EUR"), from the last letter of its cart code. */
        String region() {
            switch (code.charAt(code.length() - 1)) {
                case 'P': return "EUR";
                case 'J': return "JPN";
                default: return "USA";
            }
        }

        /** The release's badge in the showcase: "NA", "EUR", "JPN". */
        String regionBadge() { String r = region(); return r.equals("USA") ? "NA" : r; }
    }

    private static final String[][] AWAKENING_COMBAT =
            {{"60 fps, original speed", "Combat 60 fps (original speed)"}, {"60 fps, faster", "Combat 60 fps (faster)"}};
    static final Entry AWAKENING = new Entry("00040000000A0500", "Fire Emblem Awakening", "US release", "CTR-P-AFEE", true,
            "16:9", AWAKENING_COMBAT, true, true);
    // the European release: the same mods and enhancements at its own addresses (exalt-mods' awakening_eur.txt,
    // enhancements.txt), its own cart so both releases can be set up side by side
    static final Entry AWAKENING_EUR = new Entry("000400000009F100", "Fire Emblem Awakening", "European release", "CTR-P-AFEP", true,
            "16:9", AWAKENING_COMBAT, true, true);
    static final Entry ECHOES = new Entry("00040000001B4000", "Fire Emblem Echoes: Shadows of Valentia", "US release", "CTR-P-AJJE", false,
            "16:9", new String[][]{{"60 fps", "Combat 60 fps"}}, true, true);
    // Fates Special Edition: a "No glow" is still to be made for its own code (PLAN.MD)
    static final Entry FATES = new Entry("0004000000179800", "Fire Emblem Fates", "Special Edition (US): all three paths", "CTR-P-BFZE", false,
            "16:9", new String[][]{{"60 fps", "Combat 60 fps"}}, true, false);
    static final Entry[] ALL = {AWAKENING, AWAKENING_EUR, ECHOES, FATES};

    /** The game's name without "Fire Emblem" and its subtitle, for where there is little room: "Awakening", "Echoes", "Fates". */
    static String shortName(Entry e) {
        String name = e.name.startsWith("Fire Emblem ") ? e.name.substring("Fire Emblem ".length()) : e.name;
        int colon = name.indexOf(':');
        return colon > 0 ? name.substring(0, colon) : name;
    }

    /** Whether a title is Awakening, either release (the only one with EmblemDS's own mods). */
    static boolean isAwakening(String id) { Entry e = entry(id); return e != null && e.awakeningMods; }

    /** The installed games' title IDs. */
    static SortedSet<String> installed(Context c) { return GameImport.importedIds(c.getFilesDir()); }

    /** The entry a title ID belongs to, or null for a title EmblemDS doesn't play. */
    static Entry entry(String id) {
        if (id == null) return null;
        for (Entry e : ALL) if (id.equalsIgnoreCase(e.id)) return e;
        return null;
    }

    /**
     * The entry of the title setup found in the player's file. expected: the title ID of the game being set up again,
     * which the file must be; null for a first setup, which takes whichever game the file is.
     */
    static Entry setupEntry(String found, String expected) throws java.io.IOException {
        Entry e = entry(found);
        if (e == null) throw new java.io.IOException("Setup found title " + found + ", which EmblemDS has no entry for. Nothing was changed.");
        Entry wanted = entry(expected);
        if (expected != null && wanted != null && wanted != e && wanted.name.equals(e.name)) throw new java.io.IOException("This file is the "
                + e.region() + " release of " + e.name + " (" + found + "), not the " + wanted.region() + " release (" + expected + ") being set up"
                + " again. Choose that release's file, or set up the " + e.region() + " release from its own cart in the game list. Nothing was changed.");
        if (expected != null && !found.equalsIgnoreCase(expected)) throw new java.io.IOException("This file is " + e.name + " (" + found + "), not "
                + (wanted != null ? wanted.name + " (" + expected + ")" : expected) + ". Choose that game's file to set it up again, or set up "
                + e.name + " from the game list. Nothing was changed.");
        return e;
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

    // ---- a setup that was cut short (per game) ----

    /**
     * Set before a setup can make its new version active and cleared after its last step (layers, mods, the move to a
     * card). Still set when the player returns means the app was closed or failed in between: the game's layers or
     * files may be incomplete, so the game page offers only setting it up again.
     */
    static boolean setupUnfinished(Context c, String id) { return prefs(c).getBoolean("setup_unfinished_" + id, false); }
    static void setSetupUnfinished(Context c, String id, boolean unfinished) { prefs(c).edit().putBoolean("setup_unfinished_" + id, unfinished).commit(); }

    // ---- a game's start failed last time (per game) ----

    /**
     * Whether the game's start failed last time: it reported an error, or it began starting (setLaunchAttempt) and the
     * app's game process went away before the start was done, as a native crash does without reporting anything.
     */
    static boolean launchFailed(Context c, String id) {
        return prefs(c).getBoolean("launch_failed_" + id, false) || prefs(c).getBoolean("launch_attempt_" + id, false);
    }
    static void setLaunchFailed(Context c, String id, boolean failed) {
        android.content.SharedPreferences.Editor edit = prefs(c).edit().putBoolean("launch_failed_" + id, failed);
        if (!failed) edit.putBoolean("launch_attempt_" + id, false);
        edit.commit();
    }
    /** The game began starting (set) or got far enough to count as started, or ended on purpose (cleared). */
    static void setLaunchAttempt(Context c, String id, boolean attempting) { prefs(c).edit().putBoolean("launch_attempt_" + id, attempting).commit(); }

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
