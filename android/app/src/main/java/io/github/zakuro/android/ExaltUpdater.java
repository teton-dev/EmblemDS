package io.github.zakuro.android;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.provider.Settings;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * ExaltDS updates from its newest GitHub release (the repository named by res/values/exalt.xml's exalt_repo). The check
 * asks GitHub's public API for the latest release and nothing else; the APK is only downloaded after the player says
 * yes. The release must carry exactly one APK named for its tag (ExaltDS-v<version>.apk or EmblemDS-v<version>.apk) and
 * notes that give its SHA-256; a release without them is refused, never installed unchecked. The download must match that
 * size and SHA-256, be this app's package and carry a higher version code; Android then installs it only if it is
 * signed with the same key as the installed app.
 */
final class ExaltUpdater {
    private static final long MAX_APK = 400L << 20; // the clang kit makes the APK large
    private static final String RESULT = "io.github.exaltds.UPDATE_RESULT";

    interface Progress { void say(String message); }

    static final class Release {
        String tag, apkUrl, sha256, notes;
        long size;
    }

    /** A release asset as GitHub lists it. */
    static final class Asset {
        final String name, url;
        final long size;
        Asset(String name, String url, long size) { this.name = name; this.url = url; this.size = size; }
    }

    /** The app's names, old and new: a release's APK is <name>-v<version>.apk. */
    private static final String[] APK_NAMES = {"ExaltDS", "EmblemDS"};
    /** The release this app refused after its download matched: tag, SHA-256 and reason on three lines (Exalt.prefs). */
    private static final String REFUSED = "update_refused";
    private static final Pattern SHA256 = Pattern.compile("(?i)sha-?256\\W{0,6}([0-9a-f]{64})");

    private ExaltUpdater() { }

    /** owner/name, or "" in a build without a repository (no update checks at all). */
    static String repo(Context c) {
        int id = c.getResources().getIdentifier("exalt_repo", "string", c.getPackageName());
        return id == 0 ? "" : c.getString(id).trim();
    }

    static boolean available(Context c) { return repo(c).matches("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"); }

    static String currentVersion(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (Exception e) { return "0"; }
    }

    /**
     * The latest published release. Blocking: call it from a worker thread. A release that is not newer than this app
     * comes back as it is (the caller says the app is up to date); a newer one must name its APK and SHA-256, or the
     * check fails with the reason.
     */
    static Release latest(Context c) throws IOException {
        String repo = repo(c), downloads = "https://github.com/" + repo + "/releases/download/";
        Release r = new Release();
        java.util.List<Asset> assets = new java.util.ArrayList<>();
        try {
            JSONObject rel = new JSONObject(get("https://api.github.com/repos/" + repo + "/releases/latest", "application/vnd.github+json"));
            r.tag = rel.getString("tag_name");
            r.notes = rel.optString("body", "");
            JSONArray list = rel.getJSONArray("assets");
            for (int i = 0; i < list.length(); i++) {
                JSONObject a = list.getJSONObject(i);
                assets.add(new Asset(a.getString("name"), a.getString("browser_download_url"), a.optLong("size", 0)));
            }
        } catch (org.json.JSONException e) {
            throw new IOException("GitHub's answer could not be read: " + e.getMessage());
        }
        if (!newer(r.tag, currentVersion(c))) return r;
        Asset apk = apkAsset(r.tag, assets, downloads);
        r.apkUrl = apk.url;
        r.size = apk.size;
        r.sha256 = notesSha256(r.notes);
        if (r.sha256 == null) throw new IOException(r.tag + " can't be installed: its release notes give no SHA-256 to check the download against");
        // a release that matched its hash but can't update this app (same version code, another package) would be
        // offered and downloaded again on every check; only a new release (new tag or file) is offered again
        String refused = refusedBefore(Exalt.prefs(c).getString(REFUSED, ""), r.tag, r.sha256);
        if (refused != null) throw new IOException(r.tag + " can't update this app: " + refused);
        return r;
    }

    /** The reason stored for this tag and file, or null when this release was not refused. */
    static String refusedBefore(String stored, String tag, String sha256) {
        String[] parts = stored.split("\n", 3);
        return parts.length == 3 && parts[0].equals(tag) && parts[1].equals(sha256) ? parts[2] : null;
    }

    static String refusal(String tag, String sha256, String reason) { return tag + "\n" + sha256 + "\n" + reason; }

    /** A downloaded APK that is the release's file but can't update this app; the same file always would be refused. */
    private static final class Refused extends IOException { Refused(String reason) { super(reason); } }

    /** The release's APK: exactly one asset named <app>-v<version>.apk for this tag, served from this repository's releases. */
    static Asset apkAsset(String tag, java.util.List<Asset> assets, String downloads) throws IOException {
        String version = tag.startsWith("v") ? tag.substring(1) : tag;
        java.util.List<String> wanted = new java.util.ArrayList<>();
        for (String app : APK_NAMES) wanted.add(app + "-v" + version + ".apk");
        Asset found = null;
        for (Asset a : assets) {
            if (!wanted.contains(a.name)) continue;
            if (!a.url.startsWith(downloads)) throw new IOException(tag + " can't be installed: " + a.name + " is not served from this app's releases (" + a.url + ")");
            if (found != null) throw new IOException(tag + " can't be installed: it has two APKs, " + found.name + " and " + a.name);
            found = a;
        }
        if (found == null) throw new IOException(tag + " can't be installed: it has no " + String.join(" or ", wanted));
        if (found.size <= 0) throw new IOException(tag + " can't be installed: GitHub gives no size for " + found.name);
        return found;
    }

    /** The SHA-256 the release notes give ("SHA-256: <hex>"), lower case; null when they give none. Two different ones are an error. */
    static String notesSha256(String notes) throws IOException {
        String hash = null;
        Matcher m = SHA256.matcher(notes == null ? "" : notes);
        while (m.find()) {
            String h = m.group(1).toLowerCase(Locale.ROOT);
            if (hash != null && !hash.equals(h)) throw new IOException("the release notes give two different SHA-256s (" + hash + " and " + h + ")");
            hash = h;
        }
        return hash;
    }

    /** Why a downloaded APK (package pkg, version code code; pkg null when it could not be read) can't update this app, or null. */
    static String archiveRefusal(String expectedPackage, long installedCode, String pkg, long code) {
        if (pkg == null) return "the download is not an Android app Android can read";
        if (!expectedPackage.equals(pkg)) return "the download is another app (" + pkg + ")";
        if (code <= installedCode) return "its version code " + code + " is not newer than the installed " + installedCode;
        return null;
    }

    /** True when tag ("v0.1.1") is a higher version than current ("0.1.0"); a tag without a version never is. */
    static boolean newer(String tag, String current) {
        int[] a = numbers(tag), b = numbers(current);
        if (a == null || b == null) return false;
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = i < a.length ? a[i] : 0, y = i < b.length ? b[i] : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    private static int[] numbers(String v) {
        Matcher m = Pattern.compile("(\\d+(?:\\.\\d+)*)").matcher(v == null ? "" : v);
        if (!m.find()) return null;
        String[] parts = m.group(1).split("\\.");
        int[] out = new int[parts.length];
        try { for (int i = 0; i < parts.length; i++) out[i] = Integer.parseInt(parts[i]); } catch (NumberFormatException e) { return null; }
        return out;
    }

    /** Downloads and checks the release's APK. Blocking. */
    static File download(Context c, Release r, Progress p) throws IOException {
        File dir = new File(c.getCacheDir(), "update");
        GameImport.mkdir(dir);
        File apk = new File(dir, "ExaltDS-" + r.tag.replaceAll("[^A-Za-z0-9._-]", "_") + ".apk"), part = new File(dir, apk.getName() + ".part");
        File[] old = dir.listFiles();
        if (old != null) for (File f : old) if (!f.equals(apk)) f.delete();
        if (r.sha256 == null || r.apkUrl == null) throw new IOException(r.tag + " can't be installed: its APK or SHA-256 is unknown");
        if (apk.isFile()) {
            try { verify(c, apk, r); return apk; }
            catch (IOException e) { android.util.Log.w("Zakuro", "Downloading " + r.tag + " again; the kept copy failed its checks: " + e.getMessage()); apk.delete(); }
        }
        HttpURLConnection conn = open(r.apkUrl, "application/octet-stream");
        long total = conn.getContentLengthLong(), got = 0, shown = 0;
        if (total > MAX_APK) { conn.disconnect(); throw new IOException("the download is too large"); }
        try (InputStream in = conn.getInputStream(); OutputStream out = new java.io.FileOutputStream(part)) {
            byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) > 0; ) {
                out.write(buffer, 0, n);
                if ((got += n) > MAX_APK) throw new IOException("the download is too large");
                long now = System.currentTimeMillis();
                if (now - shown > 300) { shown = now; p.say("Downloading " + r.tag + "… " + (total > 0 ? got * 100 / total + "%" : (got >> 20) + " MB")); }
            }
        } catch (IOException e) {
            part.delete();
            throw e;
        } finally {
            conn.disconnect();
        }
        if (!part.renameTo(apk)) throw new IOException("the download could not be stored");
        try { verify(c, apk, r); } catch (IOException e) {
            apk.delete();
            if (e instanceof Refused) Exalt.prefs(c).edit().putString(REFUSED, refusal(r.tag, r.sha256, e.getMessage())).commit();
            throw new IOException(r.tag + " was not installed: " + e.getMessage(), e);
        }
        return apk;
    }

    /** Throws the reason when the APK is not the release's file or can't update this app. */
    private static void verify(Context c, File apk, Release r) throws IOException {
        if (apk.length() != r.size) throw new IOException("the download is " + apk.length() + " bytes, the release lists " + r.size);
        String hash = sha256(apk);
        if (!hash.equals(r.sha256)) throw new IOException("the download's SHA-256 is " + hash + ", the release notes give " + r.sha256);
        PackageInfo info = c.getPackageManager().getPackageArchiveInfo(apk.getPath(), 0);
        PackageInfo installed;
        try { installed = c.getPackageManager().getPackageInfo(c.getPackageName(), 0); }
        catch (android.content.pm.PackageManager.NameNotFoundException e) { throw new IOException("the installed app could not be read", e); }
        String refusal = archiveRefusal(c.getPackageName(), installed.getLongVersionCode(), info == null ? null : info.packageName, info == null ? 0 : info.getLongVersionCode());
        if (refusal != null) throw new Refused(refusal);
    }

    private static String sha256(File f) throws IOException {
        MessageDigest md;
        try { md = MessageDigest.getInstance("SHA-256"); } catch (java.security.NoSuchAlgorithmException e) { throw new IOException("SHA-256 is unavailable", e); }
        try (InputStream in = new FileInputStream(f)) {
            byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) > 0; ) md.update(buffer, 0, n);
        }
        StringBuilder s = new StringBuilder();
        for (byte b : md.digest()) s.append(String.format(Locale.ROOT, "%02x", b));
        return s.toString();
    }

    static boolean canInstall(Context c) { return c.getPackageManager().canRequestPackageInstalls(); }

    static void openInstallSettings(Context c) {
        c.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + c.getPackageName())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    /** Hands the APK to the system installer; done gets null once it is installed, or the reason it was not. Blocking. */
    static void install(Context c, File apk, java.util.function.Consumer<String> done) throws IOException {
        PackageInstaller installer = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(c.getPackageName());
        if (android.os.Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(id)) {
            try (OutputStream out = session.openWrite("exaltds.apk", 0, apk.length()); InputStream in = new FileInputStream(apk)) {
                byte[] buffer = new byte[1 << 16];
                for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
                session.fsync(out);
            }
            Context app = c.getApplicationContext();
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override public void onReceive(Context ctx, Intent result) {
                    int status = result.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                    if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                        @SuppressWarnings("deprecation") Intent confirm = result.getParcelableExtra(Intent.EXTRA_INTENT);
                        if (confirm != null) try { ctx.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception e) { finish(ctx, "the install prompt could not open"); }
                        return;
                    }
                    finish(ctx, status == PackageInstaller.STATUS_SUCCESS ? null : String.valueOf(result.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)));
                }
                private void finish(Context ctx, String error) {
                    try { ctx.unregisterReceiver(this); } catch (Exception ignored) { }
                    done.accept(error);
                }
            };
            app.registerReceiver(receiver, new IntentFilter(RESULT), 4 /* Context.RECEIVER_NOT_EXPORTED */);
            PendingIntent pending = PendingIntent.getBroadcast(app, id, new Intent(RESULT).setPackage(app.getPackageName()),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
            session.commit(pending.getIntentSender());
        } catch (IOException | RuntimeException e) {
            try { installer.abandonSession(id); } catch (Exception ignored) { }
            throw e instanceof IOException ? (IOException) e : new IOException(e.getMessage());
        }
    }

    private static HttpURLConnection open(String url, String accept) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("User-Agent", "ExaltDS");
        conn.setRequestProperty("Accept", accept);
        int code = conn.getResponseCode();
        if (code != 200) {
            conn.disconnect();
            throw new IOException(code == 403 || code == 429 ? "GitHub is limiting requests from this network; try again later" : "GitHub answered " + code);
        }
        return conn;
    }

    private static String get(String url, String accept) throws IOException {
        HttpURLConnection conn = open(url, accept);
        try (InputStream in = conn.getInputStream()) { return new String(Streams.readAll(in), StandardCharsets.UTF_8); } finally { conn.disconnect(); }
    }
}
