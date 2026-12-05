package io.github.zakuro.android;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.*;

/**
 * ExaltDS: the same app built as its own package (io.github.exaltds) for Fire Emblem Awakening. It starts straight into
 * the game and replaces the pause grid with a sidebar (Sidebar.java). Everything here is only used by that build.
 *
 * Mods are kept as separate layers in files/exalt/mods/<title>/<name>/romfs, each switched on or off; applying them
 * hard-links the switched-on layers into the game's data/mods/<title>/romfs (the folder the runtime reads), so a toggle
 * costs no copying. A texture pack goes where Zakuroishi puts one (GameImport.replaceTextures). A layer may also hold a
 * textures folder (pictures for textures its romfs changes, e.g. Naga's Tear's icon sheet); applying links those into
 * the texture pack's folder under .exalt-layers/<layer>, which the pack reads with the rest.
 */
final class Exalt {
    static final String PACKAGE = "io.github.exaltds";
    static boolean is(Context c) { return PACKAGE.equals(c.getPackageName()); }

    // ---- colours: Chrom's navy and the Exalt's gold ----
    static final int PANEL_TOP = 0xF7152044, PANEL_BOTTOM = 0xF70A0F22;
    static final int GOLD = 0xFFE2B455, GOLD_SOFT = 0x66E2B455, BLUE = 0xFF3D63C8;
    static final int FOCUS = 0xFF223463, PRESS = 0xFF2D4482, INK = 0xFFFFFFFF, MUTED = 0xFFAFB9D6, DANGER = 0xFFFF8A94;

    // ---- the top screen's width with and without 16:9 (the names are per game, EmblemGames.Entry) ----
    static final float WIDE_TOP = 426.66666f, NARROW_TOP = 400f;

    static SharedPreferences prefs(Context c) {
        @SuppressWarnings("deprecation") SharedPreferences p = c.getSharedPreferences("exalt", Context.MODE_MULTI_PROCESS);
        return p;
    }
    /** 0 off, 1 FPS, 2 FPS and frame times with a graph, 3 adds the CPU and GPU temperatures. */
    static int perfLevel(Context c) { return Math.max(0, Math.min(3, prefs(c).getInt("perf_level", 0))); }


    // ---- mod layers ----

    static File layers(Context c, String id) { return new File(c.getFilesDir(), "exalt/mods/" + id); }

    static final class Layer {
        final String name; final boolean on;
        Layer(String name, boolean on) { this.name = name; this.on = on; }
        boolean feet() { return name.toLowerCase(Locale.ROOT).contains("feet"); }
        /** the Naga's Tear layer (tools/naga-tear in Awakening-Port): its scripts add the world-map introduction */
        boolean naga() { return name.toLowerCase(Locale.ROOT).contains("naga"); }
    }

    static List<Layer> list(Context c, String id) {
        Set<String> off = prefs(c).getStringSet(id + ".mods_off", Collections.emptySet());
        List<Layer> out = new ArrayList<>();
        File[] dirs = layers(c, id).listFiles(f -> f.isDirectory() && !f.getName().startsWith("."));
        if (dirs != null) for (File d : dirs) out.add(new Layer(d.getName(), !off.contains(d.getName())));
        out.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        return out;
    }

    static void setOn(Context c, String id, String name, boolean on) {
        Set<String> off = new HashSet<>(prefs(c).getStringSet(id + ".mods_off", Collections.emptySet()));
        if (on) off.remove(name); else off.add(name);
        prefs(c).edit().putStringSet(id + ".mods_off", off).commit();
    }

    static Layer feet(Context c, String id) {
        for (Layer l : list(c, id)) if (l.feet()) return l;
        return null;
    }

    static Layer naga(Context c, String id) {
        for (Layer l : list(c, id)) if (l.naga()) return l;
        return null;
    }

    /**
     * Mods that were in the game's romfs before ExaltDS managed it (an import that carried them) become the layer
     * "Imported mods", so the first Apply keeps them.
     */
    private static void adopt(Context c, String id, File romfs) throws IOException {
        File home = layers(c, id), marker = new File(home, ".managed");
        if (marker.isFile()) return;
        GameImport.mkdir(home);
        if (romfs.isDirectory()) {
            File layer = new File(home, "Imported mods");
            GameImport.mkdir(layer);
            Files.move(romfs.toPath(), new File(layer, "romfs").toPath());
        }
        if (!marker.createNewFile() && !marker.isFile()) throw new IOException("Cannot mark the mods folder");
    }

