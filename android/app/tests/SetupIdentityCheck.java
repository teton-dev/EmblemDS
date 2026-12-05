package io.github.zakuro.android;

import java.io.IOException;

/**
 * Host-side checks of which game a setup may take (EmblemGames.setupEntry): a title with no entry is refused with its
 * ID, and setting a game up again refuses another game's file, naming both. Run with the platform android.jar on the
 * classpath.
 */
public final class SetupIdentityCheck {
    static int checks;

    static void require(boolean ok, String what) { checks++; if (!ok) throw new AssertionError(what); }

    static String refusal(String found, String expected) {
        try { EmblemGames.setupEntry(found, expected); } catch (IOException e) { return e.getMessage(); }
        throw new AssertionError("setupEntry(" + found + ", " + expected + ") was accepted");
    }

    public static void main(String[] args) throws Exception {
        require(EmblemGames.setupEntry(EmblemGames.FATES.id, null) == EmblemGames.FATES, "a first setup takes Fates");
        require(EmblemGames.setupEntry(EmblemGames.ECHOES.id, null) == EmblemGames.ECHOES, "a first setup takes whichever game the file is");
        require(EmblemGames.setupEntry(EmblemGames.AWAKENING.id, EmblemGames.AWAKENING.id) == EmblemGames.AWAKENING, "set up again with the same game");

        String unknown = refusal("0004000000179A00", null);
        require(unknown.contains("0004000000179A00"), "an unknown title is named: " + unknown);

        String other = refusal(EmblemGames.ECHOES.id, EmblemGames.AWAKENING.id);
        require(other.contains(EmblemGames.ECHOES.name) && other.contains(EmblemGames.AWAKENING.name), "both games are named: " + other);
        System.out.println("SetupIdentity: " + checks + " checks passed");
    }
}
