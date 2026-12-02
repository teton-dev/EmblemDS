package io.github.zakuro.android;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import java.io.File;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Developer settings access over adb, guarded by the DUMP permission (adb shell/system only):
 * {@code adb shell am broadcast -n io.github.zakuro.android/.DebugSettings --es game ID [--es set '{"resolution":2}']}
 * ({@code "enhancements":["16:9"]} replaces the game's enabled enhancements; names are matched at launch)
 * or {@code --ez list true}. Result data is JSON with code 0, an error text with code 1 (invalid input, nothing written)
 * or code 2 (unknown game). Changes are stored like the UI does and apply at the next game launch: the game runs in
 * the separate :game process and reads its settings only when it starts.
 */
public final class DebugSettings extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (!isOrderedBroadcast()) return;
        try {
            if (intent.getBooleanExtra("list", false)) { setResult(0, list(context), null); return; }
            String id = intent.getStringExtra("game");
            if (id == null || !id.matches("[0-9A-Fa-f]{16}") || !ids(context).contains(id = id.toUpperCase(Locale.ROOT))) {
                setResult(2, "Unknown game " + id, null); return;
            }
            String transfer = intent.getStringExtra("transfer");
            if (transfer != null) { setResult(0, transfer(context, id, transfer), null); return; }
            // --es hdimport <file>: HD movies from a video in the transfer folder (transfer/<id>/<file>), on a thread;
            // its progress and result go to logcat ("HD movie import")
            String video = intent.getStringExtra("hdimport");
            if (video != null) {
                java.io.File file = new java.io.File(context.getExternalFilesDir(null), "transfer/" + id + "/" + new java.io.File(video).getName());
                if (!file.isFile()) throw new IllegalArgumentException("no " + file);
                Context app = context.getApplicationContext(); String game = id;
                new Thread(() -> {
                    try { android.util.Log.e("Zakuro", "HD movie import: done. " + ExaltMovies.importPath(app, game, file.getPath())); }
                    catch (Exception e) { android.util.Log.e("Zakuro", "HD movie import: failed: " + e.getMessage()); }
                }, "exalt-hd-movies").start();
                setResult(0, "{\"hdimport\":\"" + file + "\"}", null);
                return;
            }
            // --es textureimport <folder>: a texture pack pushed to transfer/<id>/<folder>, added through the same
            // importer as the sidebar's (pictures replace installed ones), on a thread; the result goes to logcat
            String pack = intent.getStringExtra("textureimport");
            if (pack != null) {
                File folder = new File(context.getExternalFilesDir(null), "transfer/" + id + "/" + new File(pack).getName());
                if (!folder.isDirectory()) throw new IllegalArgumentException("no folder " + folder);
                Context app = context.getApplicationContext(); String game = id;
                new Thread(() -> {
                    try {
                        GameImport.TextureImport found = GameImport.inspectTextures(app, game, new FolderSource(), folder.getPath());
                        android.util.Log.e("Zakuro", "Texture import: " + found.pictures + " pictures, " + found.clashing.size() + " already installed");
                        android.util.Log.e("Zakuro", "Texture import: done. " + GameImport.addTextures(app, found, true, (bytes, files, name) -> {}));
                    } catch (Exception e) { android.util.Log.e("Zakuro", "Texture import: failed: " + e); }
                }, "exalt-textures").start();
                setResult(0, "{\"textureimport\":\"" + folder + "\"}", null);
                return;
            }
            GameSettings settings = GameSettings.load(context, id);
            String set = intent.getStringExtra("set");
            if (set != null) {
                JSONObject object = new JSONObject(set); Map<String, Object> changes = new LinkedHashMap<>();
                for (Iterator<String> keys = object.keys(); keys.hasNext();) { String key = keys.next(); changes.put(key, object.get(key)); }
                settings = settings.copy(); apply(settings, changes); settings.save(context);
            }
            setResult(0, json(settings), null);
        } catch (IllegalArgumentException | org.json.JSONException e) {
            setResult(1, String.valueOf(e.getMessage()), null);
        } catch (RuntimeException e) {
            setResult(1, e.toString(), null);
        }
    }
    /**
     * {@code --es transfer out} copies the game's in-game saves and save states to this app's external files
     * (Android/data/<package>/files/transfer/<id>/{user,states}), where adb can pull them; {@code in} copies them back
     * from there, replacing the current ones. Moves a game's saves between Zakuroishi and ExaltDS. Close the game first.
     * {@code movies} copies HD movies (transfer/<id>/movies, made by tools/hd-movies) into the game's mods folder alone.
     */
    private static String transfer(Context context, String id, String direction) {
        try (SaveArchive.Guard ignored = SaveArchive.lock(context.getFilesDir(), id)) {
            File outside = new File(context.getExternalFilesDir(null), "transfer/" + id);
            File user = new File(context.getFilesDir(), "savedata/" + id + "/user");
            File states = new File(GameImport.active(context, id), "data/states/" + id);
            if (direction.equals("out")) {
                GameImport.remove(outside);
                if (user.isDirectory()) GameImport.copyTree(user, new File(outside, "user"));
                if (states.isDirectory()) GameImport.copyTree(states, new File(outside, "states"));
                readable(outside); // copies keep the private files' 0600, which adb cannot read
            } else if (direction.equals("in")) {
                File inUser = new File(outside, "user"), inStates = new File(outside, "states");
                if (inUser.isDirectory()) { GameImport.remove(user); GameImport.copyTree(inUser, user); }
                if (inStates.isDirectory()) { GameImport.remove(states); GameImport.copyTree(inStates, states); }
            } else if (direction.equals("movies")) {
                File inMovies = new File(outside, "movies");
                if (!new File(inMovies, "movies.json").isFile()) throw new IllegalArgumentException("no movies.json in " + inMovies);
                File movies = new File(GameImport.modsDir(GameImport.active(context, id), id), "movies");
                GameImport.remove(movies);
                GameImport.copyTree(inMovies, movies);
            } else throw new IllegalArgumentException("transfer must be out, in or movies");
            return "{\"transfer\":\"" + direction + "\",\"path\":\"" + outside + "\"}";
        } catch (IllegalArgumentException e) { throw e; }
        catch (Exception e) { throw new IllegalArgumentException("transfer failed: " + e); }
    }
    private static void readable(File f) {
        f.setReadable(true, false);
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) readable(k);
    }
    private static Set<String> ids(Context context) {
        File[] files = new File(context.getFilesDir(), "imports").listFiles(); Set<String> found = new TreeSet<>();
        if (files != null) for (File file : files) if (file.getName().matches("[0-9A-F]{16}\\.active(\\.bak)?")) found.add(file.getName().substring(0, 16));
        return found;
    }
    private static String list(Context context) throws org.json.JSONException {
        JSONArray out = new JSONArray();
        for (String id : ids(context)) {
            String name = GameSettings.preferences(context).getString(id + ".name", "").trim();
            if (name.isEmpty()) try { name = GameMetadata.name(GameImport.active(context, id), id); } catch (Exception e) { name = "Game " + id.substring(8); }
            out.put(new JSONObject().put("id", id).put("name", name));
        }
        return out.toString();
    }
    /** One-line JSON of the settings a script can change. */
    static String json(GameSettings s) {
        StringBuilder out = new StringBuilder("{\"resolution\":").append(s.resolution).append(",\"textures\":").append(s.textures)
            .append(",\"driver\":\"").append(s.driver).append("\",\"advanced\":{");
        boolean first = true;
        for (GameSettings.Setting setting : GameSettings.ALL) {
            if (!first) out.append(','); first = false;
            Object value = s.values.get(setting.key);
            out.append('"').append(setting.key).append("\":");
            if (value instanceof String) out.append('"').append(value).append('"'); else out.append(value);
        }
        return out.append("},\"enhancements\":").append(new JSONArray(s.enhancements)).append('}').toString();
    }
    /** Validates every change first and only then mutates settings; on any problem throws IllegalArgumentException and leaves them untouched. */
    static void apply(GameSettings s, Map<String, Object> changes) {
        Map<String, Object> staged = new LinkedHashMap<>();
        for (Map.Entry<String, Object> change : changes.entrySet()) {
            String key = change.getKey(); Object value = change.getValue();
            switch (key) {
                case "resolution":
                    if (!(value instanceof Number) || ((Number) value).doubleValue() != Math.rint(((Number) value).doubleValue())
                        || ((Number) value).intValue() < 1 || ((Number) value).intValue() > 4) throw new IllegalArgumentException("resolution must be an integer 1-4");
                    staged.put(key, ((Number) value).intValue()); break;
                case "textures":
                    if (!(value instanceof Boolean)) throw new IllegalArgumentException("textures must be true or false");
                    staged.put(key, value); break;
                case "driver":
                    if (!(value instanceof String) || !(((String) value).isEmpty() || ((String) value).matches("[0-9a-fA-F-]{36}")))
                        throw new IllegalArgumentException("driver must be an imported driver id or empty");
                    staged.put(key, value); break;
                case "enhancements": {
                    // the same limits GameSettings.load keeps
                    if (!(value instanceof JSONArray) || ((JSONArray) value).length() > 32) throw new IllegalArgumentException("enhancements must be a list of at most 32 names");
                    List<String> names = new ArrayList<>();
                    for (int i = 0; i < ((JSONArray) value).length(); i++) {
                        Object name = ((JSONArray) value).opt(i);
                        if (!(name instanceof String) || ((String) name).isEmpty() || ((String) name).length() > 120) throw new IllegalArgumentException("enhancement names must be 1-120 characters");
                        names.add((String) name);
                    }
                    staged.put(key, names); break;
                }
                default: {
                    GameSettings.Setting setting = null;
                    for (GameSettings.Setting candidate : GameSettings.ALL) if (candidate.key.equals(key)) setting = candidate;
                    if (setting == null) throw new IllegalArgumentException("Unknown setting " + key);
                    staged.put(key, typed(setting, value));
                }
            }
        }
        for (Map.Entry<String, Object> change : staged.entrySet()) {
            switch (change.getKey()) {
                case "resolution": s.resolution = (Integer) change.getValue(); break;
                case "textures": s.textures = (Boolean) change.getValue(); break;
                case "driver": s.driver = (String) change.getValue(); break;
                case "enhancements": { s.enhancements.clear(); @SuppressWarnings("unchecked") List<String> names = (List<String>) change.getValue(); s.enhancements.addAll(names); break; }
                default: s.values.put(change.getKey(), change.getValue());
            }
        }
    }
    private static Object typed(GameSettings.Setting setting, Object value) {
        String key = setting.key;
        if (setting.initial instanceof Boolean) {
            if (!(value instanceof Boolean)) throw new IllegalArgumentException(key + " must be true or false");
            return value;
        }
        if (setting.initial instanceof String) {
            if (!(value instanceof String) || !Arrays.asList(setting.choices).contains(value))
                throw new IllegalArgumentException(key + " must be one of " + String.join("|", setting.choices));
            return value;
        }
        if (!(value instanceof Number)) throw new IllegalArgumentException(key + " must be a number");
        double number = ((Number) value).doubleValue();
        if (!(number >= setting.min && number <= setting.max)) throw new IllegalArgumentException(key + " must be between " + setting.min + " and " + setting.max);
        if (setting.initial instanceof Integer) {
            if (number != Math.rint(number)) throw new IllegalArgumentException(key + " must be an integer");
            return Integer.valueOf((int) number);
        }
        return Float.valueOf((float) number);
    }
}
