package io.github.zakuro.android;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Host-side checks of how the picker tells which game is open (SaveArchive.heldElsewhere): a title is open when another
 * process holds its save lock, and not when nobody or this process does. Run with the platform android.jar on the
 * classpath; it starts a second JVM to hold the lock as the game's process does.
 */
public final class SaveLockProbeCheck {
    static final String TITLE = "00040000000A0500", OTHER = "00040000001B4000";
    static int checks;

    static void require(boolean ok, String what) { checks++; if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) throws Exception {
        if (args.length == 1) {
            // the stand-in for the game's process: holds the lock until its input closes
            try (SaveArchive.Guard ignored = SaveArchive.lock(new File(args[0]), TITLE)) {
                System.out.println("locked");
                System.out.flush();
                while (System.in.read() != -1) { }
            }
            return;
        }
        Path root = Files.createTempDirectory("save-lock-probe-check-").toRealPath();
        try { run(root.toFile()); } finally { GameImport.remove(root.toFile()); }
        System.out.println("SaveLockProbe: " + checks + " checks passed");
    }

    private static void run(File files) throws Exception {
        require(!SaveArchive.heldElsewhere(files, TITLE), "a title never played (no lock file) is not open");
        Files.createDirectories(files.toPath().resolve("savedata/" + TITLE));
        Files.createDirectories(files.toPath().resolve("savedata/" + OTHER));
        try (SaveArchive.Guard ignored = SaveArchive.lock(files, TITLE)) {
            require(!SaveArchive.heldElsewhere(files, TITLE), "a lock this process holds (setup, move) is not the game's");
        }
        require(!SaveArchive.heldElsewhere(files, TITLE), "a released lock is not held");

        String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        Process game = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                SaveLockProbeCheck.class.getName(), files.getPath()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try {
            byte[] line = new byte[6];
            int read = 0;
            for (int n; read < line.length && (n = game.getInputStream().read(line, read, line.length - read)) > 0; ) read += n;
            require(new String(line, 0, read).equals("locked"), "the second process took the lock");
            require(SaveArchive.heldElsewhere(files, TITLE), "the lock another process holds says the game is open");
            require(!SaveArchive.heldElsewhere(files, OTHER), "another title is not open");
            try { SaveArchive.lock(files, TITLE).close(); require(false, "the lock was taken while another process held it"); }
            catch (IOException e) { require(SaveArchive.IN_USE.equals(e.getMessage()), "IN_USE while held: " + e.getMessage()); }
        } finally {
            game.getOutputStream().close();
            require(game.waitFor() == 0, "the second process ended cleanly");
        }
        require(!SaveArchive.heldElsewhere(files, TITLE), "once that process ends, the game is not open");
    }
}
