package io.github.zakuro.android;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.*;

/** Host checks of how a mod's folder becomes layers; the layouts are those of real mods, as downloaded. */
public final class ModLayoutCheck {
    private static final String US = "00040000000A0500", EU = "000400000009F100";

    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }

    private static void file(File root, String path, String text) throws IOException {
        File f = new File(root, path);
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), text.getBytes());
    }

    private static ModLayout.Result detect(File folder, String id) throws IOException {
        return ModLayout.detect(new FolderSource(), new ImportPlan.Entry(folder.getPath(), folder.getName(), true, -1), "Pack", id);
    }

    private static Set<String> files(ModLayout.Layer layer) {
        Set<String> out = new TreeSet<>();
        for (ModLayout.Item item : layer.files) out.add(item.destination);
        return out;
    }

    private static ModLayout.Layer layer(ModLayout.Result r, String name) {
        for (ModLayout.Layer l : r.layers) if (l.name.equals(name)) return l;
        throw new AssertionError("no layer " + name + " in " + names(r));
    }

    private static String names(ModLayout.Result r) { List<String> n = new ArrayList<>(); for (ModLayout.Layer l : r.layers) n.add(l.name); return n.toString(); }

    /** A mod's (or HD movies') files are copied only when their sizes fit the free space, and no file may give more than its size. */
    private static void copyBudget(File base) throws Exception {
        File source = new File(base, "budget-source"), stage = new File(base, "budget-stage");
        file(source, "ten.bin", "0123456789"); check(stage.mkdirs(), "stage");
        String path = new File(source, "ten.bin").getPath();
        long[] done = Exalt.copyAll(new FolderSource(), Collections.singletonList(copy(path, -1, new File(stage, "unknown.bin"))), stage, null);
        check(done[0] == 10 && done[1] == 1 && new File(stage, "unknown.bin").length() == 10, "a size the source does not give is taken from its file");
        Object[][] refused = {{1L << 50, "free space"}, {5L, "grew"}, {20L, "cut short"}};
        for (Object[] bad : refused) {
            File out = new File(stage, "out-" + bad[0]);
            try {
                Exalt.copyAll(new FolderSource(), Collections.singletonList(copy(path, (Long) bad[0], out)), stage, null);
                throw new AssertionError("copy with size " + bad[0] + " was accepted");
            } catch (IOException expected) { check(expected.getMessage().contains((String) bad[1]), expected.getMessage()); }
            if ((Long) bad[0] > 20) check(!out.exists(), "nothing written when the space is short");
        }
    }
    /**
     * HD movies are refused at import unless the player can use their index safely. (Parsing movies.json is org.json's,
     * a stub on the host: these check the rules the parsed index must meet.)
     */
    private static void movieIndex(File base) throws Exception {
        File dir = new File(base, "movies"); check(dir.mkdirs(), "movies folder");
        Files.write(new File(dir, "MovieOP.thumbs").toPath(), new byte[5 * Exalt.MOVIE_THUMB]);
        Files.write(new File(dir, "MovieOP.h264").toPath(), new byte[100]);
        units(dir, 0 << 1 | 1, 40 << 1, 100 << 1);
        int[] canvas = {2048, 1024}, picture = {1600, 960};
        movies(dir, canvas, picture, null, movie("MovieOP", 5, 3));
        movies(dir, new int[]{512, 256}, new int[]{400, 240}, null, movie("MovieOP", 5, 0));
        Files.write(new File(dir, "B_s13_F.thumbs").toPath(), new byte[Exalt.MOVIE_THUMB]);
        movies(dir, canvas, picture, null, movie("MovieOP", 5, 3), movie("B_s13_F", 1, 1));

        movies(dir, canvas, new int[]{1600, 961}, "not a frame's size", movie("MovieOP", 5, 3));
        movies(dir, new int[]{512 * 9, 256 * 9}, new int[]{400 * 9, 240 * 9}, "not a frame's size", movie("MovieOP", 5, 3));
        movies(dir, canvas, picture, "no movies");
        for (String name : new String[]{"", "..", "../MovieOP", "a/b", "a\\b", "Movie.OP", "CON", "Movie OP"})
            movies(dir, canvas, picture, "is named", movie(name, 5, 3));
        movies(dir, canvas, picture, "listed twice", movie("MovieOP", 5, 3), movie("movieop", 5, 3));
        movies(dir, canvas, picture, ".thumbs is missing", movie("Movie01", 5, 3));
        movies(dir, canvas, picture, ".thumbs is missing or not", movie("MovieOP", 6, 3));
        movies(dir, canvas, picture, "frames", movie("MovieOP", 0, 0));
        movies(dir, canvas, picture, "more than its 3 pairs", movie("MovieOP", 5, 4));
        // all thumbnails are held in memory by the player: their total is bounded from the declared counts, files unread
        long half = Exalt.MOVIE_THUMBS_BYTES / Exalt.MOVIE_THUMB / 2 + 1;
        movies(dir, canvas, picture, "in all", movie("Movie01", half, 0), movie("Movie02", half, 0));
        // the review's crash: an index claiming a unit past the end of the video
        units(dir, 0 << 1 | 1, 40 << 1, 1000 << 1);
        movies(dir, canvas, picture, "not at the video's 100 bytes", movie("MovieOP", 5, 3));
        units(dir, 0 << 1, 40 << 1, 100 << 1);
        movies(dir, canvas, picture, "key frame", movie("MovieOP", 5, 3));
        units(dir, 0 << 1 | 1, 60 << 1, 40 << 1, 100 << 1);
        movies(dir, canvas, picture, "out of order", movie("MovieOP", 5, 3));
        units(dir, 100 << 1 | 1);
        movies(dir, canvas, picture, "words", movie("MovieOP", 5, 3));
        units(dir, 0 << 1 | 1, 1, 2, 3, 100 << 1);
        movies(dir, canvas, picture, "words", movie("MovieOP", 5, 3));
        check(new File(dir, "MovieOP.h264").delete(), "delete video");
        movies(dir, canvas, picture, "both", movie("MovieOP", 5, 3));

        // checked before anything is parsed
        try { Exalt.checkMovies(new File(base, "no-movies")); throw new AssertionError("a folder without movies.json was accepted"); }
        catch (IOException expected) { check(expected.getMessage().contains("missing"), expected.getMessage()); }
        try (java.io.RandomAccessFile index = new java.io.RandomAccessFile(new File(dir, "movies.json"), "rw")) { index.setLength(Exalt.MOVIE_INDEX_BYTES + 1); }
        try { Exalt.checkMovies(dir); throw new AssertionError("an oversized movies.json was accepted"); }
        catch (IOException expected) { check(expected.getMessage().contains("larger than"), expected.getMessage()); }
        Files.delete(new File(dir, "movies.json").toPath());
    }
    private static Exalt.MovieEntry movie(String name, long frames, int hdPairs) { return new Exalt.MovieEntry(name, frames, hdPairs); }
    private static void units(File dir, long... words) throws IOException {
        java.nio.ByteBuffer out = java.nio.ByteBuffer.allocate(words.length * Exalt.MOVIE_UNIT).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (long word : words) out.putLong(word);
        Files.write(new File(dir, "MovieOP.units").toPath(), out.array());
    }
    /** Checks the index; refusal null means it must pass, else the message must hold it. */
    private static void movies(File dir, int[] canvas, int[] picture, String refusal, Exalt.MovieEntry... movies) throws IOException {
        try { Exalt.checkMovies(dir, canvas, picture, Arrays.asList(movies)); }
        catch (IOException e) {
            if (refusal != null && e.getMessage().contains(refusal)) return;
            throw new AssertionError("expected " + (refusal == null ? "success" : refusal) + ": " + e.getMessage(), e);
        }
        if (refusal != null) throw new AssertionError("accepted, expected " + refusal);
    }
    private static Exalt.Copy copy(String path, long size, File to) {
        return new Exalt.Copy(new ImportPlan.Entry(path, new File(path).getName(), false, size), to);
    }

    public static void main(String[] args) throws Exception {
        File base = Files.createTempDirectory("modlayout").toFile();

        // the 3DSFE mod loader's SD layout, several games in one archive
        File qol = new File(base, "qol/mods");
        for (String id : new String[]{US, EU}) {
            file(qol, id + "/ips/b_fix.ips", "b"); file(qol, id + "/ips/a_fix.IPS", "a"); file(qol, id + "/ips/readme.txt", "x");
            file(qol, id + "/modpacks/voice select/romfs/sound/v.bcwav", "v");
            file(qol, id + "/modpacks/lvup/romfs/m/common/c.bin", "c");
        }
        ModLayout.Result r = detect(qol, US);
        check(r.layers.size() == 3, "layers: " + names(r));
        check(files(layer(r, "Pack")).equals(new TreeSet<>(Arrays.asList("ips/a_fix.IPS", "ips/b_fix.ips"))), "patches: " + files(layer(r, "Pack")));
        check(files(layer(r, "voice select")).equals(Collections.singleton("romfs/sound/v.bcwav")), "voice select");
        check(layer(r, "Pack").changesCode() && !layer(r, "lvup").changesCode(), "which layers change code");

        // a Luma folder with a code patch per region, as Unofficial Gay Awakening ships it
        File uga = new File(base, "UGA_full");
        file(uga, "romfs/m/E/a.bin", "a"); file(uga, "romfs/data/p.bin", "p");
        file(uga, "code patches/NA.ips", "na"); file(uga, "code patches/EU.ips", "eu"); file(uga, "code patches/JP.ips", "jp");
        file(uga, "Optional Files/Village Lad/romfs/x.bin", "x"); file(uga, "citra only/RelianceList.bin.lz", "r"); file(uga, "README.txt", "r");
        r = detect(uga, US);
        check(r.layers.size() == 1 && r.layers.get(0).name.equals("UGA_full"), "uga layers " + names(r));
        check(files(r.layers.get(0)).contains("code/code.ips") && files(r.layers.get(0)).contains("romfs/m/E/a.bin"), "uga files " + files(r.layers.get(0)));
        for (ModLayout.Item item : r.layers.get(0).files) if (item.destination.equals("code/code.ips")) check(item.source.name.equals("NA.ips"), "the US patch, not " + item.source.name);
        check(r.notes.toString().contains("Optional Files"), "optional files are reported: " + r.notes);
        // this game is the US one: its region's patch is chosen by name, and a game without one is told
        r = detect(uga, EU);
        for (ModLayout.Item item : r.layers.get(0).files) if (item.destination.equals("code/code.ips")) check(item.source.name.equals("EU.ips"), "the EU patch for the EU game");
        File naOnly = new File(base, "na_only");
        file(naOnly, "romfs/a.bin", "a"); file(naOnly, "code patches/NA.ips", "na");
        r = detect(naOnly, EU);
        check(!files(r.layers.get(0)).contains("code/code.ips") && r.notes.toString().contains("region"), "no patch for another region: " + r.notes);

        // Luma's own folder, the code patch in exefs, under luma/titles/<id>
        File luma = new File(base, "luma_pack");
        file(luma, "luma/titles/" + US + "/romfs/a.bin", "a"); file(luma, "luma/titles/" + US + "/exefs/code.ips", "c");
        file(luma, "luma/titles/" + EU + "/romfs/b.bin", "b");
        r = detect(luma, US);
        check(r.layers.size() == 1 && files(r.layers.get(0)).equals(new TreeSet<>(Arrays.asList("romfs/a.bin", "code/code.ips"))), "luma " + names(r));

        // only another game's mod is refused, saying so
        File other = new File(base, "other");
        file(other, EU + "/romfs/b.bin", "b");
        try { detect(other, US); throw new AssertionError("another game's mod was accepted"); }
        catch (IOException expected) { check(expected.getMessage().contains("other games"), expected.getMessage()); }

        // a texture pack is no mod
        File pack = new File(base, "pack");
        file(pack, "textures/a.png", "p");
        check(detect(pack, US) == null, "a texture pack is not a mod");

        copyBudget(base);
        movieIndex(base);
        System.out.println("ModLayoutCheck passed");
    }
}
