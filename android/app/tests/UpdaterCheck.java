package io.github.zakuro.android;

import java.io.IOException;
import java.util.*;

/** ExaltUpdater's pure rules: which asset is the release's APK, the notes' SHA-256, and which APK may update this app. */
public final class UpdaterCheck {
    private static final String DOWNLOADS = "https://github.com/owner/app/releases/download/";
    private static final String HASH = "b258a581" + "0123456789abcdef0123456789abcdef0123456789abcdef01234567";
    private static int checks;
    private interface Action { void run() throws Exception; }
    private static void require(boolean value) { checks++; if (!value) throw new AssertionError("Check " + checks); }
    private static void fails(String needle, Action action) throws Exception {
        try { action.run(); } catch (IOException expected) {
            if (!expected.getMessage().contains(needle)) throw new AssertionError("Expected \"" + needle + "\" in: " + expected.getMessage());
            checks++; return;
        }
        throw new AssertionError("Expected IOException containing " + needle);
    }
    private static ExaltUpdater.Asset asset(String name, long size) { return new ExaltUpdater.Asset(name, DOWNLOADS + "v1.0/" + name, size); }
    private static ExaltUpdater.Asset pick(String tag, ExaltUpdater.Asset... assets) throws IOException {
        return ExaltUpdater.apkAsset(tag, Arrays.asList(assets), DOWNLOADS);
    }

    public static void main(String[] args) throws Exception {
        // the asset named for the tag wins, whatever comes first in the list
        require(pick("v1.0", asset("test-build.apk", 5), asset("EmblemDS-v1.0.apk", 9)).name.equals("EmblemDS-v1.0.apk"));
        require(pick("v0.1.7", asset("ExaltDS-v0.1.7.apk", 9), asset("notes.txt", 1)).name.equals("ExaltDS-v0.1.7.apk"));
        require(pick("v1.0", asset("EmblemDS-v1.0.apk", 9)).size == 9);
        fails("has no ExaltDS-v1.0.apk or EmblemDS-v1.0.apk", () -> pick("v1.0", asset("EmblemDS-v0.1.6.apk", 9), asset("emblemds-v1.0.apk", 9)));
        fails("two APKs", () -> pick("v1.0", asset("ExaltDS-v1.0.apk", 9), asset("EmblemDS-v1.0.apk", 9)));
        fails("not served from this app's releases", () -> ExaltUpdater.apkAsset("v1.0",
                Arrays.asList(new ExaltUpdater.Asset("EmblemDS-v1.0.apk", "https://example.com/EmblemDS-v1.0.apk", 9)), DOWNLOADS));
        fails("no size", () -> pick("v1.0", asset("EmblemDS-v1.0.apk", 0)));

        // the notes' SHA-256: missing is null (the caller refuses), repeated is fine, two different ones are an error
        require(ExaltUpdater.notesSha256("Fixes.\n\nSHA-256: " + HASH.toUpperCase(Locale.ROOT)).equals(HASH));
        require(ExaltUpdater.notesSha256("sha256 `" + HASH + "`").equals(HASH));
        require(ExaltUpdater.notesSha256("SHA-256: " + HASH + "\nSHA-256 again: " + HASH).equals(HASH));
        require(ExaltUpdater.notesSha256("No hash here.") == null);
        require(ExaltUpdater.notesSha256(null) == null);
        require(ExaltUpdater.notesSha256("Some file: " + HASH) == null); // a hex string without the label is not the APK's
        fails("two different SHA-256s", () -> ExaltUpdater.notesSha256("SHA-256: " + HASH + "\nSHA-256: " + HASH.replace('b', 'c')));

        // the downloaded APK: this app, a strictly higher version code
        require(ExaltUpdater.archiveRefusal("io.github.exaltds", 7, "io.github.exaltds", 8) == null);
        require(ExaltUpdater.archiveRefusal("io.github.exaltds", 7, "io.github.exaltds", 7).contains("not newer"));
        require(ExaltUpdater.archiveRefusal("io.github.exaltds", 7, "io.github.exaltds", 6).contains("not newer"));
        require(ExaltUpdater.archiveRefusal("io.github.exaltds", 7, "io.github.other", 99).contains("another app"));
        require(ExaltUpdater.archiveRefusal("io.github.exaltds", 7, null, 0).contains("not an Android app"));

        // a refused release is not offered again, but the same tag with a new file (a fixed upload) is
        String stored = ExaltUpdater.refusal("v1.0", HASH, "its version code 7 is not newer than the installed 7");
        require("its version code 7 is not newer than the installed 7".equals(ExaltUpdater.refusedBefore(stored, "v1.0", HASH)));
        require(ExaltUpdater.refusedBefore(stored, "v1.0", HASH.replace('b', 'c')) == null);
        require(ExaltUpdater.refusedBefore(stored, "v1.0.1", HASH) == null);
        require(ExaltUpdater.refusedBefore("", "v1.0", HASH) == null);

        // the tag comparison that decides whether a release is offered at all
        require(ExaltUpdater.newer("v1.0", "0.1.6"));
        require(!ExaltUpdater.newer("v0.1.6", "0.1.6"));
        require(!ExaltUpdater.newer("nightly", "0.1.6"));
        System.out.println("UpdaterCheck: " + checks + " checks passed");
    }
}
