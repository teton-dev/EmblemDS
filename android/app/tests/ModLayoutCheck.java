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
        System.out.println("ModLayoutCheck passed");
    }
}
