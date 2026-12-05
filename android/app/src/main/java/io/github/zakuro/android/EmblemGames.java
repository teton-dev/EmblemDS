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
        /** The title ID (16 uppercase hex digits) of the release the picker shows before it is set up. */
        final String id;
        final String name;
        /** The few words the picker writes under it before it is set up. */
        final String note;
        /** That release's cartridge code, printed on the back of its cart in the picker. */
        final String code;
        /**
         * Every release setup takes for this game, as {title ID, cart code}, id and code first. One cart in the picker
         * stands for any of them; whichever is set up is the game's installed title.
         */
        final String[][] releases;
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
                boolean noGlow, String[]... otherReleases) {
            this.id = id; this.name = name; this.note = note; this.code = code; this.awakeningMods = awakeningMods;
            this.wide = wide; this.combat = combat; this.hdMovies = hdMovies; this.noGlow = noGlow;
            releases = new String[otherReleases.length + 1][];
            releases[0] = new String[]{id, code};
            System.arraycopy(otherReleases, 0, releases, 1, otherReleases.length);
        }

        /** Whether a title ID is one of this game's releases. */
        boolean has(String titleId) {
            for (String[] r : releases) if (r[0].equalsIgnoreCase(titleId)) return true;
            return false;
        }

        /** The cart code of a title ID's release; the first release's for null or a title of another game. */
        String code(String titleId) {
            if (titleId != null) for (String[] r : releases) if (r[0].equalsIgnoreCase(titleId)) return r[1];
            return code;
        }

        /** The region a release is for ("USA", "EUR"), from the last letter of its cart code. */
        String region(String titleId) {
            String c = code(titleId);
            switch (c.charAt(c.length() - 1)) {
                case 'P': return "EUR";
                case 'J': return "JPN";
                default: return "USA";
            }
        }
    }

    // Awakening: the US release, or the European one (EmblemDS's overrides relocated to its addresses, exalt-mods)
    static final Entry AWAKENING = new Entry("00040000000A0500", "Fire Emblem Awakening", "US or European release", "CTR-P-AFEE", true,
            "16:9", new String[][]{{"60 fps, original speed", "Combat 60 fps (original speed)"}, {"60 fps, faster", "Combat 60 fps (faster)"}}, true, true,
            new String[]{"000400000009F100", "CTR-P-AFEP"});
    static final Entry ECHOES = new Entry("00040000001B4000", "Fire Emblem Echoes: Shadows of Valentia", "US release", "CTR-P-AJJE", false,
            "16:9", new String[][]{{"60 fps", "Combat 60 fps"}}, true, true);
    // Fates Special Edition: a "No glow" is still to be made for its own code (PLAN.MD)
    static final Entry FATES = new Entry("0004000000179800", "Fire Emblem Fates", "Special Edition (US): all three paths", "CTR-P-BFZE", false,
            "16:9", new String[][]{{"60 fps", "Combat 60 fps"}}, true, false);
    static final Entry[] ALL = {AWAKENING, ECHOES, FATES};

    /** The game's name without "Fire Emblem" and its subtitle, for where there is little room: "Awakening", "Echoes", "Fates". */
    static String shortName(Entry e) {
        String name = e.name.startsWith("Fire Emblem ") ? e.name.substring("Fire Emblem ".length()) : e.name;
        int colon = name.indexOf(':');
        return colon > 0 ? name.substring(0, colon) : name;
    }

    /** Whether a title is Awakening, either release (the only one with EmblemDS's own mods). */
    static boolean isAwakening(String id) { return id != null && AWAKENING.has(id); }

    /** The installed games' title IDs. */
    static SortedSet<String> installed(Context c) { return GameImport.importedIds(c.getFilesDir()); }

    /** The entry a title ID belongs to, or null for a title EmblemDS doesn't play. */
    static Entry entry(String id) {
        if (id == null) return null;
        for (Entry e : ALL) if (e.has(id)) return e;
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
        if (expected != null && wanted == e && !found.equalsIgnoreCase(expected)) throw new java.io.IOException("This file is the " + e.region(found)
                + " release of " + e.name + " (" + found + "), but the " + e.region(expected) + " release (" + expected + ") is set up, and its saves"
                + " belong to it. Choose a file of the " + e.region(expected) + " release to set it up again. Nothing was changed.");
        if (expected != null && !found.equalsIgnoreCase(expected)) throw new java.io.IOException("This file is " + e.name + " (" + found + "), not "
                + (wanted != null ? wanted.name + " (" + expected + ")" : expected) + ". Choose that game's file to set it up again, or set up "
                + e.name + " from the game list. Nothing was changed.");
        return e;
    }

    /** The installed title of an entry, or null when it isn't set up. With two of its releases set up, the one played last. */
    static String installedId(Context c, Entry e) {
        SortedSet<String> ids = installed(c);
        String last = prefs(c).getString("last_game", null);
        if (last != null && ids.contains(last) && e.has(last)) return last;
        for (String id : ids) if (entry(id) == e) return id;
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