    /** Puts the switched-on layers into the game's romfs (later names win where two hold the same file). Code is left as it is. */
    static void apply(Context c, String id) throws Exception { apply(c, id, true); }

    /**
     * Puts the switched-on layers into the game's mods folder. Their code patches go there only with withCode: the
     * game's code library (title.so) is built from them, so they change together (ExaltSetup.rebuild).
     */
    static void apply(Context c, String id, boolean withCode) throws Exception {
        File version = GameImport.active(c, id), parent = GameImport.modsDir(version, id);
        GameImport.mkdir(parent);
        synchronized (GameImport.POINTER_LOCK) {
            adopt(c, id, new File(parent, "romfs"));
            stage(c, id, parent, withCode);
        }
    }

    /** Links the switched-on layers into the mods folder parent (the game's, or a build's own). */
    static void stage(Context c, String id, File parent, boolean withCode) throws IOException {
        for (String tree : new String[]{"romfs", "romfs_ext"}) {
            File live = new File(parent, tree), fresh = new File(parent, tree + ".exalt-new"), old = new File(parent, tree + ".exalt-old");
            GameImport.remove(fresh); GameImport.remove(old);
            boolean any = false;
            for (Layer l : list(c, id)) {
                if (!l.on) continue;
                File from = new File(new File(layers(c, id), l.name), tree);
                if (from.isDirectory()) { link(from, fresh); any = true; }
            }
            if (live.exists()) Files.move(live.toPath(), old.toPath());
            if (any) Files.move(fresh.toPath(), live.toPath());
            GameImport.remove(old);
        }
        // the layers' pictures, beside the texture pack's own
        File pictures = new File(new File(parent, "textures"), LAYER_TEXTURES);
        GameImport.remove(pictures);
        for (Layer l : list(c, id)) {
            if (!l.on) continue;
            File from = new File(new File(layers(c, id), l.name), "textures");
            if (from.isDirectory()) link(from, new File(pictures, l.name));
        }
        if (withCode) stageCode(c, id, parent);
    }

    /** The code files of the mods folder that layers provide, which stageCode replaces. */
    private static final String[] CODE_FILES = {"code.bin", "code.ips", "code.bps", "exheader.bin"};

    /**
     * The switched-on layers' code patches as the runtime reads them: each IPS in ips/ as "NN-layer-name.ips" (they
     * apply in name order, so in layer order); code.bin, code.bps and exheader.bin replace the game's whole, so only
     * one layer may provide each.
     */
    private static void stageCode(Context c, String id, File parent) throws IOException {
        File ips = new File(parent, "ips");
        GameImport.remove(ips);
        for (String name : CODE_FILES) GameImport.remove(new File(parent, name));
        GameImport.remove(new File(parent, "exefs"));
        Map<String, String> whole = new HashMap<>();
        int number = 0;
        for (Layer l : list(c, id)) {
            if (!l.on) continue;
            number++;
            File layer = new File(layers(c, id), l.name);
            File[] patches = new File(layer, "ips").listFiles(f -> f.isFile());
            if (patches != null) {
                Arrays.sort(patches, (x, y) -> x.getName().compareToIgnoreCase(y.getName()));
                for (File patch : patches) stagePatch(patch, new File(ips, String.format(Locale.ROOT, "%02d-%s-%s", number, l.name, patch.getName())));
            }
            File[] code = new File(layer, "code").listFiles(f -> f.isFile());
            if (code == null) continue;
            for (File file : code) {
                String name = file.getName();
                if (name.equals("code.ips")) { stagePatch(file, new File(ips, String.format(Locale.ROOT, "%02d-%s-code.ips", number, l.name))); continue; }
                String other = whole.put(name, l.name);
                if (other != null) throw new IOException("“" + other + "” and “" + l.name + "” both replace the game's " + name + ". Switch one of them off.");
                stagePatch(file, new File(parent, name));
            }
        }
    }

    private static void stagePatch(File from, File to) throws IOException {
        GameImport.mkdir(to.getParentFile());
        Files.deleteIfExists(to.toPath());
        try { Files.createLink(to.toPath(), from.toPath()); }
        catch (IOException | UnsupportedOperationException e) { Files.copy(from.toPath(), to.toPath()); }
    }

    // ---- the game's code library follows the mods that change code ----

