package io.github.zakuro.android;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Host-side checks of finishing or undoing a setup the app was closed in (GameImport.settleSetup and moveData): for each
 * point setup can stop at, the game's save states and mods end up in the active version, whole, and nothing else is
 * deleted. Run with the platform android.jar on the classpath.
 */
public final class SetupRecoveryCheck {
    static final String ID = "00040000000A0500";
    static final String OLD = "11111111-1111-1111-1111-111111111111", NEW = "22222222-2222-2222-2222-222222222222";
    static int checks;

    static void require(boolean ok, String what) { checks++; if (!ok) throw new AssertionError(what); }

    static void write(File f, String text) throws IOException {
        GameImport.mkdir(f.getParentFile());
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    static String read(File f) throws IOException { return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8); }

    /** An installed version with a save state, a mod and its saves link (a plain file stands in for the link). */
    static File installed(File imports) throws IOException {
        File old = new File(imports, OLD);
        write(new File(old, "game/game.3ds"), "old rom");
        write(new File(old, "data/states/" + ID + "/slot0.state"), "state");
        write(new File(old, "data/mods/" + ID + "/romfs/a.bin"), "mod");
        write(new File(old, "data/user"), "saves link");
        return old;
    }

    static void requireData(File version, String what) throws IOException {
        require(read(new File(version, "data/states/" + ID + "/slot0.state")).equals("state"), what + ": the save state is whole");
        require(read(new File(version, "data/mods/" + ID + "/romfs/a.bin")).equals("mod"), what + ": the mod is whole");
    }

    static boolean record(File imports) { return new File(imports, ID + ".setup").exists(); }

    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("setup-recovery").toFile();
        try {
            for (int stop = 0; stop <= 4; stop++) stoppedAt(new File(root, "stop" + stop), stop);

            // a first setup stopped before activation: the half-made version goes; nothing else is there to touch
            File imports = new File(root, "first");
            GameImport.mkdir(imports);
            GameImport.writeSetupRecord(imports, ID, "", NEW);
            write(new File(imports, NEW + "/game/game.3ds"), "rom");
            GameImport.settleSetup(imports, ID, null);
            require(!new File(imports, NEW).exists() && !record(imports), "a first setup cut short leaves nothing");

            // a later import replaced both versions: nothing is deleted, the record goes
            imports = new File(root, "neither");
            File old = installed(imports);
            GameImport.writeSetupRecord(imports, ID, OLD, NEW);
            write(new File(imports, NEW + "/data/states/" + ID + "/slot1.state"), "moved");
            GameImport.settleSetup(imports, ID, "33333333-3333-3333-3333-333333333333");
            require(old.exists() && new File(imports, NEW + "/data/states/" + ID + "/slot1.state").exists() && !record(imports), "nothing is deleted when neither version is active");

            // moving data never replaces what the other version has
            imports = new File(root, "clash");
            old = installed(imports);
            File fresh = new File(imports, NEW);
            write(new File(fresh, "data/states/x"), "other");
            try { GameImport.moveData(old, fresh); throw new AssertionError("moved over existing data"); }
            catch (IOException expected) { checks++; }
            require(read(new File(fresh, "data/states/x")).equals("other"), "the other version's data is untouched");
            requireData(old, "after a refused move");

            // a damaged record is reported, not guessed at
            imports = new File(root, "damaged");
            installed(imports);
            write(new File(imports, ID + ".setup"), "../escape\n" + NEW + "\n");
            try { GameImport.settleSetup(imports, ID, OLD); throw new AssertionError("used a damaged record"); }
            catch (IOException expected) { checks++; }
            requireData(new File(imports, OLD), "after a damaged record");

            // a setup on a card sets the old game file aside; it goes back when the setup is undone, goes when it finishes
            for (boolean activated : new boolean[]{false, true}) {
                imports = new File(root, "card" + activated);
                old = installed(imports);
                File cardGame = new File(root, "card-data" + activated + "/" + ID + "/game");
                write(new File(cardGame, "game.3ds"), "old rom");
                try { Files.createSymbolicLink(new File(old, "game").toPath(), cardGame.toPath()); }
                catch (IOException | UnsupportedOperationException noLinks) { System.out.println("symlinks unavailable: card check skipped"); break; }
                GameImport.writeSetupRecord(imports, ID, OLD, NEW);
                Files.move(new File(cardGame, "game.3ds").toPath(), new File(cardGame, "game.3ds.previous").toPath());
                write(new File(cardGame, "game.3ds"), "new rom");
                write(new File(imports, NEW + "/code/title.so"), "so");
                GameImport.settleSetup(imports, ID, activated ? NEW : OLD);
                require(read(new File(cardGame, "game.3ds")).equals(activated ? "new rom" : "old rom"), "card game file, activated=" + activated);
                require(!new File(cardGame, "game.3ds.previous").exists(), "the set-aside copy is gone, activated=" + activated);
            }

            System.out.println("SetupRecoveryCheck: " + checks + " checks passed");
        } finally {
            GameImport.remove(root);
        }
    }

    /**
     * Setting the game up again, stopped at: 0 the record written; 1 the new version made; 2 part of the data moved;
     * 3 all the data moved; 4 the new version activated. Recovery then goes by which version the pointer names.
     */
    static void stoppedAt(File imports, int stop) throws IOException {
        File old = installed(imports), fresh = new File(imports, NEW);
        GameImport.writeSetupRecord(imports, ID, OLD, NEW);
        if (stop >= 1) write(new File(fresh, "game/game.3ds"), "new rom");
        if (stop >= 2) {
            GameImport.mkdir(new File(fresh, "data"));
            Files.move(new File(old, "data/states").toPath(), new File(fresh, "data/states").toPath());
        }
        if (stop >= 3) Files.move(new File(old, "data/mods").toPath(), new File(fresh, "data/mods").toPath());
        boolean activated = stop >= 4;
        GameImport.settleSetup(imports, ID, activated ? NEW : OLD);
        String what = "stopped at " + stop;
        require(!record(imports), what + ": the record goes");
        if (activated) {
            requireData(fresh, what);
            require(!old.exists(), what + ": the replaced version goes");
        } else {
            requireData(old, what);
            require(read(new File(old, "game/game.3ds")).equals("old rom"), what + ": the old game file is kept");
            require(read(new File(old, "data/user")).equals("saves link"), what + ": the saves link is kept");
            require(!fresh.exists(), what + ": the half-made version goes");
        }
        // running it again changes nothing
        GameImport.settleSetup(imports, ID, activated ? NEW : OLD);
        requireData(activated ? fresh : old, what + ", settled twice");
    }
}
