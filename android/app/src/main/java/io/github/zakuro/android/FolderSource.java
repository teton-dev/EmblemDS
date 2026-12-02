package io.github.zakuro.android;

import java.io.File;
import java.io.IOException;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** A plain folder as an import source; entry ids are absolute paths. Symbolic links are not followed. */
final class FolderSource implements ImportPlan.Source {
    @Override public List<ImportPlan.Entry> children(String id) throws IOException {
        File[] kids = new File(id).listFiles();
        if (kids == null) throw new IOException("cannot list " + id);
        List<ImportPlan.Entry> out = new ArrayList<>();
        for (File kid : kids) {
            if (Files.isSymbolicLink(kid.toPath())) continue;
            out.add(new ImportPlan.Entry(kid.getPath(), kid.getName(), kid.isDirectory(), kid.isDirectory() ? -1 : kid.length()));
        }
        return out;
    }

    @Override public SeekableByteChannel open(String id) throws IOException {
        if (Files.isSymbolicLink(new File(id).toPath())) throw new IOException("a link is not a file: " + id);
        return Files.newByteChannel(new File(id).toPath());
    }
}
