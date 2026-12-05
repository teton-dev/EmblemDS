package io.github.zakuro.android;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** DebugSettings' transfer copies: a folder is replaced only by a complete copy, and a cut-short swap is undone. */
public final class DebugTransferCheck {
    private static int checks;
    private interface Action { void run() throws Exception; }
    private static void require(boolean value, String what) { checks++; if (!value) throw new AssertionError(what); }
    private static void fails(Action action, String what) throws Exception {
        try { action.run(); } catch (IOException expected) { checks++; return; }
        throw new AssertionError("Expected IOException: " + what);
    }
    /** A new file each time: copyTree hard-links where it can, so rewriting one in place would change its copies too. */
    private static void write(File file, String text) throws IOException {
        file.getParentFile().mkdirs();
        Files.deleteIfExists(file.toPath());
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }
    private static String read(File file) throws IOException { return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8); }
    private static Set<String> names(File dir) { return new TreeSet<>(Arrays.asList(Objects.requireNonNull(dir.list()))); }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("debug-transfer-check");
        try {
            File from = new File(root.toFile(), "outside/user"), parent = new File(root.toFile(), "savedata"), to = new File(parent, "user");
            write(new File(from, "a.bin"), "new a");
            write(new File(from, "deep/b.bin"), "new bb");

            // a first copy, with a staging folder a killed run left behind
            write(new File(parent, "user.staging/junk"), "junk");
            DebugSettings.replaceTree(from, to, false);
            require(read(new File(to, "deep/b.bin")).equals("new bb"), "copied");
            require(names(parent).equals(new TreeSet<>(Collections.singletonList("user"))), "no staging or previous left: " + names(parent));
            require(DebugSettings.files(to).equals(DebugSettings.files(from)), "same files and sizes");

            // replacing keeps the old copy as .previous, and an older .previous goes once the swap is done
            write(new File(from, "a.bin"), "newer a");
            DebugSettings.replaceTree(from, to, true);
            require(read(new File(to, "a.bin")).equals("newer a"), "replaced");
            require(read(new File(parent, "user.previous/a.bin")).equals("new a"), "old copy kept");
            write(new File(from, "a.bin"), "newest a");
            DebugSettings.replaceTree(from, to, true);
            require(read(new File(parent, "user.previous/a.bin")).equals("newer a"), "previous rotated");
            require(names(parent).equals(new TreeSet<>(Arrays.asList("user", "user.previous"))), "no retired copy left: " + names(parent));

            // a swap cut short (user moved to user.previous, the new copy not yet in) is undone first, even when the
            // transfer then fails: the live folder is never left missing
            GameImport.remove(new File(parent, "user.previous"));
            Files.move(to.toPath(), new File(parent, "user.previous").toPath());
            require(!to.exists() && new File(parent, "user.previous").isDirectory(), "set up: only user.previous");
            fails(() -> DebugSettings.replaceTree(new File(root.toFile(), "missing"), to, true), "a source that is not there");
            require(read(new File(to, "a.bin")).equals("newest a"), "previous put back");
            require(!new File(parent, "user.staging").exists(), "no staging left after a failure");

            // a folder that cannot be listed fails rather than counting as empty
            File unreadable = new File(from.getPath()) { @Override public File[] listFiles() { return null; } };
            fails(() -> DebugSettings.files(unreadable), "an unlistable folder");
            fails(() -> DebugSettings.files(new File(from, "a.bin")), "a file is not a folder");
            System.out.println("DebugTransferCheck: " + checks + " checks passed");
        } finally {
            GameImport.remove(root.toFile());
        }
    }
}
