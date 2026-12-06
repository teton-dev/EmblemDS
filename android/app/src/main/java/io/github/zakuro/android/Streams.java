package io.github.zakuro.android;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

/** InputStream.readNBytes and readAllBytes need API 33; the app supports API 30. */
final class Streams {
    private Streams() { }

    /** Up to max bytes, fewer only at the end of the stream. */
    static byte[] readUpTo(InputStream in, int max) throws IOException {
        byte[] buffer = new byte[max];
        int total = 0, n;
        while (total < max && (n = in.read(buffer, total, max - total)) > 0) total += n;
        return Arrays.copyOf(buffer, total);
    }

    /** Everything up to the end of the stream; for small replies of known sources only. */
    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
        return out.toByteArray();
    }
}
