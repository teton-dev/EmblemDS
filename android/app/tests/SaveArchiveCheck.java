package io.github.zakuro.android;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

public final class SaveArchiveCheck {
    private static final String TITLE = "000400000012ABCD";
    private static int checks;
    private interface Action { void run() throws Exception; }
    private static void require(boolean value) { checks++; if (!value) throw new AssertionError("Check " + checks); }
    private static void fails(Action action) throws Exception {
        try { action.run(); } catch (IOException expected) { checks++; return; }
        throw new AssertionError("Expected IOException");
    }
    private static byte[] text(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    private static byte[] archive(String title, String... names) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("save-manifest.txt"));
            zip.write(text("zakuro-save-archive=1\ntitle=" + title + "\n")); zip.closeEntry();
            for (String name : names) {
                ZipEntry entry = new ZipEntry(name);
                byte[] data = name.endsWith("/") ? new byte[0] : text("new save");
                CRC32 crc = new CRC32(); crc.update(data);
                entry.setMethod(ZipEntry.STORED); entry.setSize(data.length); entry.setCrc(crc.getValue());
                zip.putNextEntry(entry); zip.write(data); zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
    // Name/data pairs as real tools write them; null data = manifest.
    private static byte[] raw(String... pairs) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (int i = 0; i < pairs.length; i += 2) {
                zip.putNextEntry(new ZipEntry(pairs[i]));
                zip.write(text(pairs[i + 1] == null ? "zakuro-save-archive=1\ntitle=" + TITLE + "\n" : pairs[i + 1]));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
    private static String read(Path path) throws IOException { return new String(Files.readAllBytes(path), StandardCharsets.UTF_8); }
    private static void restore(File root, byte[] bytes) throws IOException {
        SaveArchive.restoreZip(root, TITLE, new ByteArrayInputStream(bytes));
    }
    private static void replace(byte[] bytes, String before, String after) {
        byte[] a = text(before), b = text(after);
        require(a.length == b.length);
        for (int i = 0; i <= bytes.length - a.length; i++) {
            boolean match = true;
            for (int j = 0; j < a.length; j++) if (bytes[i + j] != a[j]) match = false;
            if (match) { System.arraycopy(b, 0, bytes, i, b.length); i += b.length - 1; }
        }
    }
    private static Map<String, String> snapshot(Path path) throws IOException {
        Map<String, String> result = new TreeMap<>();
        if (!Files.exists(path)) return result;
        try (java.util.stream.Stream<Path> walk = Files.walk(path)) {
            for (Path p : (Iterable<Path>)walk::iterator)
                result.put(path.relativize(p).toString(), Files.isDirectory(p) ? "dir" : Base64.getEncoder().encodeToString(Files.readAllBytes(p)));
        }
        return result;
    }
    private static void delete(Path path) throws IOException {
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            try (DirectoryStream<Path> children = Files.newDirectoryStream(path)) {
                for (Path child : children) delete(child);
            }
        }
        Files.deleteIfExists(path);
    }
    public static void main(String[] args) throws Exception {
        if (args.length == 1) {
            fails(() -> { try (SaveArchive.Guard ignored = SaveArchive.lock(new File(args[0]), TITLE)) { } });
            return;
        }
        Path temp = Files.createTempDirectory("save-archive-check-").toRealPath();
        try { run(temp); } finally { delete(temp); }
        System.out.println("SaveArchive: " + checks + " checks passed");
    }
    private static void run(Path root) throws Exception {
        File files = root.toFile();
        fails(() -> SaveArchive.lock(files, "../../invalid"));
        fails(() -> SaveArchive.lock(files, TITLE.toLowerCase(Locale.ROOT)));
        Path parent = root.resolve("savedata/" + TITLE), user = parent.resolve("user"), previous = parent.resolve("user.previous");
        try (SaveArchive.Guard guard = SaveArchive.lock(files, TITLE)) {
            fails(() -> SaveArchive.lock(files, TITLE));
            String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
            Process process = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                    SaveArchiveCheck.class.getName(), root.toString()).inheritIO().start();
            require(process.waitFor() == 0);
            fails(() -> SaveArchive.exportZip(files, TITLE, new ByteArrayOutputStream()));
            Files.createDirectories(user.resolve("empty/nested"));
            Files.write(user.resolve("zero"), new byte[0]);
            fails(() -> SaveArchive.exportZip(files, TITLE, new ByteArrayOutputStream()));
            Files.write(user.resolve("slot.bin"), text("original save"));
            Map<String, String> original = snapshot(user);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            SaveArchive.exportZip(files, TITLE, output);
            byte[] exported = output.toByteArray();
            restore(files, archive(TITLE, "user/new.bin"));
            require(snapshot(previous).equals(original));
            require(Files.readAllBytes(user.resolve("new.bin")).length > 0);
            restore(files, exported);
            require(snapshot(user).equals(original));
            require(Files.exists(previous.resolve("new.bin")));
            // Real re-zips: wrapper folder, Windows backslashes, macOS metadata.
            restore(files, raw("x/", "", "x/save-manifest.txt", null, "x/user/savedata/main", "wrapped"));
            require(read(user.resolve("savedata/main")).equals("wrapped"));
            restore(files, raw("user\\savedata\\", "", "save-manifest.txt", null, "user\\savedata\\main", "backslash"));
            require(read(user.resolve("savedata/main")).equals("backslash"));
            restore(files, raw("save-manifest.txt", null, "user/main", "mac", "__MACOSX/._user", "x", "user/.DS_Store", "x"));
            require(read(user.resolve("main")).equals("mac") && !Files.exists(user.resolve(".DS_Store")));
            restore(files, raw("save-manifest.txt", "zakuro-save-archive=1\r\ntitle=" + TITLE + "\r\n", "user/main", "crlf"));
            require(read(user.resolve("main")).equals("crlf"));
            restore(files, exported);
            restore(files, exported);
            require(snapshot(user).equals(original) && snapshot(previous).equals(original));

            List<byte[]> invalid = new ArrayList<>();
            invalid.add(archive("000400000012ABCE", "user/new.bin"));
            invalid.add(archive(TITLE, "user/../escape"));
            invalid.add(archive(TITLE, "/user/absolute"));
            invalid.add(archive(TITLE, "user\\..\\escape"));
            invalid.add(raw("w/save-manifest.txt", null, "other/user/new.bin", "outside wrapper"));
            invalid.add(archive(TITLE, "user/C:drive"));
            invalid.add(archive(TITLE, "user/empty/"));
            invalid.add(archive(TITLE, "user/a", "user/a/child"));
            invalid.add(archive(TITLE, "user/A", "user/a"));
            invalid.add(archive(TITLE, "user/" + String.join("/", Collections.nCopies(33, "d")) + "/file"));
            byte[] duplicate = archive(TITLE, "user/one", "user/two"); replace(duplicate, "user/two", "user/one"); invalid.add(duplicate);
            byte[] corrupt = archive(TITLE, "user/new.bin"); replace(corrupt, "new save", "bad save"); invalid.add(corrupt);
            byte[] symlink = archive(TITLE, "user/link");
            for (int i = 0; i < symlink.length - 46; i++) {
                if (symlink[i] == 0x50 && symlink[i+1] == 0x4b && symlink[i+2] == 1 && symlink[i+3] == 2) {
                    symlink[i+40] = (byte)0xff; symlink[i+41] = (byte)0xa1; // Unix mode 0120777, high half of external attributes.
                }
            }
            invalid.add(symlink);
            for (int length : new int[]{0, 10, exported.length / 2, exported.length - 1, exported.length - 22})
                invalid.add(Arrays.copyOf(exported, length));
            Map<String, String> before = snapshot(user), backup = snapshot(previous);
            for (int i = 0; i < invalid.size(); i++) {
                byte[] bad = invalid.get(i);
                try { fails(() -> restore(files, bad)); }
                catch (AssertionError e) { throw new AssertionError("Invalid archive " + i + " was accepted", e); }
                require(snapshot(user).equals(before)); require(snapshot(previous).equals(backup));
            }
            fails(() -> SaveArchive.restoreZip(files, TITLE, new InputStream() {
                public int read() throws IOException { throw new IOException("Injected read failure"); }
            }));
            require(snapshot(user).equals(before)); require(snapshot(previous).equals(backup));

            // Crash after old -> previous: recovery restores the original, leaving staged data alone.
            delete(previous); Files.move(user, previous);
            Path abandoned = Files.createDirectories(parent.resolve("save-stage-abandoned/user"));
            Files.write(abandoned.resolve("candidate"), text("uncommitted"));
            fails(() -> restore(files, corrupt));
            require(!Files.exists(user)); require(snapshot(previous).equals(before));
            SaveArchive.recover(files, TITLE);
            require(snapshot(user).equals(before)); require(Files.exists(abandoned.resolve("candidate")));
            SaveArchive.recover(files, TITLE); require(snapshot(user).equals(before));
            restore(files, exported);
            SaveArchive.recover(files, TITLE);
            require(snapshot(user).equals(before)); require(snapshot(previous).equals(before));

            // A blocked backup path must fail without touching the live save.
            delete(previous); Files.write(previous, text("do not remove"));
            fails(() -> restore(files, exported)); require(snapshot(user).equals(before));
            require(Arrays.equals(Files.readAllBytes(previous), text("do not remove"))); Files.delete(previous);
            testEditorAccess(files, root, user, previous);
            testLinks(files, root, user, exported);
            testImportRequest(files, exported);
            try (DirectoryStream<Path> children = Files.newDirectoryStream(parent, "user.retired-*")) {
                require(!children.iterator().hasNext());
            }
        }
        try (SaveArchive.Guard again = SaveArchive.lock(files, TITLE)) { require(true); }
    }
    // Import saves: a picked ZIP is restored only once confirmed, at most once, and only for its own game.
    private static void testImportRequest(File files, byte[] exported) throws Exception {
        Path draft = SaveArchive.importDraft(files, TITLE);
        require(SaveArchive.takeImport(files, TITLE) == null);
        Files.write(draft, exported);
        require(SaveArchive.takeImport(files, TITLE) == null); // killed while the dialog was open: never restored
        require(!SaveArchive.dropInterruptedImport(files, TITLE) && !Files.exists(draft));
        Files.write(draft, exported); SaveArchive.discardImport(files, TITLE); require(!Files.exists(draft));
        fails(() -> SaveArchive.confirmImport(files, TITLE));
        Files.write(draft, exported); SaveArchive.confirmImport(files, TITLE); require(!Files.exists(draft));
        require(SaveArchive.takeImport(files, "000400000012ABCE") == null);
        Path taken = SaveArchive.takeImport(files, TITLE);
        require(taken != null && Arrays.equals(Files.readAllBytes(taken), exported));
        // killed before the restore finished: the next start reports it and never restores it again
        require(SaveArchive.takeImport(files, TITLE) == null);
        require(SaveArchive.dropInterruptedImport(files, TITLE) && !Files.exists(taken));
        require(!SaveArchive.dropInterruptedImport(files, TITLE));
    }
    // The file picker's saves: paths stay inside user/, and an edit is preceded by a backup.
    private static void testEditorAccess(File files, Path root, Path user, Path previous) throws Exception {
        require(SaveArchive.saveFile(files, TITLE, "").equals(user));
        require(SaveArchive.saveFile(files, TITLE, "empty/nested").equals(user.resolve("empty/nested")));
        for (String escape : new String[] {"..", "../user.previous", "empty/../../x", "/abs", "a//b", "a\\b", "a:b"})
            fails(() -> SaveArchive.saveFile(files, TITLE, escape));
        fails(() -> SaveArchive.saveFile(files, "../../invalid", "slot.bin"));
        Path link = user.resolve("linked");
        try { Files.createSymbolicLink(link, root); } catch (IOException | UnsupportedOperationException noLinks) { link = null; }
        if (link != null) { final Path through = link; fails(() -> SaveArchive.saveFile(files, TITLE, "linked/x")); Files.delete(through); }
        // user.previous belongs to restore/recover: an editor backup must not touch it.
        Files.createDirectories(previous); Files.write(previous.resolve("keep"), text("restore copy"));
        SaveArchive.backup(files, TITLE);
        List<Path> ring = SaveArchive.backups(files, TITLE);
        require(ring.size() == 1);
        require(Arrays.equals(Files.readAllBytes(ring.get(0).resolve("slot.bin")), text("original save")));
        require(Files.isDirectory(ring.get(0).resolve("empty/nested")));
        require(Arrays.equals(Files.readAllBytes(previous.resolve("keep")), text("restore copy")));
        // Reopening an unchanged save must not add a copy (or rotate a good one out).
        for (int i = 0; i < 5; i++) SaveArchive.backup(files, TITLE);
        require(SaveArchive.backups(files, TITLE).size() == 1);
        String[] edits = {"edit 1", "edit 2", "edit 3"};
        for (String edit : edits) { Files.write(user.resolve("slot.bin"), text(edit)); SaveArchive.backup(files, TITLE); }
        ring = SaveArchive.backups(files, TITLE);
        require(ring.size() == 3); // "original save" was the oldest of 4 and was pruned
        require(Arrays.equals(Files.readAllBytes(ring.get(0).resolve("slot.bin")), text("edit 3")));
        require(Arrays.equals(Files.readAllBytes(ring.get(2).resolve("slot.bin")), text("edit 1")));
        // Only exactly named folders are pruned; look-alikes stay.
        Path lookalike = Files.createDirectory(user.getParent().resolve("user.backup-keepme"));
        Files.write(user.resolve("slot.bin"), text("edit 4")); SaveArchive.backup(files, TITLE);
        require(SaveArchive.backups(files, TITLE).size() == 3 && Files.isDirectory(lookalike));
        Files.delete(lookalike);
        // The provider's read-only view of a backup resolves inside it only.
        String name = SaveArchive.backups(files, TITLE).get(0).getFileName().toString().substring("user.backup-".length());
        require(SaveArchive.backupFile(files, TITLE, name + "/slot.bin").equals(SaveArchive.backups(files, TITLE).get(0).resolve("slot.bin")));
        for (String bad : new String[] {"", "x", name + "/../slot.bin", "000000000000000", name.replace('0', '9') + "/slot.bin", "../user"})
            fails(() -> SaveArchive.backupFile(files, TITLE, bad));
        Files.write(user.resolve("slot.bin"), text("original save"));
        try (DirectoryStream<Path> stale = Files.newDirectoryStream(user.getParent(), "save-backup-*")) { require(!stale.iterator().hasNext()); }
        for (Path backup : SaveArchive.backups(files, TITLE)) delete(backup);
        delete(previous);
    }
    private static void testLinks(File files, Path root, Path user, byte[] exported) throws Exception {
        Path outside = Files.createDirectory(root.resolve("outside"));
        Files.write(outside.resolve("safe"), text("untouched"));
        Path link = user.resolve("link");
        try { Files.createSymbolicLink(link, outside); }
        catch (IOException | UnsupportedOperationException | SecurityException unsupported) {
            System.out.println("SKIP filesystem symlinks: " + unsupported.getMessage()); return;
        }
        fails(() -> SaveArchive.exportZip(files, TITLE, new ByteArrayOutputStream()));
        Files.delete(link);
        // Android's filesDir is reached through a system symlink; that must be accepted.
        Path aliased = Files.createSymbolicLink(root.resolve("alias"), root);
        try (SaveArchive.Guard ignored = SaveArchive.lock(aliased.toFile(), TITLE)) { require(false); }
        catch (IOException inUse) { require(inUse.getMessage().equals(SaveArchive.IN_USE)); }
        // The backup ring goes through the aliased filesDir to the same real folders.
        SaveArchive.backup(aliased.toFile(), TITLE);
        require(SaveArchive.backups(files, TITLE).size() == 1 && SaveArchive.backups(aliased.toFile(), TITLE).size() == 1);
        SaveArchive.backup(files, TITLE);
        require(SaveArchive.backups(files, TITLE).size() == 1);
        delete(SaveArchive.backups(files, TITLE).get(0));
        Files.delete(aliased);
        Path previous = user.resolveSibling("user.previous");
        Files.createSymbolicLink(previous, outside);
        fails(() -> restore(files, exported)); fails(() -> SaveArchive.recover(files, TITLE));
        require(Arrays.equals(Files.readAllBytes(outside.resolve("safe")), text("untouched")));
        Files.delete(previous);
    }
}
