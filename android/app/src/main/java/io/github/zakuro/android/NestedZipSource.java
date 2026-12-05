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
 * ("UI.zip", "Outfits.zip"...), and players pick those three ZIPs, or extract them and pick the folder or the inner ZIPs.
 *
 * Only ZIPs directly in the base source are opened (one level). An archive this can't open (a .7z or .rar, or a ZIP
 * inside an inner ZIP) is refused by name rather than left out, so a pack is never imported in part without a word.
 * A ZIP beside a folder of the same name ("UI.zip" next to "UI/") is the extracted copy's source and is skipped: both
 * hold the same pictures. An inner ZIP that holds only a folder of its own name reads as that folder ("UI.zip" → "UI").
 *
 * Ids: "b" + the base source's id, "z" + the base id of a ZIP file (its root), "i" + n + ":" + an id in the n-th opened ZIP.
 * Each inner ZIP is opened once, when first listed (inflated into temp when it is compressed inside a ZIP), and stays
 * open until close(): the pack is listed, checked and copied in separate passes.
 */
final class NestedZipSource implements ImportPlan.Source, Closeable {
    /** Inner ZIPs one pack may hold. */
    static final int MAX_ZIPS = 256;

    private final ImportPlan.Source base;
    private final File temp;
    private final List<ZipSource> zips = new ArrayList<>();
    /** base id of a ZIP file -> its index in zips */
    private final Map<String, Integer> opened = new HashMap<>();
    /** base id of a ZIP file -> its name, from the listing that showed it as a folder */
    private final Map<String, String> names = new HashMap<>();

    /** base is not closed here; temp (which must exist) is where compressed inner ZIPs and their large entries are unpacked. */
    NestedZipSource(ImportPlan.Source base, File temp) { this.base = base; this.temp = temp; }

    /** The base source's folder as an entry of this source. */
    static ImportPlan.Entry wrap(ImportPlan.Entry folder) { return new ImportPlan.Entry("b" + folder.id, folder.name, true, -1); }

    @Override public List<ImportPlan.Entry> children(String id) throws IOException {
        if (id.startsWith("b")) return baseChildren(id.substring(1));
        if (id.startsWith("z")) {
            String zipId = id.substring(1), name = names.get(zipId);
            if (name == null) throw new IOException("Unknown ZIP in the pack");
            int n = open(zipId, name);
            List<ImportPlan.Entry> top = zips.get(n).children(ZipSource.ROOT);
            String stem = stem(name);
            if (top.size() == 1 && top.get(0).directory && top.get(0).name.equalsIgnoreCase(stem))
                return innerChildren(n, top.get(0).id);
            return innerChildren(n, ZipSource.ROOT);
        }
        if (id.startsWith("i")) {
            int colon = id.indexOf(':');
            return innerChildren(zip(id, colon), id.substring(colon + 1));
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
        zips.clear(); opened.clear();
        if (first != null) throw first;
    }

    private List<ImportPlan.Entry> baseChildren(String id) throws IOException {
        List<ImportPlan.Entry> entries = base.children(id);
        if (entries == null) throw new IOException("Cannot read the folder");
        Set<String> folders = new HashSet<>();
        for (ImportPlan.Entry entry : entries) if (entry.directory) folders.add(entry.name.toLowerCase(Locale.ROOT));
        List<ImportPlan.Entry> out = new ArrayList<>();
        for (ImportPlan.Entry entry : entries) {
            if (entry.directory) { out.add(new ImportPlan.Entry("b" + entry.id, entry.name, true, -1)); continue; }
            String lower = entry.name.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".zip") && stem(entry.name).length() > 0) {
                if (folders.contains(stem(lower))) continue; // extracted beside it
                names.put(entry.id, entry.name);
                out.add(new ImportPlan.Entry("z" + entry.id, stem(entry.name), true, -1));
            } else {
                refuseArchive(entry.name, "");
                out.add(new ImportPlan.Entry("b" + entry.id, entry.name, false, entry.size));
            }
        }
        return out;
    }

    private List<ImportPlan.Entry> innerChildren(int n, String innerId) throws IOException {
        List<ImportPlan.Entry> out = new ArrayList<>();
        for (ImportPlan.Entry entry : zips.get(n).children(innerId)) {
            if (!entry.directory) {
                if (entry.name.toLowerCase(Locale.ROOT).endsWith(".zip"))
                    throw new IOException("“" + entry.name + "” is a ZIP inside a ZIP inside the pack, too deep to read. Extract the pack's ZIPs, then import the folder.");
                refuseArchive(entry.name, " inside one of the pack's ZIPs");
            }
            out.add(new ImportPlan.Entry("i" + n + ":" + entry.id, entry.name, entry.directory, entry.size));
        }
        return out;
    }

    private static void refuseArchive(String name, String where) throws IOException {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".7z") || lower.endsWith(".rar"))
            throw new IOException("“" + name + "”" + where + " is an archive this app can't open inside a pack. Extract it, then import the folder.");
    }

    /** Opens the base source's ZIP file zipId (once), returning its index. */
    private int open(String zipId, String name) throws IOException {
        Integer known = opened.get(zipId);
        if (known != null) return known;
        if (zips.size() >= MAX_ZIPS) throw new IOException("The pack holds more than " + MAX_ZIPS + " ZIPs.");
        FileChannel channel;
        if (base instanceof ZipSource) channel = ((ZipSource) base).openFile(zipId);
        else {
            SeekableByteChannel file = base.open(zipId);
            if (!(file instanceof FileChannel)) { file.close(); throw new IOException("Cannot read “" + name + "” directly. Copy the pack to device storage first."); }
            channel = (FileChannel) file;
        }
        ZipSource zip;
        try { zip = new ZipSource(channel, temp); }
        catch (IOException e) {
            channel.close();
            throw new IOException("“" + name + "” in the pack: " + e.getMessage(), e);
        }
        zips.add(zip); opened.put(zipId, zips.size() - 1);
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
