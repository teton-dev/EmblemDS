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

        // Awakening's European release has its own entry (cart), with Awakening's mods
        String eur = EmblemGames.AWAKENING_EUR.id;
        require(eur.equals("000400000009F100") && EmblemGames.AWAKENING_EUR.code.equals("CTR-P-AFEP"), "the EUR entry");
        require(EmblemGames.setupEntry(eur, null) == EmblemGames.AWAKENING_EUR, "a first setup takes Awakening EUR");
        require(EmblemGames.setupEntry(eur, eur) == EmblemGames.AWAKENING_EUR, "set up again with the same release");
        require(EmblemGames.isAwakening(eur) && EmblemGames.isAwakening(EmblemGames.AWAKENING.id) && !EmblemGames.isAwakening(EmblemGames.ECHOES.id)
                && !EmblemGames.isAwakening(null), "both releases have Awakening's mods");
        require(EmblemGames.AWAKENING_EUR.region().equals("EUR") && EmblemGames.AWAKENING.region().equals("USA"), "regions");
        String region = refusal(eur, EmblemGames.AWAKENING.id);
        require(region.contains("EUR release") && region.contains("USA release") && region.contains(eur), "a release switch names both: " + region);
        System.out.println("SetupIdentity: " + checks + " checks passed");
    }
}
