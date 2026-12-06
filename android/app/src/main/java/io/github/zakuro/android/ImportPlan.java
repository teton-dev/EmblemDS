package io.github.zakuro.android;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.CRC32;

/** Read-only source inspection. No destination or staging directory exists here. */
final class ImportPlan {
    /** The most folders an import walks into below the picked one (ZipSource and the 7z extractor bound names by it too). */
    static final int MAX_DEPTH = 64;
    static final class Entry {
        final String id, name;
        final boolean directory;
        final long size;
        Entry(String id, String name, boolean directory, long size) {
            this.id = id; this.name = name; this.directory = directory; this.size = size;
        }
    }
    interface Source {
        List<Entry> children(String id) throws IOException;
        SeekableByteChannel open(String id) throws IOException;
        /** The document's bytes in order, for a reader that needs no seeking (a provider may serve a pipe, which open refuses). */
        default java.io.InputStream read(String id) throws IOException { return java.nio.channels.Channels.newInputStream(open(id)); }
    }
    static final class Item {
        final Entry source;
        final String destination;
        private final byte[] header;
        Item(Entry source, String destination) { this(source, destination, null); }
        private Item(Entry source, String destination, byte[] header) {
            this.source = source; this.destination = destination; this.header = header == null ? null : header.clone();
        }
        void checkHeader(SeekableByteChannel file) throws IOException {
            if (header != null && !Arrays.equals(header, read(file, 0, header.length)))
                throw new IOException("Source header changed: " + source.name);
        }
    }
    final String titleId;
    final Entry rom, code;
    final List<Item> files;
    final long bytes;
    private ImportPlan(String titleId, Entry rom, Entry code, List<Item> files, long bytes) {
        this.titleId = titleId; this.rom = rom; this.code = code;
        this.files = Collections.unmodifiableList(new ArrayList<>(files)); this.bytes = bytes;
    }
    /** The same plan with only the files keep accepts (a texture pack added without the pictures already installed). */
    ImportPlan only(java.util.function.Predicate<Item> keep) {
        List<Item> kept = new ArrayList<>(); long total = 0;
        for (Item item : files) if (keep.test(item)) { kept.add(item); total += item.source.size; }
        return new ImportPlan(titleId, rom, code, kept, total);
    }
    void checkDestination(File stage) throws IOException {
        String root = stage.getCanonicalPath() + File.separator;
        for (Item item : files) {
            if ((root + item.destination).getBytes(StandardCharsets.UTF_8).length >= 4096)
                throw new IOException("Import path is too long: " + item.source.name);
        }
    }
    static void safeName(String name) throws IOException {
        if (name == null || name.isEmpty() || name.equals(".") || name.equals("..")
                || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0
                || name.getBytes(StandardCharsets.UTF_8).length > 255)
            throw new IOException("Unsafe or unsupported document name");
        if (windowsReserved(name)) throw new IOException("Unsupported document name (reserved on Windows): " + name);
    }
    private static final java.util.regex.Pattern RESERVED = java.util.regex.Pattern.compile("(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(\\..*)?");
    /** Whether Windows refuses name for a file or folder (CON, aux.txt...): a pack holding one can't be copied to a PC. */
    static boolean windowsReserved(String name) { return RESERVED.matcher(name).matches(); }
    private static final class Scan {
        final boolean includeTextures;
        Scan(boolean includeTextures) { this.includeTextures = includeTextures; }
        final List<Entry> roms = new ArrayList<>(), libraries = new ArrayList<>();
        final List<Item> assets = new ArrayList<>();
        int documents, textures, sysdata;
        void walk(Source source, String id, String kind, String relative, Set<String> ancestors, int depth) throws IOException {
            if (id == null || id.isEmpty() || depth > MAX_DEPTH || !ancestors.add(id)) throw new IOException("Folder nesting or cycle limit");
            try {
                List<Entry> entries = source.children(id);
                if (entries == null) throw new IOException("Cannot read selected folder");
                Set<String> names = new HashSet<>();
                for (Entry entry : entries) {
                    if (++documents > 200000) throw new IOException("Too many documents");
                    safeName(entry.name);
                    if (entry.id == null || entry.id.isEmpty()) throw new IOException("Missing document ID");
                    String lower = entry.name.toLowerCase(Locale.ROOT);
                    if (!names.add(lower)) throw new IOException("Duplicate document name: " + entry.name);
                    String path = relative + entry.name;
                    if (entry.directory) {
                        if (kind.equals("mod")) {
                            if (lower.equals("romfs") || lower.equals("romfs_ext")) walk(source, entry.id, "romfs", lower + "/", ancestors, depth + 1);
                            else if (lower.equals("exefs")) walk(source, entry.id, "mod", "", ancestors, depth + 1);
                        } else if (kind.isEmpty() && lower.equals("textures")) {
                            if (!includeTextures) continue;
                            if (++textures > 1) throw new IOException("Multiple textures folders. Select one game's build folder.");
                            walk(source, entry.id, "textures", "", ancestors, depth + 1);
                        } else if (kind.isEmpty() && lower.equals("sysdata")) {
                            if (++sysdata > 1) throw new IOException("Multiple sysdata folders. Select one game's build folder.");
                            walk(source, entry.id, "sysdata", "", ancestors, depth + 1);
                        } else walk(source, entry.id, kind, kind.isEmpty() ? "" : path + "/", ancestors, depth + 1);
                    } else if (kind.equals("romfs")) assets.add(new Item(entry, path));
                    else if (kind.equals("mod")) {
                        if (lower.equals("code.ips") || lower.equals("code.bps") || lower.equals("code.bin") || lower.equals("exheader.bin")) assets.add(new Item(entry, lower));
                    } else if (kind.equals("textures")) {
                        if (lower.endsWith(".png") || lower.equals("pack.json")) assets.add(new Item(entry, "textures/" + path));
                    } else if (kind.equals("sysdata")) {
                        if (relative.isEmpty() && (lower.equals("shared_font.bin") || lower.equals("cfl_res.dat")))
                            assets.add(new Item(entry, "sysdata/" + (lower.equals("cfl_res.dat") ? "CFL_Res.dat" : "shared_font.bin")));
                    } else if (lower.endsWith(".3ds") || lower.endsWith(".cci") || lower.endsWith(".cxi")) {
                        roms.add(entry);
                        if (roms.size() > 1) throw new IOException("Multiple games found. Select just one game's build folder.");
                    } else if (lower.equals("title.so")) libraries.add(entry);
                }
            } finally { ancestors.remove(id); }
        }
    }
    static ImportPlan inspect(Source source, String rootId) throws IOException {
        return inspect(source, rootId, true);
    }
    static ImportPlan inspect(Source source, String rootId, boolean includeTextures) throws IOException {
        Scan scan = new Scan(includeTextures); scan.walk(source, rootId, "", "", new HashSet<>(), 0);
        if (scan.roms.size() != 1) throw new IOException("No game found. Choose a folder with one decrypted .3ds, .cci or .cxi game.");
        if (scan.libraries.isEmpty()) throw new IOException("Missing Android ARM64 title.so. Choose the built game's folder.");
        int pngs = 0;
        for (Item item : scan.assets) if (item.destination.toLowerCase(Locale.ROOT).endsWith(".png")) pngs++;
        if (pngs == 0) scan.assets.removeIf(item -> item.destination.startsWith("textures/"));
        Entry rom = scan.roms.get(0), code = null;
        String title;
        try (SeekableByteChannel file = source.open(rom.id)) {
            rom = sized(rom, file); title = title(file);
        }
        String incompatible = null;
        for (Entry candidate : scan.libraries) {
            try (SeekableByteChannel file = source.open(candidate.id)) {
                Entry sized = sized(candidate, file);
                if (!arm64(file)) continue;
                try { NativeLibrary.inspect(file).requireCompatible(); }
                catch (IOException e) { incompatible = e.getMessage(); continue; }
                if (code != null) throw new IOException("Multiple ARM64 title.so files. Select one Android build.");
                code = sized;
            }
        }
        if (code == null) throw new IOException(incompatible != null ? incompatible : "No valid ARM64 title.so found. A desktop build cannot be used on Android.");
        List<Item> files = new ArrayList<>();
        files.add(new Item(rom, "game/game.3ds")); files.add(new Item(code, "code/title.so"));
        for (Item asset : scan.assets) {
            try (SeekableByteChannel file = source.open(asset.source.id)) {
                Entry entry = sized(asset.source, file);
                if (entry.size == 0) throw new IOException("Empty import file: " + entry.name);
                byte[] header = null;
                if (asset.destination.toLowerCase(Locale.ROOT).endsWith(".png")) header = png(file, entry.name);
                else read(file, 0, 1);
                String destination = asset.destination.startsWith("textures/")
                        ? "data/mods/" + title + "/" + asset.destination : "data/" + asset.destination;
                files.add(new Item(entry, destination, header));
            }
        }
        long total = 0;
        try { for (Item file : files) total = Math.addExact(total, file.source.size); }
        catch (ArithmeticException e) { throw new IOException("Import is too large", e); }
        return new ImportPlan(title, rom, code, files, total);
    }
    static ImportPlan nativeCode(Source source, Entry entry, String titleId) throws IOException {
        try (SeekableByteChannel file = source.open(entry.id)) {
            Entry code = sized(entry, file);
            NativeLibrary.inspect(file).requireCompatible();
            return new ImportPlan(titleId, null, code, Collections.singletonList(new Item(code, "code/title.so")), code.size);
        }
    }
    static ImportPlan texturePack(Source source, String rootId, String titleId) throws IOException {
        Scan scan = new Scan(true); scan.walk(source, rootId, "textures", "", new HashSet<>(), 0);
        List<Item> files = new ArrayList<>(); long total = 0; boolean hasPng = false;
        // A picture named for a texture twice, same size (a pack's ZIPs kept beside the folder extracted from them) is
        // copied once: the runtime keeps one picture per texture anyway (PackMerge), so the second is only a copy.
        Set<String> pictures = new HashSet<>();
        for (Item item : scan.assets) {
            try (SeekableByteChannel file = source.open(item.source.id)) {
                Entry entry = sized(item.source, file); byte[] header = null;
                if (PackMerge.nameHash(entry.name) != null && !pictures.add(entry.name.toLowerCase(Locale.ROOT) + "/" + entry.size)) continue;
                if (item.destination.toLowerCase(Locale.ROOT).endsWith(".png")) { header = png(file, entry.name); hasPng = true; }
                else read(file, 0, 1);
                files.add(new Item(entry, "data/mods/" + titleId + "/" + item.destination, header));
                try { total = Math.addExact(total, entry.size); }
                catch (ArithmeticException e) { throw new IOException("Texture pack is too large", e); }
            }
        }
        if (!hasPng) throw new IOException("No PNG images found. Select the texture pack's folder or ZIP.");
        return new ImportPlan(titleId, null, null, files, total);
    }
    /** A Luma3DS/Citra mod folder: its romfs and romfs_ext trees and code patches, laid over the game at launch. */
    static ImportPlan romfsMod(Source source, String rootId, String titleId) throws IOException {
        return romfsMod(source, rootId, "", titleId);
    }
    private static boolean modMarker(Entry entry) {
        String lower = entry.name.toLowerCase(Locale.ROOT);
        return entry.directory ? lower.equals("romfs") || lower.equals("romfs_ext") || lower.equals("exefs")
                : lower.equals("code.ips") || lower.equals("code.bps") || lower.equals("code.bin") || lower.equals("exheader.bin");
    }
    /**
     * The folder that holds the mod when the user picked it or a folder above it: the picked folder itself when it holds
     * romfs/exefs/code files, else the shallowest folder below it that does (luma/titles/ID, load/mods/ID, a wrapper from a ZIP).
     * A folder named for another game's title id is skipped; several candidates are refused rather than guessed.
     */
    private static String modRoot(Source source, String rootId, String titleId) throws IOException {
        List<String[]> level = new ArrayList<>(); level.add(new String[]{rootId, ""});
        boolean other = false, zip = false; int visited = 0;
        for (int depth = 0; depth <= 6 && !level.isEmpty(); depth++) {
            List<String[]> found = new ArrayList<>(), next = new ArrayList<>();
            for (String[] folder : level) {
                if (++visited > 5000) throw new IOException("Folder nesting or cycle limit");
                List<Entry> entries = source.children(folder[0]);
                if (entries == null) throw new IOException("Cannot read selected folder");
                boolean marked = false;
                for (Entry entry : entries) {
                    safeName(entry.name);
                    if (entry.id == null || entry.id.isEmpty()) throw new IOException("Missing document ID");
                    if (modMarker(entry)) marked = true;
                    else if (!entry.directory && entry.name.toLowerCase(Locale.ROOT).endsWith(".zip")) zip = true;
                }
                if (marked) {
                    if (folder[1].matches("(?i)[0-9a-f]{16}") && !folder[1].equalsIgnoreCase(titleId)) other = true;
                    else found.add(folder);
                } else for (Entry entry : entries) if (entry.directory) next.add(new String[]{entry.id, entry.name});
            }
            if (found.size() > 1) {
                List<String[]> named = new ArrayList<>();
                for (String[] folder : found) if (folder[1].equalsIgnoreCase(titleId)) named.add(folder);
                if (named.size() == 1) return named.get(0)[0];
                throw new IOException("Several mods found in this folder. Select just one mod's folder.");
            }
            if (found.size() == 1) return found.get(0)[0];
            level = next;
        }
        if (other) throw new IOException("This folder only has mods for other games, not game " + titleId + ".");
        throw new IOException(zip ? "No romfs folder or code patch found. If the mod is in a ZIP inside this folder, import that ZIP."
                : "No romfs folder or code patch found. Select the mod's folder that contains them.");
    }
    /** rootName is the picked folder's name: a folder that is itself romfs or romfs_ext is taken as that tree. */
    static ImportPlan romfsMod(Source source, String rootId, String rootName, String titleId) throws IOException {
        Scan scan = new Scan(false); String lowerRoot = rootName == null ? "" : rootName.toLowerCase(Locale.ROOT);
        boolean tree = lowerRoot.equals("romfs") || lowerRoot.equals("romfs_ext");
        if (tree) scan.walk(source, rootId, "romfs", lowerRoot + "/", new HashSet<>(), 0);
        else scan.walk(source, modRoot(source, rootId, titleId), "mod", "", new HashSet<>(), 0);
        if (scan.assets.isEmpty()) throw new IOException("No romfs folder or code patch found. Select the mod's folder that contains them.");
        Set<String> seen = new HashSet<>();
        for (Item item : scan.assets) if (!seen.add(item.destination)) throw new IOException("The mod has " + item.destination + " twice (folder and exefs). Keep one.");
        List<Item> files = new ArrayList<>(); long total = 0;
        for (Item item : scan.assets) {
            try (SeekableByteChannel file = source.open(item.source.id)) {
                Entry entry = sized(item.source, file);
                files.add(new Item(entry, "data/mods/" + titleId + "/" + item.destination));
                try { total = Math.addExact(total, entry.size); }
                catch (ArithmeticException e) { throw new IOException("Mod is too large", e); }
            }
        }
        return new ImportPlan(titleId, null, null, files, total);
    }
    private static Entry sized(Entry entry, SeekableByteChannel file) throws IOException {
        long size = file.size();
        if (size < 0 || (entry.size >= 0 && entry.size != size)) throw new IOException("Source file changed: " + entry.name);
        return new Entry(entry.id, entry.name, false, size);
    }
    static byte[] read(SeekableByteChannel file, long offset, int count) throws IOException {
        if (offset < 0 || offset > file.size() || count > file.size() - offset) throw new IOException("Truncated source file");
        ByteBuffer buffer = ByteBuffer.allocate(count); file.position(offset);
        while (buffer.hasRemaining()) {
            int n = file.read(buffer);
            if (n < 0) throw new IOException("Truncated source file");
            if (n == 0) throw new IOException("Cannot read source file");
        }
        return buffer.array();
    }
    private static long little(byte[] bytes, int offset, int count) {
        long value = 0; for (int i = 0; i < count; i++) value |= (bytes[offset + i] & 255L) << (8 * i); return value;
    }
    private static boolean fits(long offset, long size, long limit) { return offset >= 0 && size >= 0 && offset <= limit && size <= limit - offset; }
    static String title(SeekableByteChannel file) throws IOException {
        byte[] header = read(file, 0, 512);
        long base = 0, limit = file.size();
        if (little(header, 0x100, 4) == 0x4453434eL) {
            base = little(header, 0x120, 4) * 512;
            long size = little(header, 0x124, 4) * 512;
            if (base < 512 || size < 512 || !fits(base, size, limit)) throw new IOException("Invalid or truncated cartridge partition");
            header = read(file, base, 512); limit = size;
        }
        if (little(header, 0x100, 4) != 0x4843434eL) throw new IOException("Expected an original decrypted NCSD/NCCH game");
        long content = little(header, 0x104, 4) * 512;
        if (content < 0x800 || content > limit) throw new IOException("Game file is truncated or has an invalid size");
        if ((header[0x18f] & 4) == 0) throw new IOException("Game is encrypted. Decrypt your dump before adding it.");
        long exheader = little(header, 0x180, 4);
        if (exheader < 0x400 || !fits(0x200, exheader, content)) throw new IOException("Game has a missing or truncated executable header");
        for (int offset : new int[]{0x1a0, 0x1b0}) {
            long start = little(header, offset, 4) * 512, size = little(header, offset + 4, 4) * 512;
            if (size != 0 && (start < 512 || !fits(start, size, content))) throw new IOException("Invalid game filesystem bounds");
        }
        long executable = little(header, 0x1a0, 4) * 512, executableSize = little(header, 0x1a4, 4) * 512;
        if (executable < 0x200 + exheader || executableSize < 512) throw new IOException("Game has no valid executable filesystem");
        byte[] entries = read(file, base + executable, 512);
        boolean code = false;
        for (int at = 0; at < 10 * 16; at += 16) {
            if (entries[at] == '.' && entries[at + 1] == 'c' && entries[at + 2] == 'o'
                    && entries[at + 3] == 'd' && entries[at + 4] == 'e'
                    && entries[at + 5] == 0 && entries[at + 6] == 0 && entries[at + 7] == 0) {
                long offset = little(entries, at + 8, 4), size = little(entries, at + 12, 4);
                if (code || size == 0 || !fits(512 + offset, size, executableSize)) throw new IOException("Game executable is missing, duplicated or truncated");
                code = true;
            }
        }
        if (!code) throw new IOException("Game has no executable .code file");
        long id = little(header, 0x118, 8);
        if (id == 0) throw new IOException("Game has no title ID");
        return String.format(Locale.ROOT, "%016X", id);
    }
    static boolean arm64(SeekableByteChannel file) throws IOException {
        if (file.size() < 64) return false;
        byte[] h = read(file, 0, 64);
        return h[0] == 127 && h[1] == 'E' && h[2] == 'L' && h[3] == 'F'
                && h[4] == 2 && h[5] == 1 && h[16] == 3 && h[17] == 0 && (h[18] & 255) == 183 && h[19] == 0;
    }
    static byte[] png(SeekableByteChannel file, String name) throws IOException {
        byte[] first = read(file, 0, 33), signature = {(byte)137, 80, 78, 71, 13, 10, 26, 10};
        for (int i = 0; i < signature.length; i++) if (first[i] != signature[i]) throw new IOException("Invalid PNG: " + name);
        // Metadata chunks before IHDR (an iTXt or tIME in three of Fates' combined HD pack's pictures) are passed over,
        // as Citra and the runtime (pack.rs png_from_header) read them; any other chunk before IHDR is refused.
        long ihdr = 8, length = file.size();
        while (true) {
            byte[] chunk = read(file, ihdr, 8);
            if (ByteBuffer.wrap(chunk).getInt(4) == 0x49484452) break;
            long size = Integer.toUnsignedLong(ByteBuffer.wrap(chunk).getInt());
            for (int i = 4; i < 8; i++) if (!((chunk[i] >= 'A' && chunk[i] <= 'Z') || (chunk[i] >= 'a' && chunk[i] <= 'z')))
                throw new IOException("Invalid PNG header: " + name);
            if (chunk[4] < 'a' || !fits(ihdr + 8, size + 4 + 25, length)) throw new IOException("Invalid PNG header: " + name);
            ihdr += size + 12;
        }
        byte[] header = new byte[33];
        System.arraycopy(signature, 0, header, 0, 8); System.arraycopy(read(file, ihdr, 25), 0, header, 8, 25);
        ByteBuffer bytes = ByteBuffer.wrap(header);
        CRC32 crc = new CRC32(); crc.update(header, 12, 17);
        if (bytes.getInt(8) != 13 || bytes.getInt(12) != 0x49484452 || bytes.getInt(16) <= 0 || bytes.getInt(20) <= 0
                || Integer.toUnsignedLong(bytes.getInt(29)) != crc.getValue()) throw new IOException("Invalid PNG header: " + name);
        int depth = header[24] & 255, color = header[25] & 255;
        boolean validDepth = color == 0 ? (depth == 1 || depth == 2 || depth == 4 || depth == 8 || depth == 16)
                : color == 3 ? (depth == 1 || depth == 2 || depth == 4 || depth == 8)
                : (color == 2 || color == 4 || color == 6) && (depth == 8 || depth == 16);
        if (!validDepth || header[26] != 0 || header[27] != 0 || (header[28] != 0 && header[28] != 1))
            throw new IOException("Unsupported PNG header: " + name);
        long at = ihdr + 25; int chunks = 0;
        boolean data = false, seenIdat = false, dataEnded = false, palette = false;
        ByteBuffer buffer = ByteBuffer.allocate(65536);
        while (at < length && ++chunks <= 100000) {
            byte[] chunk = read(file, at, 8);
            long size = Integer.toUnsignedLong(ByteBuffer.wrap(chunk).getInt());
            int type = ByteBuffer.wrap(chunk).getInt(4);
            if (size > Integer.MAX_VALUE || !fits(at + 8, size + 4, length)) throw new IOException("Truncated PNG chunk: " + name);
            for (int i = 4; i < 8; i++) if (!((chunk[i] >= 'A' && chunk[i] <= 'Z') || (chunk[i] >= 'a' && chunk[i] <= 'z')))
                throw new IOException("Invalid PNG chunk name: " + name);
            if (chunk[6] < 'A' || chunk[6] > 'Z') throw new IOException("Invalid PNG reserved chunk flag: " + name);
            if (type == 0x49484452 || (chunk[4] >= 'A' && chunk[4] <= 'Z'
                    && type != 0x504c5445 && type != 0x49444154 && type != 0x49454e44))
                throw new IOException("Invalid PNG structure: " + name);
            if (type == 0x504c5445) {
                if (palette || seenIdat || size == 0 || size > 768 || size % 3 != 0 || color == 0 || color == 4
                        || (color == 3 && size / 3 > (1 << depth)))
                    throw new IOException("Invalid PNG palette: " + name);
                palette = true;
            }
            if (type == 0x49444154) {
                if (dataEnded || (color == 3 && !palette)) throw new IOException("Invalid PNG image data order: " + name);
                seenIdat = true;
                if (size > 0) data = true;
            } else if (seenIdat) dataEnded = true;
            crc.reset(); crc.update(chunk, 4, 4); file.position(at + 8);
            long remaining = size;
            while (remaining > 0) {
                buffer.clear(); buffer.limit((int)Math.min(buffer.capacity(), remaining));
                int n = file.read(buffer);
                if (n <= 0) throw new IOException("Cannot read PNG data: " + name);
                crc.update(buffer.array(), 0, n); remaining -= n;
            }
            long expected = Integer.toUnsignedLong(ByteBuffer.wrap(read(file, at + 8 + size, 4)).getInt());
            if (crc.getValue() != expected) throw new IOException("Invalid PNG chunk checksum: " + name);
            at += size + 12;
            if (type == 0x49454e44) {
                // Bytes after IEND are left alone, as PNG readers do (the runtime's included): some packs ship files
                // whose IEND is written twice (Awakening HD on GameBanana), and they draw correctly.
                if (!data || size != 0) throw new IOException("Incomplete PNG image: " + name);
                // the file's own first bytes, which checkHeader compares to see that the source did not change
                return first;
            }
        }
        throw new IOException("PNG has no complete image data/end: " + name);
    }
}