    /**
     * What the switched-on layers change that the game's code library (title.so) is built from: their code patches and
     * the modules (.cro, static.crs) their romfs replaces. Empty when they change none; a different value from the
     * one the library was built with means it needs ExaltSetup.rebuild.
     */
    static String codeSignature(Context c, String id) {
        StringBuilder out = new StringBuilder();
        for (Layer l : list(c, id)) {
            if (!l.on) continue;
            File layer = new File(layers(c, id), l.name);
            int before = out.length();
            signature(new File(layer, "code"), "code/", out);
            signature(new File(layer, "ips"), "ips/", out);
            signature(new File(layer, "romfs"), "romfs/", out);
            if (out.length() != before) out.insert(before, l.name + "\n");
        }
        return out.toString();
    }

    private static void signature(File folder, String path, StringBuilder out) {
        File[] kids = folder.listFiles();
        if (kids == null) return;
        Arrays.sort(kids, (x, y) -> x.getName().compareTo(y.getName()));
        for (File k : kids) {
            if (k.isDirectory()) { signature(k, path + k.getName() + "/", out); continue; }
            if (path.startsWith("romfs/") && !ModLayout.isModule(path + k.getName())) continue;
            out.append(path).append(k.getName()).append(' ').append(k.length()).append(' ').append(k.lastModified()).append('\n');
        }
    }

    /** Whether the game's code library was built without the code the switched-on layers change (or with code they no longer have). */
    static boolean codePending(Context c, String id) {
        return !codeSignature(c, id).equals(prefs(c).getString(id + ".code_built", ""));
    }

    /** The code library was just built from the switched-on layers. */
    static void markCodeBuilt(Context c, String id) {
        prefs(c).edit().putString(id + ".code_built", codeSignature(c, id)).commit();
    }

    /** The folder, inside the texture pack's, that holds the switched-on layers' pictures. */
    static final String LAYER_TEXTURES = ".exalt-layers";

