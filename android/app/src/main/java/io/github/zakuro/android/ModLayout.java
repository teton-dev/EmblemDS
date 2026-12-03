package io.github.zakuro.android;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * What a mod's folder holds, as the layers ExaltDS keeps (Exalt.pick copies them). Read-only; nothing is written here.
 *
 * <p>The folder conventions understood:
 * <ul>
 *   <li>Luma3DS / Citra: {@code romfs}, {@code romfs_ext}, {@code exefs/code.ips|code.bps|code.bin} (or those beside
 *       romfs) and {@code exheader.bin}, in the folder itself or in {@code luma/titles/<id>} or {@code load/mods/<id>};</li>
 *   <li>the 3DSFE mod loader's SD layout {@code mods/<id>}: {@code romfs}, {@code ips/*.ips} (code patches, each
 *       applied in the order of its name) and {@code modpacks/<mod>/romfs}, each modpack its own layer;</li>
 *   <li>a {@code code patches} folder holding one IPS file per region ({@code NA.ips}, {@code EU.ips}, {@code JP.ips}),
 *       which mods ship for the player to rename to {@code code.ips}: the one for this game's region is that file.</li>
 * </ul>
 * {@code dlc} and {@code global} (Fates and Echoes only) are reported, not imported.
 */
final class ModLayout {
    /** A file of a layer: where it comes from and its path in the layer's folder. */
    static final class Item {
        final ImportPlan.Entry source; final String destination;
        Item(ImportPlan.Entry source, String destination) { this.source = source; this.destination = destination; }
    }
    /** A mod switched on or off as one. */
    static final class Layer {
        final String name; final List<Item> files = new ArrayList<>();
        Layer(String name) { this.name = name; }
        boolean changesCode() {
            for (Item item : files) if (item.destination.startsWith("code/") || item.destination.startsWith("ips/") || isModule(item.destination)) return true;
            return false;
        }
    }
    static final class Result {
        final List<Layer> layers = new ArrayList<>();
        /** Things in the folder that were left out, in words for the player. */
        final List<String> notes = new ArrayList<>();
    }

    /**
     * The game's region as the names mods use for it in file names. EmblemDS's games are known by their cart codes
     * (EmblemGames), whose last letter is the region; that also covers Fates Special Edition, whose title ID is only
     * known from the player's file. Awakening's EUR release has no entry (setup refuses it) and is named here.
     */
    private static String[] regionNames(String titleId) {
        if (titleId.equalsIgnoreCase("000400000009F100")) return new String[]{"eu", "pal", "eur"};
        String code = EmblemGames.entry(titleId.toUpperCase(Locale.ROOT)).code;
        switch (code.charAt(code.length() - 1)) {
            case 'E': return new String[]{"na", "us", "usa"};
            case 'P': return new String[]{"eu", "pal", "eur"};
            default: return new String[]{"jp", "jpn"};
        }
    }
    private static final int MAX_DEPTH = 16, MAX_FILES = 200000;

    private ModLayout() { }

