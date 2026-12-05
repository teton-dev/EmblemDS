package io.github.zakuro.android;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/**
 * Host checks for importing straight from a ZIP (ZipSource) and for adding a texture pack to an installed one (PackMerge).
 * With ZIP paths as arguments, also inspects those real packs: each as a texture pack, then each against the ones before it.
 */
public final class ZipSourceCheck {
    private static final String TITLE = "000400000A0F8000";
    private static int checks;
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }
    private interface Attempt { void run() throws Exception; }
    private static void rejects(Attempt attempt, String needle, String label) throws Exception {
        try { attempt.run(); }
        catch (IOException expected) {
            check(needle == null || expected.getMessage().contains(needle), label + ": unexpected message " + expected.getMessage());
            return;
        }
        throw new AssertionError(label + " was accepted");
    }

    private static final class Spec { final String name; final byte[] data; final boolean stored; Spec(String n, byte[] d, boolean s) { name = n; data = d; stored = s; } }
    private static Path zip(Path dir, String file, Spec... specs) throws IOException {
        Path out = dir.resolve(file);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(out))) {
            for (Spec spec : specs) {
                ZipEntry entry = new ZipEntry(spec.name);
                if (spec.stored) {
                    CRC32 crc = new CRC32(); crc.update(spec.data);
                    entry.setMethod(ZipEntry.STORED); entry.setSize(spec.data.length); entry.setCompressedSize(spec.data.length); entry.setCrc(crc.getValue());
                }
                zip.putNextEntry(entry); zip.write(spec.data); zip.closeEntry();
            }
        }
        return out;
    }
    private static ZipSource open(Path zip, Path temp) throws IOException {
        return new ZipSource(FileChannel.open(zip, StandardOpenOption.READ), temp.toFile());
    }
    private static byte[] read(ZipSource source, String id) throws IOException {
        try (SeekableByteChannel channel = source.open(id)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(); ByteBuffer buffer = ByteBuffer.allocate(70000);
            int n; while ((n = channel.read(buffer)) > 0) { out.write(buffer.array(), 0, n); buffer.clear(); }
            check(out.size() == channel.size(), "read size matches channel size");
            // seeking back works on every kind of entry, as the PNG check needs
            channel.position(1); buffer.clear(); buffer.limit(1);
            if (channel.size() > 1) { channel.read(buffer); check(buffer.get(0) == out.toByteArray()[1], "seek back"); }
            return out.toByteArray();
        }
    }
    private static ImportPlan.Entry child(ImportPlan.Source source, String parent, String name) throws IOException {
        for (ImportPlan.Entry entry : source.children(parent)) if (entry.name.equals(name)) return entry;
        throw new AssertionError("missing " + name + " in " + parent);
    }
    private static String picture(String hash) { return "tex1_64x64_" + hash + "_13.png"; }

    public static void main(String[] args) throws Exception {
        if (args.length > 0) { realPacks(args); return; }
        Path dir = Files.createTempDirectory("zip-source-check"), temp = Files.createDirectory(dir.resolve("temp"));
        byte[] png = NativeFixture.png(), big = new byte[ZipSource.MEMORY_LIMIT + 12345];
        for (int i = 0; i < big.length; i += 4096) big[i] = (byte) i;

        // a pack as made on Windows (backslashes) inside a wrapper folder, with macOS leftovers
        Path pack = zip(dir, "pack.zip",
                new Spec("My Pack/", new byte[0], false),
                new Spec("My Pack\\UI\\" + picture("00000000000000AA"), png, false),
                new Spec("My Pack/UI/" + picture("00000000000000BB"), png, true),
                new Spec("My Pack/Big/large.bin", big, false),
                new Spec("My Pack/Readme.txt", "hi".getBytes(), false),
                new Spec("__MACOSX/My Pack/._Readme.txt", new byte[]{1}, false),
                new Spec("My Pack/.DS_Store", new byte[]{1}, false));
        try (ZipSource source = open(pack, temp)) {
            List<ImportPlan.Entry> top = source.children(ZipSource.ROOT);
            check(top.size() == 1 && top.get(0).directory && top.get(0).name.equals("My Pack"), "one wrapper folder, metadata left out: " + top.size());
            ImportPlan.Entry root = top.get(0), ui = child(source, root.id, "UI");
            check(source.children(root.id).size() == 3, "UI, Big, Readme.txt");
            check(source.children(ui.id).size() == 2, "both pictures under UI (backslash and slash)");
            check(Arrays.equals(read(source, child(source, ui.id, picture("00000000000000AA")).id), png), "deflated entry reads back");
            check(Arrays.equals(read(source, child(source, ui.id, picture("00000000000000BB")).id), png), "stored entry reads back");
            check(Arrays.equals(read(source, child(source, child(source, root.id, "Big").id, "large.bin").id), big), "large entry inflated through a file");
            String[] left = temp.toFile().list();
            check(left != null && left.length == 0, "temporary file removed after close");
            ImportPlan plan = ImportPlan.texturePack(source, root.id, TITLE);
            check(plan.files.size() == 2, "texture pack plan takes the two pictures: " + plan.files.size());
            for (ImportPlan.Item item : plan.files) check(item.destination.startsWith("data/mods/" + TITLE + "/textures/UI/tex1_64x64_"), item.destination);
            rejects(() -> source.open("f:99"), "Unknown", "missing entry");
            rejects(() -> source.open("d:My Pack/"), "Unknown", "folder opened as a file");
        }

        // a pack at the ZIP's top level, and a mod
        try (ZipSource source = open(zip(dir, "flat.zip", new Spec(picture("CC"), png, false), new Spec("romfs/a/b.bin", new byte[]{9}, false)), temp)) {
            check(source.children(ZipSource.ROOT).size() == 2, "flat ZIP top level");
            ImportPlan mod = ImportPlan.romfsMod(source, ZipSource.ROOT, "", TITLE);
            check(mod.files.size() == 1 && mod.files.get(0).destination.equals("data/mods/" + TITLE + "/romfs/a/b.bin"), "romfs mod from a ZIP");
        }

        // refused: escaping paths, damage, encryption-like flags, not a ZIP
        rejects(() -> open(zip(dir, "up.zip", new Spec("../evil.png", png, false)), temp).close(), "Unsafe path", "parent path");
        rejects(() -> open(zip(dir, "abs.zip", new Spec("/evil.png", png, false)), temp).close(), "Unsafe path", "absolute path");
        rejects(() -> open(zip(dir, "drive.zip", new Spec("C:/evil.png", png, false)), temp).close(), "Unsafe path", "drive path");
        // names Windows refuses: the pack could not be copied back to a PC
        rejects(() -> open(zip(dir, "con.zip", new Spec("pack/CON/a.png", png, false)), temp).close(), "reserved on Windows", "reserved folder name");
        rejects(() -> open(zip(dir, "aux.zip", new Spec("pack/AUX.txt", png, false)), temp).close(), "reserved on Windows", "reserved file name");
        try (ZipSource source = open(zip(dir, "console.zip", new Spec("pack/CONSOLE/com10.png", png, false)), temp)) {
            check(source.children(ZipSource.ROOT).size() == 1, "names that only start like a reserved one are kept");
        }
        Path text = dir.resolve("text.zip"); Files.write(text, "not a zip at all, just some words".getBytes());
        rejects(() -> open(text, temp).close(), "not a ZIP", "plain text");
        Path cut = dir.resolve("cut.zip"); byte[] whole = Files.readAllBytes(pack);
        Files.write(cut, Arrays.copyOf(whole, whole.length - 30));
        rejects(() -> open(cut, temp).close(), null, "truncated archive");
        // flip a byte of the deflated picture's data: the CRC check catches it
        Path bad = zip(dir, "crc.zip", new Spec("p/" + picture("DD"), png, true));
        byte[] bytes = Files.readAllBytes(bad); int at = indexOf(bytes, new byte[]{(byte) 137, 'P', 'N', 'G'});
        bytes[at + 40] ^= 1; Files.write(bad, bytes);
        try (ZipSource source = open(bad, temp)) {
            ImportPlan.Entry p = child(source, ZipSource.ROOT, "p");
            rejects(() -> ImportPlan.texturePack(source, p.id, TITLE), null, "damaged stored picture");
        }
        Path deflatedBad = zip(dir, "crc2.zip", new Spec("big.bin", big, false));
        bytes = Files.readAllBytes(deflatedBad); bytes[bytes.length / 2] ^= 0x55; Files.write(deflatedBad, bytes);
        try (ZipSource source = open(deflatedBad, temp)) {
            rejects(() -> read(source, "f:0"), "Damaged", "damaged deflated entry");
        }
        // encrypted flag set in the central directory
        Path locked = zip(dir, "locked.zip", new Spec("a.png", png, true));
        bytes = Files.readAllBytes(locked); int central = lastIndexOf(bytes, new byte[]{'P', 'K', 1, 2});
        bytes[central + 8] |= 1; Files.write(locked, bytes);
        rejects(() -> open(locked, temp).close(), "password", "encrypted entry");

        try { open(text, temp).close(); throw new AssertionError("plain text accepted"); }
        catch (ZipSource.NotZip expected) { checks++; }
        nestedZips(dir, temp, png);

        // ZIP64: more entries than a plain ZIP can count
        Spec[] many = new Spec[70000];
        for (int i = 0; i < many.length; i++) many[i] = new Spec("m/" + i + ".bin", new byte[]{(byte) i}, true);
        try (ZipSource source = open(zip(dir, "many.zip", many), temp)) {
            ImportPlan.Entry m = child(source, ZipSource.ROOT, "m");
            check(source.children(m.id).size() == 70000, "ZIP64 entry count");
            check(read(source, child(source, m.id, "69999.bin").id)[0] == (byte) 69999, "ZIP64 last entry");
        }

        hostileZips(dir, temp, png);

        // ---- PackMerge ----
        check(PackMerge.nameHash("tex1_256x128_00AB12CD34EF5678_13") == 0x00AB12CD34EF5678L, "hash");
        check(PackMerge.nameHash("tex1_256x128_00ab12cd34ef5678_13_mip0.png") == 0x00AB12CD34EF5678L, "hash, lower case, suffix");
        check(PackMerge.nameHash("tex1_8x8_1F_0anything") == 0x1F, "hash, anything after");
        check(PackMerge.nameHash("tex1_8x8_0x1F_0.png") == 0x1F, "hash with 0x");
        check(PackMerge.nameHash("tex1_8x8_FFFFFFFFFFFFFFFF_0.png") == -1L, "full 64-bit hash");
        check(PackMerge.nameHash("tex1_8x8_1F") == null, "no format");
        check(PackMerge.nameHash("tex1_8x8__0") == null, "no hash");
        check(PackMerge.nameHash("tex1_8_1F_0") == null, "no height");
        check(PackMerge.nameHash("tex1_8x8_10000000000000000_0") == null, "hash too long");
        check(PackMerge.key("A/B/" + picture("00000000000000AA")).equals(PackMerge.key("C/" + picture("aa").replace("_aa_", "_00AA_"))), "same hash, other folder clashes");
        check(PackMerge.key("pack.json").equals("p:pack.json") && !PackMerge.key("x/pack.json").equals("p:pack.json"), "other files by path");

        Path installed = Files.createDirectories(dir.resolve("installed"));
        Files.createDirectories(installed.resolve("Old/Deep"));
        Files.write(installed.resolve("Old/Deep/" + picture("00000000000000AA")), png);
        Files.write(installed.resolve("Old/" + picture("00000000000000EE")), png);
        Files.createDirectories(installed.resolve(PackMerge.LAYERS + "/Naga"));
        Files.write(installed.resolve(PackMerge.LAYERS + "/Naga/" + picture("00000000000000BB")), png);
        Map<String, List<String>> keys = PackMerge.installed(installed.toFile());
        check(keys.size() == 2, "layer pictures are not the pack's: " + keys.keySet());
        check(keys.containsKey(PackMerge.key(picture("AA").replace("_AA_", "_00000000000000AA_"))), "installed key");
        packAdd(Files.createDirectory(dir.resolve("add")));

        System.out.println("ZIP source and pack merge checks passed: " + checks + " checks.");
    }

    // ---- adding to an installed pack in place (PackMerge.add, recover) ----
    private static final String AA = picture("00000000000000AA");
    /** Process death right after a rename: nothing in PackMerge may catch it. */
    private static final class Crash extends Error { }
    /** Renames like the app, counting them; fails rename number failBefore once (the undo's renames work), or dies after number crashAfter. */
    private static final class Steps implements GameImport.Mover {
        int failBefore; final int crashAfter; int done;
        Steps(int failBefore, int crashAfter) { this.failBefore = failBefore; this.crashAfter = crashAfter; }
        public void move(File from, File to) throws IOException {
            if (done == failBefore) { failBefore = -1; throw new IOException("rename " + done + " failed"); }
            GameImport.MOVE.move(from, to);
            if (done++ == crashAfter) throw new Crash();
        }
    }
    /** One add's folders: the game's mods folder (pack in textures) and the stage, with the staged pack in it. */
    private static final class Case {
        final Path mods, pack, stage, staged; final List<String> removed;
        Case(Path base, boolean installed, boolean overwrite) throws IOException {
            mods = Files.createDirectories(base.resolve("mods")); pack = mods.resolve("textures");
            stage = base.resolve("stage"); staged = Files.createDirectories(stage.resolve("data/mods/" + TITLE + "/textures"));
            if (installed) {
                write(pack, "UI/" + AA, "old AA");
                write(pack, "Other/Deep/" + AA.replace("64x64", "32x32"), "old AA, second picture"); // one texture, two files
                write(pack, "UI/" + picture("00000000000000CC"), "old CC");
                write(pack, "pack.json", "old json");
                write(pack, PackMerge.LAYERS + "/Naga/" + picture("00000000000000BB"), "layer BB");
            }
            // the new pack spells UI in lower case, as a pack made elsewhere may
            if (overwrite || !installed) { write(staged, "ui/" + AA, "new AA"); write(staged, "pack.json", "new json"); }
            write(staged, "ui/" + picture("00000000000000DD"), "new DD");
            write(staged, "Fresh/Deeper/" + picture("00000000000000EE"), "new EE");
            removed = new ArrayList<>();
            if (installed && overwrite) {
                Map<String, List<String>> keys = PackMerge.installed(pack.toFile());
                for (String key : new String[]{PackMerge.key(AA), PackMerge.key("pack.json")}) removed.addAll(keys.get(key));
            }
        }
        void add(GameImport.Mover move, boolean[] uncertain) throws IOException {
            PackMerge.add(mods.toFile(), stage.toFile(), staged.toFile(), removed, move, uncertain);
        }
        boolean clean() {
            for (String name : new String[]{PackMerge.JOURNAL, PackMerge.DONE, PackMerge.JOURNAL + ".tmp"})
                if (Files.exists(mods.resolve(name))) return false;
            return true;
        }
    }
    private static void write(Path root, String path, String text) throws IOException {
        Path file = root.resolve(path); Files.createDirectories(file.getParent());
        Files.write(file, text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    /** A folder's files and folders by path (folders end in /), each file with its text. */
    private static Map<String, String> tree(Path root) throws IOException {
        Map<String, String> out = new TreeMap<>();
        if (!Files.exists(root)) return out;
        try (java.util.stream.Stream<Path> walk = Files.walk(root)) {
            for (Path path : (Iterable<Path>) walk::iterator) {
                if (path.equals(root)) continue;
                String name = root.relativize(path).toString().replace('\\', '/');
                out.put(Files.isDirectory(path) ? name + "/" : name, Files.isDirectory(path) ? "" : new String(Files.readAllBytes(path), java.nio.charset.StandardCharsets.UTF_8));
            }
        }
        return out;
    }
    private static Path fresh(Path dir, String name) throws IOException {
        Path base = dir.resolve(name);
        if (Files.exists(base)) GameImport.remove(base.toFile());
        return Files.createDirectories(base);
    }

    private static void packAdd(Path dir) throws Exception {
        // what Skip and Overwrite make: the result the old copy-and-merge gave on the same packs
        Map<String, String> skip = tree(new Case(fresh(dir, "expect"), true, false).pack);
        skip.put("UI/" + picture("00000000000000DD"), "new DD");
        skip.put("Fresh/", ""); skip.put("Fresh/Deeper/", ""); skip.put("Fresh/Deeper/" + picture("00000000000000EE"), "new EE");
        Map<String, String> overwrite = new TreeMap<>(skip);
        overwrite.put("UI/" + AA, "new AA"); overwrite.put("pack.json", "new json");
        // the second picture of the replaced texture goes, and with it the folders it emptied
        overwrite.remove("Other/"); overwrite.remove("Other/Deep/"); overwrite.remove("Other/Deep/" + AA.replace("64x64", "32x32"));

        for (boolean over : new boolean[]{false, true}) {
            String mode = over ? "overwrite" : "skip";
            Map<String, String> expected = over ? overwrite : skip;
            Case done = new Case(fresh(dir, "whole"), true, over); boolean[] uncertain = {false};
            Steps counted = new Steps(-1, -1);
            done.add(counted, uncertain);
            check(tree(done.pack).equals(expected), mode + ": pack after the add " + tree(done.pack));
            check(!Files.exists(done.stage) && done.clean() && !uncertain[0], mode + ": stage and journal gone");
            // journal in, each removed picture out (Overwrite: 3), each new entry in (Skip: UI/DD and Fresh; Overwrite: also
            // UI/AA and pack.json), journal to DONE. Nothing of the installed pack is copied or moved besides.
            int steps = counted.done;
            check(steps == (over ? 1 + 3 + 4 + 1 : 1 + 2 + 1), mode + ": renames " + steps);

            for (int step = 0; step < steps; step++) {
                final int n = step;
                // a rename fails: everything is put back at once
                Case failed = new Case(fresh(dir, "fail"), true, over);
                Map<String, String> before = tree(failed.pack), stagedBefore = tree(failed.staged);
                rejects(() -> failed.add(new Steps(n, -1), new boolean[1]), "rename " + n + " failed", mode + ": failing rename " + n);
                check(tree(failed.pack).equals(before) && tree(failed.staged).equals(stagedBefore) && failed.clean(), mode + ": failed rename " + n + " undone: " + tree(failed.pack) + " staged " + tree(failed.staged) + " vs " + stagedBefore);

                // the app dies after a rename: recovery undoes it, or finishes it once the journal is DONE
                Case died = new Case(fresh(dir, "crash"), true, over);
                try { died.add(new Steps(-1, n), new boolean[1]); throw new AssertionError("no crash at " + n); } catch (Crash expectedCrash) { }
                PackMerge.recover(died.mods.toFile(), died.stage.getParent().toFile(), GameImport.MOVE);
                Map<String, String> after = tree(died.pack);
                check(after.equals(n == steps - 1 ? expected : before), mode + ": recovered after rename " + n + ": " + after);
                check(!Files.exists(died.stage) && died.clean(), mode + ": recovery after rename " + n + " cleans up");
                PackMerge.recover(died.mods.toFile(), died.stage.getParent().toFile(), GameImport.MOVE);
                check(tree(died.pack).equals(after), mode + ": recovering twice changes nothing");

                // ... and dies again while recovering: the next recovery still ends in the same state
                for (int m = 0; ; m++) {
                    Case twice = new Case(fresh(dir, "twice"), true, over);
                    try { twice.add(new Steps(-1, n), new boolean[1]); } catch (Crash expectedCrash) { }
                    try { PackMerge.recover(twice.mods.toFile(), twice.stage.getParent().toFile(), new Steps(-1, m)); }
                    catch (Crash again) {
                        PackMerge.recover(twice.mods.toFile(), twice.stage.getParent().toFile(), GameImport.MOVE);
                        check(tree(twice.pack).equals(after) && twice.clean(), mode + ": died in recovery step " + m + " after rename " + n);
                        continue;
                    }
                    break; // recovery made fewer than m renames
                }
            }
        }

        // no pack yet: the staged pack is moved in whole (one rename besides the journal's)
        Case first = new Case(fresh(dir, "first"), false, false); Steps counted = new Steps(-1, -1);
        Map<String, String> staged = tree(first.staged);
        first.add(counted, new boolean[1]);
        check(tree(first.pack).equals(staged) && counted.done == 3 && first.clean(), "first pack moved in whole");

        // the pack changed after it was inspected (a picture Skip should have left out is now in the way): nothing changes
        Case changed = new Case(fresh(dir, "changed"), true, false);
        write(changed.staged, "UI/" + picture("00000000000000CC"), "clash not seen");
        Map<String, String> before = tree(changed.pack);
        rejects(() -> changed.add(GameImport.MOVE, new boolean[1]), "changed while importing", "staged picture over an installed one");
        check(tree(changed.pack).equals(before) && changed.clean(), "changed pack left as it was");

        // a damaged journal is refused, not followed
        Case damaged = new Case(fresh(dir, "damaged"), true, false);
        Files.write(damaged.mods.resolve(PackMerge.JOURNAL), new byte[]{0x5A, 0x50, 0x41});
        rejects(() -> PackMerge.recover(damaged.mods.toFile(), damaged.stage.getParent().toFile(), GameImport.MOVE), "damaged", "truncated journal");
        rejects(() -> damaged.add(GameImport.MOVE, new boolean[1]), "could not be undone", "add over a journal left behind");
        try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(damaged.mods.resolve(PackMerge.JOURNAL)))) {
            out.writeInt(0x5A504131); out.writeUTF(damaged.stage.toAbsolutePath().toString()); out.writeUTF("data");
            out.writeInt(1); out.writeUTF("../../outside.png"); out.writeInt(0);
        }
        rejects(() -> PackMerge.recover(damaged.mods.toFile(), damaged.stage.getParent().toFile(), GameImport.MOVE), "Bad path", "journal path out of the pack");
        // recovery deletes the stage a journal names: one outside the stages folder (the saves, the game) is refused
        Path elsewhere = Files.createDirectories(dir.resolve("not-a-stage"));
        write(elsewhere, "keep.txt", "keep");
        try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(damaged.mods.resolve(PackMerge.JOURNAL)))) {
            out.writeInt(0x5A504131); out.writeUTF(elsewhere.toAbsolutePath().toString()); out.writeUTF("data");
            out.writeInt(0); out.writeInt(0);
        }
        rejects(() -> PackMerge.recover(damaged.mods.toFile(), damaged.stage.getParent().toFile(), GameImport.MOVE), "Bad stage path", "journal stage outside the stages folder");
        check(Files.exists(elsewhere.resolve("keep.txt")), "a stage outside the stages folder is not deleted");
        // Remove texture pack's way out: the record is dropped, so the next add is not refused over it
        PackMerge.forget(damaged.mods.toFile());
        check(!Files.exists(damaged.mods.resolve(PackMerge.JOURNAL)) && damaged.clean(), "forget drops the record");
        check(tree(damaged.pack).equals(before), "damaged journal changed nothing");
    }

    /** ZIPs made to exhaust memory or storage: each is refused before it can, with nothing left in the temporary folder. */
    private static void hostileZips(Path dir, Path temp, byte[] png) throws Exception {
        // a central directory declared 1.5 GiB long is read an entry at a time, not allocated
        HugeDirectory huge = new HugeDirectory(3L << 29);
        rejects(() -> new ZipSource(huge, temp.toFile()).close(), "damaged", "huge declared directory");
        check(huge.read < 1 << 20, "huge directory read in full: " + huge.read + " bytes");

        // deep paths are refused before their folders are made (one recursion per level): at most ImportPlan.MAX_DEPTH folders
        try (ZipSource source = open(zip(dir, "deep.zip", new Spec(nested("d", ImportPlan.MAX_DEPTH) + "f.png", png, false)), temp)) {
            check(source.children(ZipSource.ROOT).size() == 1, "MAX_DEPTH folders deep is allowed");
        }
        rejects(() -> open(zip(dir, "deeper.zip", new Spec(nested("d", ImportPlan.MAX_DEPTH + 1) + "f.png", png, false)), temp).close(), "nest more than", "too deep");
        rejects(() -> open(zip(dir, "deepest.zip", new Spec(nested("d", 2000) + "f.png", png, false)), temp).close(), "nest more than", "2000 folders deep");
        rejects(() -> open(zip(dir, "long.zip", new Spec(nested(String.join("", Collections.nCopies(250, "n")), 20) + "f.png", png, false)), temp).close(), "longer than", "path past 4096 bytes");
        // every file in its own deep folders: the kept paths are bounded in total, not just per entry
        String part = String.join("", Collections.nCopies(60, "p"));
        Spec[] wide = new Spec[140];
        for (int i = 0; i < wide.length; i++) wide[i] = new Spec("t" + i + "/" + nested(part, ImportPlan.MAX_DEPTH - 1) + "f.bin", new byte[]{1}, true);
        rejects(() -> open(zip(dir, "wide.zip", wide), temp).close(), "too long in total", "paths too long in total");

        // an entry declared far larger than the free space is refused before it is inflated into the cache
        try (ZipSource source = open(crafted(dir, "bomb.zip", "big.bin", new byte[100], 1L << 50), temp)) {
            rejects(() -> read(source, "f:0"), "free space", "entry larger than the free space");
        }
        // one that inflates past its declared size stops there
        try (ZipSource source = open(crafted(dir, "liar.zip", "big.bin", new byte[2 * ZipSource.MEMORY_LIMIT], ZipSource.MEMORY_LIMIT + 1L), temp)) {
            rejects(() -> read(source, "f:0"), "Damaged", "entry inflating past its declared size");
        }
        String[] left = temp.toFile().list();
        check(left != null && left.length == 0, "nothing left in the temporary folder");
    }
    private static String nested(String name, int folders) { return String.join("", Collections.nCopies(folders, name + "/")); }

    /** A ZIP of one deflated entry whose central directory gives it size, through a ZIP64 extra field past 32 bits. */
    private static Path crafted(Path dir, String file, String name, byte[] data, long size) throws IOException {
        Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
        deflater.setInput(data); deflater.finish();
        ByteArrayOutputStream packed = new ByteArrayOutputStream(); byte[] chunk = new byte[65536];
        while (!deflater.finished()) packed.write(chunk, 0, deflater.deflate(chunk));
        deflater.end();
        byte[] compressed = packed.toByteArray(), path = name.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        CRC32 crc = new CRC32(); crc.update(data);
        boolean big = size >= 0xFFFFFFFFL;
        ByteBuffer out = ByteBuffer.allocate(30 + 46 + 2 * path.length + compressed.length + 12 + 22).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        out.putInt(0x04034b50).putShort((short) 20).putShort((short) 0).putShort((short) 8).putInt(0).putInt((int) crc.getValue())
                .putInt(compressed.length).putInt(big ? -1 : (int) size).putShort((short) path.length).putShort((short) 0).put(path).put(compressed);
        int central = out.position();
        out.putInt(0x02014b50).putShort((short) 45).putShort((short) 45).putShort((short) 0).putShort((short) 8).putInt(0).putInt((int) crc.getValue())
                .putInt(compressed.length).putInt(big ? -1 : (int) size).putShort((short) path.length).putShort((short) (big ? 12 : 0))
                .putShort((short) 0).putShort((short) 0).putShort((short) 0).putInt(0).putInt(0).put(path);
        if (big) out.putShort((short) 1).putShort((short) 8).putLong(size);
        int directory = out.position() - central;
        out.putInt(0x06054b50).putShort((short) 0).putShort((short) 0).putShort((short) 1).putShort((short) 1).putInt(directory).putInt(central).putShort((short) 0);
        Path zip = dir.resolve(file);
        Files.write(zip, Arrays.copyOf(out.array(), out.position()));
        return zip;
    }

    /** A ZIP that is all central directory, directorySize bytes of zeros, generated as read; counts the bytes read. */
    private static final class HugeDirectory extends FileChannel {
        final long directorySize; long read;
        final byte[] end = new byte[22];
        HugeDirectory(long directorySize) {
            this.directorySize = directorySize;
            ByteBuffer.wrap(end).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(0x06054b50).putShort((short) 0).putShort((short) 0)
                    .putShort((short) 1).putShort((short) 1).putInt((int) directorySize).putInt(0).putShort((short) 0);
        }
        @Override public long size() { return directorySize + end.length; }
        @Override public int read(ByteBuffer target, long at) {
            if (at >= size()) return -1;
            int n = (int) Math.min(target.remaining(), size() - at);
            for (int i = 0; i < n; i++) target.put(at + i >= directorySize ? end[(int) (at + i - directorySize)] : 0);
            read += n;
            return n;
        }
        @Override public int read(ByteBuffer target) { throw new UnsupportedOperationException(); }
        @Override public long read(ByteBuffer[] targets, int offset, int length) { throw new UnsupportedOperationException(); }
        @Override public int write(ByteBuffer source) { throw new UnsupportedOperationException(); }
        @Override public long write(ByteBuffer[] sources, int offset, int length) { throw new UnsupportedOperationException(); }
        @Override public int write(ByteBuffer source, long at) { throw new UnsupportedOperationException(); }
        @Override public long position() { return 0; }
        @Override public FileChannel position(long at) { throw new UnsupportedOperationException(); }
        @Override public FileChannel truncate(long size) { throw new UnsupportedOperationException(); }
        @Override public void force(boolean metadata) { }
        @Override public long transferTo(long at, long count, java.nio.channels.WritableByteChannel target) { throw new UnsupportedOperationException(); }
        @Override public long transferFrom(java.nio.channels.ReadableByteChannel source, long at, long count) { throw new UnsupportedOperationException(); }
        @Override public java.nio.MappedByteBuffer map(MapMode mode, long at, long size) { throw new UnsupportedOperationException(); }
        @Override public java.nio.channels.FileLock lock(long at, long size, boolean shared) { throw new UnsupportedOperationException(); }
        @Override public java.nio.channels.FileLock tryLock(long at, long size, boolean shared) { throw new UnsupportedOperationException(); }
        @Override protected void implCloseChannel() { }
    }

    private static int indexOf(byte[] in, byte[] what) {
        outer: for (int i = 0; i + what.length <= in.length; i++) { for (int j = 0; j < what.length; j++) if (in[i + j] != what[j]) continue outer; return i; }
        throw new AssertionError("pattern not found");
    }
    private static int lastIndexOf(byte[] in, byte[] what) {
        outer: for (int i = in.length - what.length; i >= 0; i--) { for (int j = 0; j < what.length; j++) if (in[i + j] != what[j]) continue outer; return i; }
        throw new AssertionError("pattern not found");
    }

    /** Reads a whole channel. */
    private static byte[] all(SeekableByteChannel channel) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(); ByteBuffer buffer = ByteBuffer.allocate(70000);
        int n; while ((n = channel.read(buffer)) > 0) { out.write(buffer.array(), 0, n); buffer.clear(); }
        return out.toByteArray();
    }
    private static Set<String> destinations(ImportPlan plan) {
        Set<String> out = new TreeSet<>();
        for (ImportPlan.Item item : plan.files) out.add(item.destination.substring(("data/mods/" + TITLE + "/textures/").length()));
        return out;
    }

    /** Texture packs shared as ZIPs of ZIPs (Fates' combined HD pack), read through NestedZipSource as ExaltDS does. */
    private static void nestedZips(Path dir, Path temp, byte[] png) throws Exception {
        byte[] ui = Files.readAllBytes(zip(dir, "UI.zip", new Spec("UI/", new byte[0], false),
                new Spec("UI/" + picture("00000000000000A1"), png, false), new Spec("UI/" + picture("00000000000000A2"), png, false)));
        byte[] fonts = Files.readAllBytes(zip(dir, "Fonts.zip", new Spec(picture("00000000000000F1"), png, false)));
        // as Google Drive splits it: a folder holding the inner ZIPs (one deflated, one stored), a loose picture, a README
        Path outer = zip(dir, "outer.zip", new Spec("0004000000179800/UI.zip", ui, false), new Spec("0004000000179800/Fonts.zip", fonts, true),
                new Spec("0004000000179800/ALT-" + picture("00000000000000A1"), png, false), new Spec("0004000000179800/README.txt", "read".getBytes(), false));
        try (ZipSource source = open(outer, temp)) {
            ImportPlan.Entry root = source.children(ZipSource.ROOT).get(0);
            check(Arrays.equals(all(source.openFile(child(source, root.id, "UI.zip").id)), ui), "deflated entry unpacked to a file of its own");
            check(Arrays.equals(all(source.openFile(child(source, root.id, "Fonts.zip").id)), fonts), "stored entry copied to a file of its own");
            check(ModLayout.detect(source, root, "pack", TITLE) == null, "a folder of ZIPs is not a mod");
            check(ImportPlan.texturePack(source, root.id, TITLE).files.size() == 1, "without opening the inner ZIPs only the loose picture is found (the old silent part-import)");
            try (NestedZipSource nested = new NestedZipSource(source, temp.toFile())) {
                ImportPlan.Entry wrapped = NestedZipSource.wrap(root);
                List<String> names = new ArrayList<>();
                for (ImportPlan.Entry entry : nested.children(wrapped.id)) names.add(entry.name + (entry.directory ? "/" : ""));
                Collections.sort(names);
                check(names.equals(Arrays.asList("ALT-" + picture("00000000000000A1"), "Fonts/", "README.txt", "UI/")), "inner ZIPs read as folders: " + names);
                ImportPlan plan = ImportPlan.texturePack(nested, wrapped.id, TITLE);
                check(destinations(plan).equals(new TreeSet<>(Arrays.asList("ALT-" + picture("00000000000000A1"), "Fonts/" + picture("00000000000000F1"),
                        "UI/" + picture("00000000000000A1"), "UI/" + picture("00000000000000A2")))), "every inner ZIP's pictures, a ZIP's own folder not doubled: " + destinations(plan));
                for (ImportPlan.Item item : plan.files) try (SeekableByteChannel in = nested.open(item.source.id)) { item.checkHeader(in); in.position(0); check(Arrays.equals(all(in), png), "picture reads back: " + item.destination); }
                rejects(() -> nested.open("i9:f:0"), "Unknown", "unopened inner ZIP");
                rejects(() -> nested.children("x"), "Unknown", "bad id");
            }
            String[] left = temp.toFile().list();
            check(left != null && left.length == 0, "unpacked inner ZIPs removed after close: " + Arrays.toString(left));
        }

        // a folder (the outer ZIP extracted): one inner ZIP extracted beside itself is read once, from the folder
        Path folder = Files.createDirectories(dir.resolve("extracted/0004000000179800"));
        Files.write(folder.resolve("UI.zip"), ui); Files.write(folder.resolve("Fonts.zip"), fonts);
        Files.createDirectories(folder.resolve("ui")); Files.write(folder.resolve("ui/" + picture("00000000000000A1")), png);
        try (NestedZipSource nested = new NestedZipSource(new FolderSource(), temp.toFile())) {
            ImportPlan plan = ImportPlan.texturePack(nested, NestedZipSource.wrap(new ImportPlan.Entry(folder.toString(), "0004000000179800", true, -1)).id, TITLE);
            check(destinations(plan).equals(new TreeSet<>(Arrays.asList("Fonts/" + picture("00000000000000F1"), "ui/" + picture("00000000000000A1")))),
                    "UI.zip beside its extracted folder skipped: " + destinations(plan));
        }

        // refused by name rather than left out
        Path inner7z = zip(dir, "with7z.zip", new Spec("p/" + picture("01"), png, false), new Spec("p/Extra.7z", new byte[]{'7', 'z'}, false));
        try (ZipSource source = open(inner7z, temp); NestedZipSource nested = new NestedZipSource(source, temp.toFile())) {
            rejects(() -> ImportPlan.texturePack(nested, NestedZipSource.wrap(child(source, ZipSource.ROOT, "p")).id, TITLE), "Extra.7z", "a 7z inside the pack");
        }
        // ZIPs of ZIPs of ZIPs (a folder of Drive ZIPs) open; one level more is refused
        byte[] l3 = Files.readAllBytes(zip(dir, "L3.zip", new Spec(picture("00000000000000C3"), png, false)));
        byte[] l2 = Files.readAllBytes(zip(dir, "L2.zip", new Spec("L3.zip", l3, false)));
        byte[] l1 = Files.readAllBytes(zip(dir, "L1.zip", new Spec("L2.zip", l2, true)));
        try (ZipSource source = open(zip(dir, "deep-ok.zip", new Spec("p/L1.zip", l1, false)), temp); NestedZipSource nested = new NestedZipSource(source, temp.toFile())) {
            ImportPlan plan = ImportPlan.texturePack(nested, NestedZipSource.wrap(child(source, ZipSource.ROOT, "p")).id, TITLE);
            check(destinations(plan).equals(Collections.singleton("L1/L2/L3/" + picture("00000000000000C3"))), "three ZIPs deep: " + destinations(plan));
        }
        byte[] l0 = Files.readAllBytes(zip(dir, "L0.zip", new Spec("L1.zip", l1, false)));
        try (ZipSource source = open(zip(dir, "deep-outer.zip", new Spec("p/L0.zip", l0, false)), temp); NestedZipSource nested = new NestedZipSource(source, temp.toFile())) {
            rejects(() -> ImportPlan.texturePack(nested, NestedZipSource.wrap(child(source, ZipSource.ROOT, "p")).id, TITLE), "nested more than", "four ZIPs deep");
        }
        // the Drive ZIPs kept beside the folder extracted from them: each picture once
        Path beside = Files.createDirectories(dir.resolve("beside"));
        Files.copy(outer, beside.resolve("outer.zip"));
        Path extractedUi = Files.createDirectories(beside.resolve("0004000000179800/UI"));
        Files.write(extractedUi.resolve(picture("00000000000000A1")), png); Files.write(extractedUi.resolve(picture("00000000000000A2")), png);
        try (NestedZipSource nested = new NestedZipSource(new FolderSource(), temp.toFile())) {
            ImportPlan plan = ImportPlan.texturePack(nested, NestedZipSource.wrap(new ImportPlan.Entry(beside.toString(), "beside", true, -1)).id, TITLE);
            int uiPictures = 0; for (String path : destinations(plan)) if (path.contains("/UI/")) uiPictures++;
            check(uiPictures == 2 && plan.files.size() == 4, "UI pictures once, plus Fonts and ALT: " + destinations(plan));
        }
        try (ZipSource source = open(zip(dir, "fake-outer.zip", new Spec("p/Fake.zip", "not a zip".getBytes(), false)), temp); NestedZipSource nested = new NestedZipSource(source, temp.toFile())) {
            rejects(() -> ImportPlan.texturePack(nested, NestedZipSource.wrap(child(source, ZipSource.ROOT, "p")).id, TITLE), "“Fake.zip” in the pack", "an inner ZIP that isn't one");
        }
        String[] left = temp.toFile().list();
        check(left != null && left.length == 0, "nothing left unpacked after refusals: " + Arrays.toString(left));
    }
    /**
     * Each real pack (a ZIP or a folder) as ExaltDS's sidebar reads it, one pick after another: the archive's single
     * folder as the root, not a mod, then a texture pack with its inner ZIPs; its pictures, and how many clash with the
     * picks before it.
     */
    private static void realPacks(String[] picks) throws Exception {
        Path temp = Files.createTempDirectory("zip-source-real");
        Map<String, String> seen = new HashMap<>(); // key -> pack it came from
        int total = 0, unnamed = 0;
        for (String file : picks) {
            long started = System.nanoTime();
            Path path = Paths.get(file);
            ZipSource zip = Files.isDirectory(path) ? null : open(path, temp);
            ImportPlan.Source source = zip != null ? zip : new FolderSource();
            try (NestedZipSource nested = new NestedZipSource(source, temp.toFile())) {
                ImportPlan.Entry root = new ImportPlan.Entry(zip != null ? ZipSource.ROOT : path.toString(), path.getFileName().toString(), true, -1);
                if (zip != null) { List<ImportPlan.Entry> top = zip.children(ZipSource.ROOT); if (top.size() == 1 && top.get(0).directory) root = top.get(0); }
                check(ModLayout.detect(source, root, "pack", TITLE) == null, file + " read as a mod");
                ImportPlan plan = ImportPlan.texturePack(nested, NestedZipSource.wrap(root).id, TITLE);
                int clashes = 0; Map<String, Integer> from = new TreeMap<>();
                for (String path2 : destinations(plan)) {
                    String key = PackMerge.key(path2), before = seen.get(key);
                    if (!key.startsWith("h:")) unnamed++;
                    if (before != null && !before.equals(file)) { clashes++; from.merge(Paths.get(before).getFileName().toString(), 1, Integer::sum); }
                }
                for (String path2 : destinations(plan)) seen.putIfAbsent(PackMerge.key(path2), file);
                // copy every file out through the source, as the import does, and check each PNG again
                long bytes = 0; ByteBuffer buffer = ByteBuffer.allocate(65536);
                for (ImportPlan.Item item : plan.files) {
                    try (SeekableByteChannel in = nested.open(item.source.id)) {
                        item.checkHeader(in); ImportPlan.png(in, item.source.name); in.position(0);
                        int n; while ((n = in.read(buffer)) > 0) { bytes += n; buffer.clear(); }
                    }
                }
                total += plan.files.size();
                System.out.printf(Locale.ROOT, "%s: %d files (%.1f MB) read and checked in %.1f s; %d clash with earlier picks %s%n",
                        path.getFileName(), plan.files.size(), bytes / 1048576.0, (System.nanoTime() - started) / 1e9, clashes, from);
            } finally { if (zip != null) zip.close(); }
        }
        int hashed = 0; for (String key : seen.keySet()) if (key.startsWith("h:")) hashed++;
        System.out.println("All picks: " + total + " files, " + seen.size() + " distinct keys, " + hashed + " textures by hash, " + unnamed + " files not named tex1_ (not loaded).");
        String[] left = temp.toFile().list();
        check(left != null && left.length == 0, "temporary files left: " + Arrays.toString(left));
    }
}