    private static void link(File from, File to) throws IOException {
        GameImport.mkdir(to);
        File[] kids = from.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            File target = new File(to, k.getName());
            if (k.isDirectory()) { link(k, target); continue; }
            Files.deleteIfExists(target.toPath());
            try { Files.createLink(target.toPath(), k.toPath()); }
            catch (IOException | UnsupportedOperationException e) { Files.copy(k.toPath(), target.toPath()); }
        }
    }

    static void delete(Context c, String id, String name) {
        GameImport.remove(new File(layers(c, id), name));
        setOn(c, id, name, true);
    }

    // ---- importing a mod or a texture pack from a chosen folder or ZIP ----

    /** What a picked folder or ZIP turned out to be: a mod, imported already (done), or a texture pack still to add. */
    static final class Picked implements java.io.Closeable {
        String done; GameImport.TextureImport pack; java.io.Closeable source;
        @Override public void close() { try { if (source != null) source.close(); } catch (IOException ignored) { } }
    }

    /** A folder named name (romfs: the mod's files; textures: its pictures) at most depth levels in. */
    private static ImportPlan.Entry findNamed(ImportPlan.Source s, ImportPlan.Entry at, int depth, String name) throws IOException {
        for (ImportPlan.Entry d : s.children(at.id)) if (d.directory && d.name.equalsIgnoreCase(name)) return d;
        if (depth == 0) return null;
        for (ImportPlan.Entry d : s.children(at.id)) if (d.directory) { ImportPlan.Entry found = findNamed(s, d, depth - 1, name); if (found != null) return found; }
        return null;
    }

    private static boolean hasFile(ImportPlan.Source s, ImportPlan.Entry at, String name) throws IOException {
        for (ImportPlan.Entry d : s.children(at.id)) if (!d.directory && d.name.equalsIgnoreCase(name)) return true;
        return false;
    }

    /** Copies HD movies into the game's mods folder (mods/<id>/movies), replacing any there; they play from the next start. */
    static String importMovies(Context c, String id, ImportPlan.Source source, ImportPlan.Entry movies, GameImport.Progress progress) throws Exception {
        File parent = GameImport.modsDir(GameImport.active(c, id), id);
        GameImport.mkdir(parent);
        File stage = new File(parent, "movies.exalt-new"), target = new File(parent, "movies");
        GameImport.remove(stage);
        long[] done;
        try {
            GameImport.mkdir(stage);
            List<Copy> copies = new ArrayList<>();
            collect(source, movies, stage, copies, 0);
            done = copyAll(source, copies, stage, progress);
            // the copy is what gets installed, so it is what is checked
            checkMovies(stage);
            synchronized (GameImport.POINTER_LOCK) {
                GameImport.remove(target);
                Files.move(stage.toPath(), target.toPath());
            }
        } finally { GameImport.remove(stage); }
        return "HD movies imported (" + done[1] + " files). They play from the next start of the game.";
    }

    // ---- HD movies' index, as zakuro_gpu::movie reads it: refused at import unless the player can use all of it safely ----

    /** movies.json's largest size, and all movies' thumbnails together, which the player holds in memory (Fates' are 30 MB). */
    static final long MOVIE_INDEX_BYTES = 16 << 20, MOVIE_THUMBS_BYTES = 128 << 20;
    /** A frame's thumbnail (20x12 luma, movie.rs THUMB) and a clip's index word (video.rs), in bytes. */
    static final int MOVIE_THUMB = 240, MOVIE_UNIT = 8;
    static final int MAX_MOVIES = 256, MAX_MOVIE_SCALE = 8;
    private static final java.util.regex.Pattern MOVIE_NAME = java.util.regex.Pattern.compile("[A-Za-z0-9_-]{1,64}");

    /** A movie as movies.json lists it. */
    static final class MovieEntry {
        final String name; final long frames; final int hdPairs;
        MovieEntry(String name, long frames, int hdPairs) { this.name = name; this.frames = frames; this.hdPairs = hdPairs; }
    }

    /** Refuses the HD movie folder dir unless its movies.json, and the files it names, are what the player can use. */
    static void checkMovies(File dir) throws IOException {
        File index = new File(dir, "movies.json");
        if (!index.isFile()) throw badMovies("movies.json is missing");
        if (index.length() > MOVIE_INDEX_BYTES) throw badMovies("movies.json is larger than " + (MOVIE_INDEX_BYTES >> 20) + " MB");
        int[] canvas, picture; List<MovieEntry> movies = new ArrayList<>();
        try {
            org.json.JSONObject json = new org.json.JSONObject(new String(Files.readAllBytes(index.toPath()), java.nio.charset.StandardCharsets.UTF_8));
            canvas = moviePair(json.get("canvas"), "canvas"); picture = moviePair(json.get("picture"), "picture");
            org.json.JSONArray list = json.getJSONArray("movies");
            if (list.length() > MAX_MOVIES) throw badMovies("movies.json lists more than " + MAX_MOVIES + " movies");
            for (int i = 0; i < list.length(); i++) {
                org.json.JSONObject movie = list.getJSONObject(i);
                Object name = movie.get("name"), hd = movie.get("hd");
                // org.json would turn "4" or 4.5 into a number and "true" into a boolean; the player's serde does not
                if (!(name instanceof String)) throw badMovies("a movie's name is not text");
                if (!(hd instanceof org.json.JSONArray)) throw badMovies(name + "'s hd is not a list");
                org.json.JSONArray pairs = (org.json.JSONArray) hd;
                for (int j = 0; j < pairs.length(); j++) if (!(pairs.get(j) instanceof Boolean)) throw badMovies(name + "'s hd holds something other than true or false");
                movies.add(new MovieEntry((String) name, movieNumber(movie.get("frames"), name + "'s frames"), pairs.length()));
            }
        } catch (org.json.JSONException e) { throw badMovies("movies.json is not readable (" + e.getMessage() + ")"); }
        checkMovies(dir, canvas, picture, movies);
    }

    /**
     * The rules zakuro_gpu::movie relies on: a picture of 400x240 times scale (1 to MAX_MOVIE_SCALE) in a canvas of 512x256
     * times it; 1 to MAX_MOVIES movies with distinct plain names (MOVIE_NAME, not reserved on Windows), at least a frame
     * each and MOVIE_THUMBS_BYTES of thumbnails in all; each name.thumbs exactly frames * MOVIE_THUMB bytes; hd no longer than the movie's pairs of frames; and a clip, if there is one, both
     * name.h264 and name.units, its units in order from a key frame and ending at the video's length.
     */
    static void checkMovies(File dir, int[] canvas, int[] picture, List<MovieEntry> movies) throws IOException {
        int scale = picture[0] / 400;
        if (scale < 1 || scale > MAX_MOVIE_SCALE || picture[0] != 400 * scale || picture[1] != 240 * scale
                || canvas[0] != 512 * scale || canvas[1] != 256 * scale)
            throw badMovies("pictures of " + picture[0] + "x" + picture[1] + " in " + canvas[0] + "x" + canvas[1] + " are not a frame's size times 1 to " + MAX_MOVIE_SCALE);
        if (movies.isEmpty()) throw badMovies("movies.json lists no movies");
        if (movies.size() > MAX_MOVIES) throw badMovies("movies.json lists more than " + MAX_MOVIES + " movies");
        long frames = 0;
        for (MovieEntry movie : movies) {
            if (movie.frames < 1) throw badMovies(movie.name + " has " + movie.frames + " frames");
            frames += movie.frames;
            // checked as declared, before any file is looked at; each count is at most MOVIE_THUMBS_BYTES, so the sum can't wrap
            if (frames > MOVIE_THUMBS_BYTES / MOVIE_THUMB) throw badMovies("the movies have more than " + MOVIE_THUMBS_BYTES / MOVIE_THUMB + " frames in all");
        }
        Set<String> names = new HashSet<>();
        for (MovieEntry movie : movies) {
            if (!MOVIE_NAME.matcher(movie.name).matches() || ImportPlan.windowsReserved(movie.name))
                throw badMovies("a movie is named \"" + movie.name + "\"; names are 1 to 64 letters, digits, _ and -");
            if (!names.add(movie.name.toLowerCase(Locale.ROOT))) throw badMovies(movie.name + " is listed twice");
            File thumbs = new File(dir, movie.name + ".thumbs");
            if (!thumbs.isFile() || thumbs.length() != movie.frames * MOVIE_THUMB)
                throw badMovies(movie.name + ".thumbs is missing or not " + movie.frames * MOVIE_THUMB + " bytes");
            long pairs = (movie.frames + 1) / 2;
            if (movie.hdPairs > pairs) throw badMovies(movie.name + "'s hd lists more than its " + pairs + " pairs of frames");
            File video = new File(dir, movie.name + ".h264"), units = new File(dir, movie.name + ".units");
            if (video.exists() || units.exists()) checkClip(movie.name, video, units, pairs);
        }
    }

    private static void checkClip(String name, File video, File units, long pairs) throws IOException {
        if (!video.isFile() || !units.isFile()) throw badMovies(name + " needs both its .h264 and its .units, or neither");
        long words = units.length() / MOVIE_UNIT;
        if (units.length() % MOVIE_UNIT != 0 || words < 2 || words > pairs + 1)
            throw badMovies(name + ".units is " + units.length() + " bytes, not 2 to " + (pairs + 1) + " words of " + MOVIE_UNIT);
        java.nio.ByteBuffer index = java.nio.ByteBuffer.wrap(Files.readAllBytes(units.toPath())).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        long previous = 0;
        for (int i = 0; i < words; i++) {
            long word = index.getLong(), start = word >>> 1;
            if (i == 0 && (word & 1) == 0) throw badMovies(name + ".units doesn't start on a key frame");
            if (start < previous) throw badMovies(name + ".units is out of order");
            previous = start;
        }
        // the last word is where the video ends: every unit then lies inside the file, as the player reads it
        if (previous != video.length()) throw badMovies(name + ".units ends at " + previous + ", not at the video's " + video.length() + " bytes");
    }

    private static int[] moviePair(Object value, String what) throws IOException {
        if (!(value instanceof org.json.JSONArray) || ((org.json.JSONArray) value).length() != 2) throw badMovies(what + " is not two numbers");
        org.json.JSONArray pair = (org.json.JSONArray) value;
        long width = movieNumber(pair.opt(0), what), height = movieNumber(pair.opt(1), what);
        if (width > 1 << 16 || height > 1 << 16) throw badMovies(what + " is too large");
        return new int[]{(int) width, (int) height};
    }

    private static long movieNumber(Object value, String what) throws IOException {
        if (!(value instanceof Integer || value instanceof Long) || ((Number) value).longValue() < 0) throw badMovies(what + " is not a whole number");
        return ((Number) value).longValue();
    }

    private static IOException badMovies(String why) {
        return new IOException("These HD movies can't be used: " + why + ". Make them again with the HD movie importer.");
    }

    private static boolean hasPng(ImportPlan.Source s, ImportPlan.Entry at, int depth) throws IOException {
        for (ImportPlan.Entry d : s.children(at.id)) {
            if (!d.directory && d.name.toLowerCase(Locale.ROOT).endsWith(".png")) return true;
            if (d.directory && depth > 0 && hasPng(s, d, depth - 1)) return true;
        }
        return false;
    }

    static String safeName(String s) {
        s = s == null ? "" : s.replaceAll("[^A-Za-z0-9 _().-]+", "_").replaceAll("^[ ._]+", "").trim();
        if (s.length() > 60) s = s.substring(0, 60);
        return s.isEmpty() ? "Mod" : s;
    }

    /**
     * Opens the chosen folder (zip false) or ZIP: a romfs mod becomes a new layer (switched on) at once; anything holding
     * pictures is a texture pack, returned checked against the installed pack for the caller to add (GameImport.addTextures).
     */
    static Picked pick(Context c, String id, Uri uri, boolean zip, GameImport.Progress progress) throws Exception {
        Picked picked = new Picked();
        try {
            ImportPlan.Source source; ImportPlan.Entry root; String archiveName = null;
            if (zip) {
                String name = GameImport.documentName(c.getContentResolver(), uri);
                String lowerName = name.toLowerCase(Locale.ROOT);
                for (String extension : new String[]{".zip", ".7z"}) if (lowerName.endsWith(extension)) name = name.substring(0, name.length() - extension.length());
                archiveName = name;
                String archiveRoot;
                if (isSevenZip(c, uri)) {
                    File folder = SevenZip.extract(c, uri, progress);
                    picked.source = () -> GameImport.remove(folder.getParentFile());
                    source = new FolderSource(); archiveRoot = folder.getPath();
                } else {
                    ZipSource z = GameImport.openZip(c, uri); picked.source = z; source = z; archiveRoot = ZipSource.ROOT;
                }
                // an archive holding one folder (the usual way packs are made): that folder is the root
                List<ImportPlan.Entry> top = source.children(archiveRoot);
                root = top.size() == 1 && top.get(0).directory ? top.get(0) : new ImportPlan.Entry(archiveRoot, name, true, -1);
            } else {
                ContentResolver r = c.getContentResolver();
                String rootId = DocumentsContract.getTreeDocumentId(uri), rootName = rootId;
                try (Cursor cur = r.query(DocumentsContract.buildDocumentUriUsingTree(uri, rootId), new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                    if (cur != null && cur.moveToFirst()) rootName = cur.getString(0);
                }
                source = new GameImport.DocumentsSource(r, uri);
                root = new ImportPlan.Entry(rootId, rootName, true, -1);
            }
            return pickFrom(c, id, source, root, archiveName, picked, progress);
        } catch (Exception e) { picked.close(); throw e; }
    }

    /**
     * pick once the source is open: root is the folder to import, archiveName the picked archive's name without its
     * extension (null for a folder). picked.source, if set, is what closes source; picked is closed on failure.
     */
    static Picked pickFrom(Context c, String id, ImportPlan.Source source, ImportPlan.Entry root, String archiveName,
            Picked picked, GameImport.Progress progress) throws Exception {
        try {
            // HD movies made from the player's own video (tools/hd-movies): a folder holding movies.json
            ImportPlan.Entry movies = hasFile(source, root, "movies.json") ? root : findNamed(source, root, 2, "movies");
            if (movies != null && hasFile(source, movies, "movies.json")) {
                picked.done = importMovies(c, id, source, movies, progress);
                picked.close();
                return picked;
            }
            // the name of the layer a mod's own files make: its folder's, or the archive's when that is only a layout folder
            String own = root.name.toLowerCase(Locale.ROOT);
            boolean layout = own.equals("mods") || own.equals("luma") || own.equals("titles") || own.equals("load") || own.equals("romfs") || own.equals("romfs_ext");
            String packName = safeName(layout && archiveName != null && !archiveName.isEmpty() ? archiveName : root.name);
            ModLayout.Result mod = ModLayout.detect(source, root, packName, id);
            if (mod == null) {
                // a texture pack may come as ZIPs inside the picked archive or folder (Fates' combined HD pack)
                NestedZipSource pack = new NestedZipSource(source, GameImport.zipTemp(c, archiveName == null));
                java.io.Closeable outer = picked.source;
                picked.source = () -> { try { pack.close(); } finally { if (outer != null) outer.close(); } };
                ImportPlan.Entry packRoot = NestedZipSource.wrap(root);
                if (!hasPng(pack, packRoot, 6)) throw new IOException("This " + (archiveName != null ? "archive" : "folder") + " holds neither a mod (romfs, ips or modpacks folders, or a code patch) nor PNG pictures (a texture pack).");
                picked.pack = GameImport.inspectTextures(c, id, pack, packRoot.id);
                return picked;
            }
            picked.done = importLayers(c, id, source, mod, progress);
            picked.close();
            return picked;
        } catch (Exception e) { picked.close(); throw e; }
    }

    private static boolean isSevenZip(Context c, Uri uri) throws IOException {
        try (java.io.InputStream in = c.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("Cannot read the chosen file.");
            byte[] head = new byte[6];
            int got = 0;
            while (got < head.length) { int n = in.read(head, got, head.length - got); if (n < 0) break; got += n; }
            return got == 6 && Arrays.equals(head, new byte[]{'7', 'z', (byte) 0xBC, (byte) 0xAF, 0x27, 0x1C});
        }
    }

    /** Copies the mod's layers into the layer folders, each replacing one of the same name; says what came in. */
    private static String importLayers(Context c, String id, ImportPlan.Source source, ModLayout.Result mod, GameImport.Progress progress) throws Exception {
        File home = layers(c, id); GameImport.mkdir(home);
        File stage = new File(home, ".import");
        GameImport.remove(stage); GameImport.mkdir(stage);
        List<String> names = new ArrayList<>();
        Set<String> used = new HashSet<>();
        List<Copy> copies = new ArrayList<>();
        long[] done;
        boolean code = false;
        try {
            for (ModLayout.Layer layer : mod.layers) {
                String name = safeName(layer.name);
                if (!used.add(name.toLowerCase(Locale.ROOT))) throw new IOException("Two parts of this mod are both called “" + name + "”.");
                for (ModLayout.Item item : layer.files) copies.add(new Copy(item.source, new File(new File(stage, name), item.destination)));
                code |= layer.changesCode();
                names.add(name);
            }
            done = copyAll(source, copies, stage, progress);
            if (done[1] == 0) throw new IOException("The mod's folders are empty.");
            for (String name : names) {
                File target = new File(home, name);
                GameImport.remove(target);
                Files.move(new File(stage, name).toPath(), target.toPath());
                setOn(c, id, name, true);
            }
        } finally { GameImport.remove(stage); }
        StringBuilder text = new StringBuilder(names.size() == 1 ? "Mod “" + names.get(0) + "”" : names.size() + " mods (" + String.join(", ", names) + ")");
        text.append(" imported (").append(done[1]).append(" files).");
        for (String note : mod.notes) text.append('\n').append(note);
        if (code) text.append("\nIt patches the game's code; that works after Apply and restart. Optionally, Rebuild for these mods in the Mods page makes it run at full speed.");
        return text.toString();
    }

    /** A file to copy from an import source, and its size once known. */
    static final class Copy {
        final ImportPlan.Entry from; final File to; long size;
        Copy(ImportPlan.Entry from, File to) { this.from = from; this.to = to; size = from.size; }
    }

    /** Lists a folder's files, in its folders too, as copies into to (HD movies). */
    private static void collect(ImportPlan.Source s, ImportPlan.Entry from, File to, List<Copy> copies, int depth) throws IOException {
        if (depth > 16) throw new IOException("The folders nest too deeply.");
        for (ImportPlan.Entry d : s.children(from.id)) {
            ImportPlan.safeName(d.name);
            File out = new File(to, d.name);
            if (d.directory) collect(s, d, out, copies, depth + 1); else copies.add(new Copy(d, out));
        }
    }

    /**
     * Copies files from an import source into stage, which exists: first the bytes they need must be free there, with
     * GameImport.margin left over, and then no file may give more bytes than its size said, so a pack can't fill the storage.
     * Returns {bytes, files} copied.
     */
    static long[] copyAll(ImportPlan.Source s, List<Copy> copies, File stage, GameImport.Progress progress) throws IOException {
        long total = 0;
        try {
            for (Copy copy : copies) {
                // a folder picked through Android's documents may not say a file's size; its file does
                if (copy.size < 0) try (java.nio.channels.SeekableByteChannel in = s.open(copy.from.id)) { copy.size = in.size(); }
                total = Math.addExact(total, copy.size);
            }
        } catch (ArithmeticException e) { throw new IOException("The files to import are too large.", e); }
        long free = stage.getUsableSpace();
        if (!GameImport.fits(free, total, 0))
            throw new IOException("Not enough free space: this needs " + (total >> 20) + " MB and " + (GameImport.margin(total) >> 20)
                    + " MB must stay free, but only " + (free >> 20) + " MB are. Nothing was imported.");
        long[] done = {0, 0};
        try { for (Copy copy : copies) copyFile(s, copy, done, progress); }
        catch (IOException e) { if (GameImport.outOfSpace(e)) throw new IOException(GameImport.NO_SPACE, e); throw e; }
        return done;
    }

    private static void copyFile(ImportPlan.Source s, Copy copy, long[] done, GameImport.Progress progress) throws IOException {
        GameImport.mkdir(copy.to.getParentFile());
        java.nio.ByteBuffer buffer = java.nio.ByteBuffer.allocate(1 << 16);
        long copied = 0;
        try (java.nio.channels.SeekableByteChannel in = s.open(copy.from.id); java.io.FileOutputStream o = new java.io.FileOutputStream(copy.to)) {
            for (;;) {
                buffer.clear(); int n = in.read(buffer);
                if (n < 0) break;
                if (n == 0) throw new IOException("Cannot read " + copy.from.name);
                copied += n;
                if (copied > copy.size) throw new IOException("A file grew while it was imported: " + copy.from.name);
                o.write(buffer.array(), 0, n); done[0] += n;
            }
        }
        if (copied != copy.size) throw new IOException("A file changed or was cut short while it was imported: " + copy.from.name);
        done[1]++;
        if (progress != null && done[1] % 16 == 0) progress.update(done[0], (int) done[1], copy.from.name);
    }

    // ---- settings the sidebar changes (saved; they apply when the game restarts) ----

    static void setWide(GameSettings s, EmblemGames.Entry game, boolean on) {
        if (on) s.enhancements.add(game.wide); else s.enhancements.remove(game.wide);
        s.values.put("top_width", on ? WIDE_TOP : NARROW_TOP);
    }
    static boolean wide(GameSettings s, EmblemGames.Entry game) { return game.wide != null && s.enhancements.contains(game.wide); }

    /** The game's combat speed: 0 its own 30 fps, else 1 + the index of its entry's combat enhancement that is on. */
    static int combat(GameSettings s, EmblemGames.Entry game) {
        for (int i = 0; i < game.combat.length; i++) if (s.enhancements.contains(game.combat[i][1])) return i + 1;
        return 0;
    }
    static void setCombat(GameSettings s, EmblemGames.Entry game, int mode) {
        for (String[] speed : game.combat) s.enhancements.remove(speed[1]);
        // the test names an earlier build used
        s.enhancements.remove("Original combat 60 test"); s.enhancements.remove("Faster combat 60 test");
        if (mode > 0) s.enhancements.add(game.combat[mode - 1][1]);
    }

    /**
     * EmblemDS's recommended settings, once, when a game is first set up: of 16:9, no glow and 60 fps combat (its first
     * speed, Awakening's at its own speed), what the game's entry has. A game set up before keeps its settings.
     */
    static void firstSetup(Context c, String id) {
        if (prefs(c).getBoolean(id + ".defaults", false)) return;
        EmblemGames.Entry game = EmblemGames.entry(id);
        if (game == null) return;
        GameSettings s = GameSettings.load(c, id);
        if (game.wide != null) setWide(s, game, true);
        if (game.noGlow) s.enhancements.add("No glow");
        if (game.combat.length > 0) setCombat(s, game, 1);
        s.save(c);
        prefs(c).edit().putBoolean(id + ".defaults", true).commit();
    }

    // ---- temperatures: the hottest CPU zone and the hottest GPU zone (thermal zone names differ by chip maker) ----

    private static List<File> cpuZones, gpuZones;

    private static String read(File f) {
        try { return new String(Files.readAllBytes(f.toPath())).trim(); } catch (Exception e) { return null; }
    }

    private static void findZones() {
        cpuZones = new ArrayList<>(); gpuZones = new ArrayList<>();
        File[] zones = new File("/sys/class/thermal").listFiles(f -> f.getName().startsWith("thermal_zone"));
        if (zones == null) return;
        for (File z : zones) {
            String type = read(new File(z, "type"));
            File temp = new File(z, "temp");
            if (type == null || read(temp) == null) continue;
            type = type.toLowerCase(Locale.ROOT);
            if (type.contains("gpu") || type.contains("g3d") || type.contains("mali")) gpuZones.add(temp);
            else if (type.startsWith("cpu") || type.contains("cluster") || type.equals("big") || type.equals("mid") || type.equals("little")) cpuZones.add(temp);
        }
    }

    private static int hottest(List<File> zones) {
        int best = -1;
        for (File f : zones) {
            String s = read(f);
            if (s == null) continue;
            try {
                long v = Long.parseLong(s);
                if (v >= 1000) v /= 1000;
                if (v > 0 && v < 150 && v > best) best = (int) v;
            } catch (NumberFormatException ignored) { }
        }
        return best;
    }

    /** {CPU, GPU} in °C; -1 where the device does not say. */
    static int[] temperatures() {
        if (cpuZones == null) findZones();
        return new int[]{hottest(cpuZones), hottest(gpuZones)};
    }
}
