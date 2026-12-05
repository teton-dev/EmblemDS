package io.github.zakuro.android;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/**
 * Host-side checks of moving a game's files between internal storage and a microSD card (GameStorage.moveParts and
 * recover), with folders standing in for both. Run with the platform android.jar on the classpath. Where the host
 * can't make symbolic links (Windows without Developer Mode), the checks that need them say so and are skipped.
 */
public final class GameStorageCheck {
    static void require(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    static void write(File f, String text) throws IOException {
        GameImport.mkdir(f.getParentFile());
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    static String read(File f) throws IOException { return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8); }

    static boolean link(File f) { return Files.isSymbolicLink(f.toPath()); }

    /** A set-up game on "internal storage": its game file, DLC, a texture and a mod layer. */
    static List<GameStorage.Part> game(File root) throws IOException {
        File version = new File(root, "internal/imports/v"), layers = new File(root, "internal/exalt/mods/ID");
        write(new File(version, "game/game.3ds"), "rom");
        write(new File(version, "dlc/dlc.cia"), "dlc");
        write(new File(version, "data/mods/ID/textures/a.png"), "png");
        write(new File(layers, "Feet/romfs/x.bin"), "feet");
        return Arrays.asList(new GameStorage.Part("game", new File(version, "game"), false),
                new GameStorage.Part("dlc", new File(version, "dlc"), false),
                new GameStorage.Part("mods", new File(version, "data/mods"), true),
                new GameStorage.Part("layers", layers, true));
    }

    static void requireInternal(List<GameStorage.Part> parts) throws IOException {
        for (GameStorage.Part p : parts) require(p.internal.isDirectory() && !link(p.internal), p.name + " is on internal storage");
        require(read(new File(parts.get(0).internal, "game.3ds")).equals("rom"), "the game file is whole");
        require(read(new File(parts.get(2).internal, "ID/textures/a.png")).equals("png"), "the texture is whole");
        require(read(new File(parts.get(3).internal, "Feet/romfs/x.bin")).equals("feet"), "the layer is whole");
    }

    static void requireOnCard(List<GameStorage.Part> parts, File card) throws IOException {
        for (GameStorage.Part p : parts) {
            require(link(p.internal), p.name + " is linked");
            require(new File(card, p.name).isDirectory(), p.name + " is on the card");
        }
        require(read(new File(parts.get(0).internal, "game.3ds")).equals("rom"), "the game file reads through its link");
        require(read(new File(parts.get(3).internal, "Feet/romfs/x.bin")).equals("feet"), "the layer reads through its link");
    }

    /** Where a move keeps its record: the game's version folder. */
    static File record(List<GameStorage.Part> parts) { return new File(parts.get(0).internal.getParentFile(), GameStorage.MOVING_RECORD); }

    static void copyDir(File from, File to) throws IOException {
        if (from.isDirectory()) {
            GameImport.mkdir(to);
            for (File k : from.listFiles()) copyDir(k, new File(to, k.getName()));
        } else Files.copy(from.toPath(), to.toPath());
    }

    static boolean linksWork(File root) {
        try {
            File target = new File(root, "probe-target");
            GameImport.mkdir(target);
            Files.createSymbolicLink(new File(root, "probe").toPath(), target.toPath());
            return true;
        } catch (IOException | UnsupportedOperationException | SecurityException e) { return false; }
    }

    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("game-storage").toFile();
        try {
            File card = new File(root, "card/games/ID");

            // stopped while copying: nothing changes and no copy is left
            List<GameStorage.Part> parts = game(new File(root, "stopped"));
            GameStorage.stop = true;
            try { GameStorage.moveParts(parts, card, true, Long.MAX_VALUE, null, record(parts)); throw new AssertionError("a stopped move finished"); }
            catch (IOException expected) { require(expected.getMessage().startsWith("Stopped"), "says it stopped: " + expected.getMessage()); }
            finally { GameStorage.stop = false; }
            requireInternal(parts);
            String[] left = card.list();
            require(left == null || left.length == 0, "no copy is left on the card: " + Arrays.toString(left));

            // not enough room: refused before anything is copied
            try { GameStorage.moveParts(parts, card, true, 0, null, record(parts)); throw new AssertionError("moved without room"); }
            catch (IOException expected) { require(expected.getMessage().startsWith("Moving needs"), "says how much room: " + expected.getMessage()); }
            requireInternal(parts);

            if (!linksWork(root)) {
                System.out.println("GameStorageCheck: stop and space checks passed; SKIPPED the moves and recovery: this host can't make symbolic links");
                return;
            }

            // there and back
            parts = game(new File(root, "moved"));
            GameStorage.moveParts(parts, card, true, Long.MAX_VALUE, null, record(parts));
            requireOnCard(parts, card);
            require(!new File(parts.get(0).internal.getParentFile(), "game.emblem-switching").exists(), "the old internal copy went");
            GameStorage.moveParts(parts, card, true, Long.MAX_VALUE, null, record(parts)); // again: nothing to do
            requireOnCard(parts, card);
            GameStorage.moveParts(parts, card, false, Long.MAX_VALUE, null, record(parts));
            requireInternal(parts);
            require(!card.exists(), "the card's folder went with the last part");

            // a crash after a part was switched out and before its new copy was in: put back
            File game = parts.get(0).internal, switching = new File(game.getParentFile(), "game.emblem-switching");
            Files.move(game.toPath(), switching.toPath());
            GameStorage.recover(parts, null, record(parts));
            requireInternal(parts);

            // a crash after moving to the card, before the old internal copy went: it goes now
            GameStorage.moveParts(parts, card, true, Long.MAX_VALUE, null, record(parts));
            write(new File(switching, "game.3ds"), "old");
            GameStorage.recover(parts, card, record(parts));
            require(!switching.exists(), "the old internal copy went");
            requireOnCard(parts, card);

            // a crash after moving back, before the card's copy went: the card's copy goes, not the internal one
            File cardGame = new File(card, "game");
            GameStorage.moveParts(parts, card, false, Long.MAX_VALUE, null, record(parts));
            GameImport.mkdir(cardGame);
            write(new File(cardGame, "game.3ds"), "old");
            Files.createSymbolicLink(switching.toPath(), cardGame.toPath());
            GameStorage.recover(parts, card, record(parts));
            require(!Files.exists(switching.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) && !cardGame.exists(), "the card's old copy went");
            requireInternal(parts);

            // copies a stopped move left are deleted
            write(new File(card, "mods.emblem-copying/x"), "partial");
            write(new File(parts.get(2).internal.getParentFile(), "mods.emblem-copying/x"), "partial");
            GameStorage.recover(parts, card, record(parts));
            require(!new File(card, "mods.emblem-copying").exists() && !new File(parts.get(2).internal.getParentFile(), "mods.emblem-copying").exists(), "partial copies went");
            // closed while switching over to the card, after every copy was complete (the record is there): the
            // move finishes, so no part stays behind on internal storage while others are on the card
            require(!record(parts).exists(), "a finished move leaves no record");
            for (GameStorage.Part p : parts) copyDir(p.internal, new File(card, p.name + ".emblem-copying"));
            Files.write(record(parts).toPath(), ("card\n" + card.getAbsolutePath() + "\n").getBytes(StandardCharsets.UTF_8));
            File gameSwitching = new File(game.getParentFile(), "game.emblem-switching");
            Files.move(game.toPath(), gameSwitching.toPath());
            Files.move(new File(card, "game.emblem-copying").toPath(), new File(card, "game").toPath());
            GameStorage.recover(parts, card, record(parts));
            requireOnCard(parts, card);
            require(!record(parts).exists() && !gameSwitching.exists(), "the record and the old copies went");

            // the same back to internal storage, closed before the first part switched
            for (GameStorage.Part p : parts) copyDir(p.internal, new File(p.internal.getParentFile(), p.internal.getName() + ".emblem-copying"));
            Files.write(record(parts).toPath(), ("internal\n" + card.getAbsolutePath() + "\n").getBytes(StandardCharsets.UTF_8));
            GameStorage.recover(parts, card, record(parts));
            requireInternal(parts);
            require(!record(parts).exists() && !card.exists(), "the card's copies went");
            System.out.println("GameStorageCheck: all passed");
        } finally {
            GameImport.remove(root);
        }
    }
}
