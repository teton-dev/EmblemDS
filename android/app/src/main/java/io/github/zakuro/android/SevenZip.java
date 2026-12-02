package io.github.zakuro.android;

import android.content.Context;
import android.net.Uri;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.UUID;

/** Opens a 7z archive into a folder of its own (the native side does it: crates/zakuro-android/src/archive.rs). */
final class SevenZip {
    static { System.loadLibrary("zakuro_android"); }

    /** Most the archive may hold once unpacked, and its most files: a bomb is refused, not unpacked. */
    static final long MAX_BYTES = 6L << 30;
    static final int MAX_FILES = 200000;

    private static native String nativeExtract(String archive, String folder, long maxBytes, int maxFiles);

    private SevenZip() { }

    /** Unpacks the chosen 7z into a new folder in the cache, which the caller removes. Blocking. */
    static File extract(Context c, Uri uri, GameImport.Progress progress) throws IOException {
        File work = new File(c.getCacheDir(), "mod-import/" + UUID.randomUUID());
        File archive = new File(work, "archive.7z"), folder = new File(work, "files");
        GameImport.mkdir(folder);
        boolean ok = false;
        try {
            long copied = 0;
            try (InputStream in = c.getContentResolver().openInputStream(uri); OutputStream out = Files.newOutputStream(archive.toPath())) {
                if (in == null) throw new IOException("Cannot read the chosen file.");
                byte[] buffer = new byte[1 << 16];
                for (int n; (n = in.read(buffer)) >= 0; ) {
                    out.write(buffer, 0, n); copied += n;
                    if (copied > MAX_BYTES) throw new IOException("The archive is too large.");
                }
            }
            if (progress != null) progress.update(copied, 0, "Unpacking…");
            String problem = nativeExtract(archive.getAbsolutePath(), folder.getAbsolutePath(), MAX_BYTES, MAX_FILES);
            if (problem != null) throw new IOException(problem);
            GameImport.remove(archive);
            ok = true;
            return folder;
        } finally {
            if (!ok) GameImport.remove(work);
        }
    }
}