    static boolean isModule(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".cro") || lower.endsWith("/static.crs");
    }

    private static boolean isTitleFolder(String name) { return name.matches("(?i)[0-9a-f]{16}"); }

    private static boolean isCodeFile(String lower) {
        return lower.equals("code.ips") || lower.equals("code.bps") || lower.equals("code.bin") || lower.equals("exheader.bin");
    }

    private static boolean marker(ImportPlan.Entry entry) {
        String lower = entry.name.toLowerCase(Locale.ROOT);
        if (!entry.directory) return isCodeFile(lower);
        return lower.equals("romfs") || lower.equals("romfs_ext") || lower.equals("exefs") || lower.equals("modpacks")
                || lower.equals("ips") || lower.equals("code patches") || lower.equals("dlc") || lower.equals("global");
    }

    private static ImportPlan.Entry child(ImportPlan.Source source, ImportPlan.Entry folder, String name, boolean directory) throws IOException {
        for (ImportPlan.Entry entry : source.children(folder.id))
            if (entry.directory == directory && entry.name.equalsIgnoreCase(name)) return entry;
        return null;
    }

    /**
     * The folder that holds the mod when the user picked it or one above it: the picked folder itself when it holds mod
     * files, else the shallowest folders below that do. A folder named for another game's title id is skipped; when
     * several remain, the one named for this game, else none is chosen (it is ambiguous).
     */
    static ImportPlan.Entry findRoot(ImportPlan.Source source, ImportPlan.Entry picked, String titleId, List<String> notes) throws IOException {
        List<ImportPlan.Entry> level = new ArrayList<>(); level.add(picked);
        boolean other = false; int visited = 0;
        for (int depth = 0; depth <= 6 && !level.isEmpty(); depth++) {
            List<ImportPlan.Entry> found = new ArrayList<>(), next = new ArrayList<>();
            for (ImportPlan.Entry folder : level) {
                if (++visited > 5000) throw new IOException("Folder nesting or cycle limit");
                List<ImportPlan.Entry> entries = source.children(folder.id);
                if (entries == null) throw new IOException("Cannot read the folder");
                boolean marked = false;
                for (ImportPlan.Entry entry : entries) { ImportPlan.safeName(entry.name); if (marker(entry)) marked = true; }
                if (marked) {
                    if (isTitleFolder(folder.name) && !folder.name.equalsIgnoreCase(titleId)) other = true;
                    else found.add(folder);
                } else for (ImportPlan.Entry entry : entries) if (entry.directory) next.add(entry);
            }
            if (found.size() > 1) {
                List<ImportPlan.Entry> named = new ArrayList<>();
                for (ImportPlan.Entry folder : found) if (folder.name.equalsIgnoreCase(titleId)) named.add(folder);
                if (named.size() == 1) return named.get(0);
                throw new IOException("Several mods found in this folder (" + names(found) + "). Import them one at a time.");
            }
            if (found.size() == 1) return found.get(0);
            level = next;
        }
        if (other) throw new IOException("This only has mods for other games, not game " + titleId + ".");
        return null;
    }

    private static String names(List<ImportPlan.Entry> folders) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < folders.size() && i < 4; i++) out.append(i == 0 ? "" : ", ").append(folders.get(i).name);
        return folders.size() > 4 ? out + ", …" : out.toString();
    }

    /**
     * The layers of the mod in the folder: the folder's own files (named packName unless the folder has a name of its
     * own, as a mod's folder usually does), and one per modpack. Null when it holds nothing of a mod.
     */
    static Result detect(ImportPlan.Source source, ImportPlan.Entry picked, String packName, String titleId) throws IOException {
        Result result = new Result();
        if (picked.name.equalsIgnoreCase("romfs") || picked.name.equalsIgnoreCase("romfs_ext")) {
            // a folder that is itself the romfs
            Layer layer = new Layer(packName);
            walk(source, picked, picked.name.toLowerCase(Locale.ROOT) + "/", layer, new int[1], 0);
            if (!layer.files.isEmpty()) result.layers.add(layer);
            return result.layers.isEmpty() ? null : result;
        }
        ImportPlan.Entry root = findRoot(source, picked, titleId, result.notes);
        if (root == null) return null;
        String own = isTitleFolder(root.name) || root.name.isEmpty() ? packName : root.name;
        Layer base = new Layer(own);
        int[] count = new int[1];
        Set<String> left = new HashSet<>();
        for (ImportPlan.Entry entry : source.children(root.id)) {
            String lower = entry.name.toLowerCase(Locale.ROOT);
            if (entry.directory) {
                switch (lower) {
                    case "romfs": case "romfs_ext": walk(source, entry, lower + "/", base, count, 0); break;
                    case "exefs": codeFolder(source, entry, base); break;
                    case "ips": ipsFolder(source, entry, base); break;
                    case "textures": walk(source, entry, "textures/", base, count, 0); break;
                    case "code patches": regionPatch(source, entry, titleId, base, result.notes); break;
                    case "modpacks": modpacks(source, entry, packName, titleId, result); break;
                    case "dlc": case "global": if (!source.children(entry.id).isEmpty()) result.notes.add("“" + entry.name + "” was not imported: ExaltDS does not load it from a mod yet."); break;
                    default: if (!source.children(entry.id).isEmpty()) left.add(entry.name);
                }
            } else if (isCodeFile(lower)) base.files.add(new Item(entry, "code/" + lower));
        }
        if (!left.isEmpty()) result.notes.add("Not imported: " + String.join(", ", left) + ".");
        if (!base.files.isEmpty()) result.layers.add(0, base);
        if (result.layers.isEmpty()) return null;
        // the same name twice would overwrite one layer with the other
        Set<String> used = new HashSet<>();
        for (Layer layer : result.layers) if (!used.add(layer.name.toLowerCase(Locale.ROOT))) throw new IOException("Two parts of this mod are both called “" + layer.name + "”.");
        return result;
    }

    private static void modpacks(ImportPlan.Source source, ImportPlan.Entry folder, String packName, String titleId, Result result) throws IOException {
        List<ImportPlan.Entry> packs = new ArrayList<>();
        for (ImportPlan.Entry pack : source.children(folder.id)) if (pack.directory) packs.add(pack);
        packs.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        for (ImportPlan.Entry pack : packs) {
            Layer layer = new Layer(pack.name);
            int[] count = new int[1];
            for (ImportPlan.Entry entry : source.children(pack.id)) {
                String lower = entry.name.toLowerCase(Locale.ROOT);
                if (entry.directory) {
                    if (lower.equals("romfs") || lower.equals("romfs_ext") || lower.equals("textures")) walk(source, entry, lower + "/", layer, count, 0);
                    else if (lower.equals("exefs")) codeFolder(source, entry, layer);
                    else if (lower.equals("ips")) ipsFolder(source, entry, layer);
                } else if (isCodeFile(lower)) layer.files.add(new Item(entry, "code/" + lower));
            }
            if (layer.files.isEmpty()) result.notes.add("The modpack “" + pack.name + "” holds no romfs or patches.");
            else result.layers.add(layer);
        }
    }

    private static void codeFolder(ImportPlan.Source source, ImportPlan.Entry folder, Layer layer) throws IOException {
        for (ImportPlan.Entry entry : source.children(folder.id)) {
            String lower = entry.name.toLowerCase(Locale.ROOT);
            if (!entry.directory && isCodeFile(lower)) layer.files.add(new Item(entry, "code/" + lower));
        }
    }

    private static void ipsFolder(ImportPlan.Source source, ImportPlan.Entry folder, Layer layer) throws IOException {
        for (ImportPlan.Entry entry : source.children(folder.id))
            if (!entry.directory && entry.name.toLowerCase(Locale.ROOT).endsWith(".ips")) layer.files.add(new Item(entry, "ips/" + entry.name));
    }

    /** A folder of one IPS per region: this game's, as the layer's code.ips. */
    private static void regionPatch(ImportPlan.Source source, ImportPlan.Entry folder, String titleId, Layer layer, List<String> notes) throws IOException {
        List<ImportPlan.Entry> files = new ArrayList<>();
        for (ImportPlan.Entry entry : source.children(folder.id)) if (!entry.directory && entry.name.toLowerCase(Locale.ROOT).endsWith(".ips")) files.add(entry);
        if (files.isEmpty()) return;
        for (ImportPlan.Entry entry : files) {
            String stem = entry.name.substring(0, entry.name.length() - 4).toLowerCase(Locale.ROOT);
            if (stem.equals(titleId.toLowerCase(Locale.ROOT)) || java.util.Arrays.asList(regionNames(titleId)).contains(stem)) {
                layer.files.add(new Item(entry, "code/code.ips"));
                return;
            }
        }
        notes.add("The code patch for this game's region is not in “" + folder.name + "”; this mod may not run properly.");
    }

    /** Every file below folder, as prefix + its path; PNGs only below textures. */
    private static void walk(ImportPlan.Source source, ImportPlan.Entry folder, String prefix, Layer layer, int[] count, int depth) throws IOException {
        if (depth > MAX_DEPTH) throw new IOException("The mod's folders nest too deeply.");
        Set<String> names = new HashSet<>();
        for (ImportPlan.Entry entry : source.children(folder.id)) {
            ImportPlan.safeName(entry.name);
            if (!names.add(entry.name.toLowerCase(Locale.ROOT))) throw new IOException("Duplicate name in the mod: " + entry.name);
            if (entry.id == null || entry.id.isEmpty()) throw new IOException("Missing document ID");
            if (++count[0] > MAX_FILES) throw new IOException("The mod has too many files.");
            if (entry.directory) walk(source, entry, prefix + entry.name + "/", layer, count, depth + 1);
            else if (!prefix.startsWith("textures/") || entry.name.toLowerCase(Locale.ROOT).endsWith(".png")) layer.files.add(new Item(entry, prefix + entry.name));
        }
    }
}
