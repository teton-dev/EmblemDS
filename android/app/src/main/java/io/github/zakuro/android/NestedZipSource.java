package io.github.zakuro.android;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.util.*;

/**
 * A texture pack source whose ZIP files read as folders, so a pack shared as ZIPs of ZIPs imports as one tree. Fates'
 * combined HD pack is published that way: Google Drive splits it into three ZIPs, each holding a folder of ZIPs
 * ("UI.zip", "Outfits.zip"...), and players pick those three ZIPs, or a folder holding them, or extract them and pick
 * the folder or the inner ZIPs.
 *
 * ZIPs open up to MAX_NESTING deep (a folder of Drive ZIPs is two). An archive this can't open (a .7z or .rar, or a
 * ZIP deeper than that) is refused by name rather than left out, so a pack is never imported in part without a word.
 * A ZIP beside a folder of the same name ("UI.zip" next to "UI/") is that folder's source and is skipped; other copies
 * of the same pictures (ZIPs kept beside what was extracted from them) are left to ImportPlan.texturePack. An inner
 * ZIP that holds only a folder of its own name reads as that folder ("UI.zip" → "UI").
 *
 * Ids: "b" + the base source's id; "i" + n + ":" + an id in the n-th opened ZIP; "z" + the id of a ZIP file (its
 * root). Each ZIP is opened once, when first listed (unpacked into temp when it is inside another ZIP), and stays open
 * until close(): the pack is listed, checked and copied in separate passes.
 */
final class NestedZipSource implements ImportPlan.Source, Closeable {
    /** ZIPs inside ZIPs: a folder of Fates' Drive ZIPs holds ZIPs that hold ZIPs. */
    static final int MAX_NESTING = 3;
    /** ZIPs one pack may hold. */
    static final int MAX_ZIPS = 256;

    private final ImportPlan.Source base;
    private final File temp;
    private final List<ZipSource> zips = new ArrayList<>();
    /** how many ZIPs zips.get(n) is inside, itself counted */
    private final List<Integer> depths = new ArrayList<>();
    /** id of a ZIP file -> its index in zips */
    private final Map<String, Integer> opened = new HashMap<>();
    /** id of a ZIP file -> its name, from the listing that showed it as a folder */
    private final Map<String, String> names = new HashMap<>();

    /** base is not closed here; temp (which must exist) is where inner ZIPs and their large entries are unpacked. */
    NestedZipSource(ImportPlan.Source base, File temp) { this.base = base; this.temp = temp; }

    /** The base source's folder as an entry of this source. */
    static ImportPlan.Entry wrap(ImportPlan.Entry folder) { return new ImportPlan.Entry("b" + folder.id, folder.name, true, -1); }

    @Override public List<ImportPlan.Entry> children(String id) throws IOException {
        if (id.startsWith("b")) return list(base.children(id.substring(1)), "b", 0);
        if (id.startsWith("i")) {
            int colon = id.indexOf(':'), n = zip(id, colon);
            return list(zips.get(n).children(id.substring(colon + 1)), "i" + n + ":", depths.get(n));
        }
        if (id.startsWith("z")) {
            String zipId = id.substring(1), name = names.get(zipId);
            if (name == null) throw new IOException("Unknown ZIP in the pack");
            int n = open(zipId, name);
            ZipSource zip = zips.get(n);
            List<ImportPlan.Entry> top = zip.children(ZipSource.ROOT);
            String inner = top.size() == 1 && top.get(0).directory && top.get(0).name.equalsIgnoreCase(stem(name)) ? top.get(0).id : ZipSource.ROOT;
            return list(zip.children(inner), "i" + n + ":", depths.get(n));
        }
        throw new IOException("Unknown folder in the pack");
    }

    @Override public SeekableByteChannel open(String id) throws IOException {
        if (id.startsWith("b")) return base.open(id.substring(1));
        if (id.startsWith("i")) {
            int colon = id.indexOf(':');
            return zips.get(zip(id, colon)).open(id.substring(colon + 1));
        }
        throw new IOException("Unknown file in the pack");
    }

    @Override public void close() throws IOException {
        IOException first = null;
        for (ZipSource zip : zips) {
            try { zip.close(); } catch (IOException e) { if (first == null) first = e; else first.addSuppressed(e); }
        }
        zips.clear(); depths.clear(); opened.clear();
        if (first != null) throw first;
    }

    /** One folder's entries as this source's: prefix makes their ids, depth is how many ZIPs the folder is inside. */
    private List<ImportPlan.Entry> list(List<ImportPlan.Entry> entries, String prefix, int depth) throws IOException {
        if (entries == null) throw new IOException("Cannot read the folder");
        Set<String> folders = new HashSet<>();
        for (ImportPlan.Entry entry : entries) if (entry.directory) folders.add(entry.name.toLowerCase(Locale.ROOT));
        List<ImportPlan.Entry> out = new ArrayList<>();
        for (ImportPlan.Entry entry : entries) {
            String id = prefix + entry.id, lower = entry.name.toLowerCase(Locale.ROOT);
            if (entry.directory || !lower.endsWith(".zip") || stem(lower).isEmpty()) {
                if (!entry.directory && (lower.endsWith(".7z") || lower.endsWith(".rar")))
                    throw new IOException("“" + entry.name + "” is an archive this app can't open inside a pack. Extract it, then import the folder.");
                out.add(new ImportPlan.Entry(id, entry.name, entry.directory, entry.size));
                continue;
            }
            if (folders.contains(stem(lower))) continue; // extracted beside it
            if (depth >= MAX_NESTING)
                throw new IOException("“" + entry.name + "” is a ZIP nested more than " + MAX_NESTING + " ZIPs deep in the pack. Extract the pack's ZIPs, then import the folder.");
            names.put(id, entry.name);
            out.add(new ImportPlan.Entry("z" + id, stem(entry.name), true, -1));
        }
        return out;
    }

    /** Opens the ZIP file zipId (once), returning its index. */
    private int open(String zipId, String name) throws IOException {
        Integer known = opened.get(zipId);
        if (known != null) return known;
        if (zips.size() >= MAX_ZIPS) throw new IOException("The pack holds more than " + MAX_ZIPS + " ZIPs.");
        FileChannel channel; int depth;
        if (zipId.startsWith("i")) {
            int colon = zipId.indexOf(':'), n = zip(zipId, colon);
            channel = zips.get(n).openFile(zipId.substring(colon + 1)); depth = depths.get(n) + 1;
        } else if (base instanceof ZipSource) {
            channel = ((ZipSource) base).openFile(zipId.substring(1)); depth = 1;
        } else {
            SeekableByteChannel file = base.open(zipId.substring(1)); depth = 1;
            if (!(file instanceof FileChannel)) { file.close(); throw new IOException("Cannot read “" + name + "” directly. Copy the pack to device storage first."); }
            channel = (FileChannel) file;
        }
        ZipSource zip;
        try { zip = new ZipSource(channel, temp); }
        catch (IOException e) {
            channel.close();
            throw new IOException("“" + name + "” in the pack: " + e.getMessage(), e);
        }
        zips.add(zip); depths.add(depth); opened.put(zipId, zips.size() - 1);
        return zips.size() - 1;
    }

    private int zip(String id, int colon) throws IOException {
        try {
            int n = Integer.parseInt(id.substring(1, colon));
            if (n < 0 || n >= zips.size()) throw new IllegalArgumentException();
            return n;
        } catch (RuntimeException e) { throw new IOException("Unknown ZIP in the pack"); }
    }

    private static String stem(String name) { return name.substring(0, name.length() - 4); }
}
