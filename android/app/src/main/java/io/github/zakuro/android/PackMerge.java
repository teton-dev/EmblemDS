package io.github.zakuro.android;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.*;

/**
 * Adding a texture pack to the one already installed. Two pictures clash when they replace the same texture: the runtime
 * (zakuro-gpu pack.rs) reads the hash from a picture's name, tex1_<width>x<height>_<hash>_<format>, and keeps the first
 * picture it finds for each hash, wherever it sits in the pack. Files not named that way (pack.json, pictures it maps by
 * name) clash only at the same path.
 */
final class PackMerge {
    /** The folder inside the pack that ExaltDS fills with mod layers' pictures; they are not part of the pack. */
    static final String LAYERS = ".exalt-layers";

    /** What a picture replaces: "h:" and its hash, or "p:" and its path (lower case) for anything else. */
    static String key(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        Long hash = nameHash(name);
        return hash != null ? String.format(Locale.ROOT, "h:%016X", hash) : "p:" + path.toLowerCase(Locale.ROOT);
    }

    /** pack.rs name_hash: tex1_, decimal width, x, decimal height, _, hex hash (0x allowed), _, a decimal, then anything. */
    static Long nameHash(String name) {
        if (!name.startsWith("tex1_")) return null;
        int at = digits(name, 5);
        if (at < 0 || at >= name.length() || name.charAt(at) != 'x') return null;
        at = digits(name, at + 1);
        if (at < 0 || at >= name.length() || name.charAt(at) != '_') return null;
        at++;
        if (name.startsWith("0x", at) || name.startsWith("0X", at)) at += 2;
        int end = at;
        while (end < name.length() && Character.digit(name.charAt(end), 16) >= 0 && name.charAt(end) < 128) end++;
        if (end == at) return null;
        java.math.BigInteger value = new java.math.BigInteger(name.substring(at, end), 16);
        if (value.bitLength() > 64) return null;
        long hash = value.longValue();
        if (end >= name.length() || name.charAt(end) != '_' || digits(name, end + 1) < 0) return null;
        return hash;
    }
    /** Index after the ASCII digits starting at from, or -1 when there are none. */
    private static int digits(String s, int from) {
        int at = from;
        while (at < s.length() && s.charAt(at) >= '0' && s.charAt(at) <= '9') at++;
        return at == from ? -1 : at;
    }

    /** Every file of an installed pack by key (the layers' pictures left out), as paths relative to the pack. */
    static Map<String, List<String>> installed(File pack) {
        Map<String, List<String>> keys = new HashMap<>();
        walk(pack, "", keys, 0);
        return keys;
    }
    private static void walk(File dir, String relative, Map<String, List<String>> keys, int depth) {
        File[] children = dir.listFiles();
        if (children == null || depth > 64) return;
        for (File child : children) {
            if (relative.isEmpty() && child.getName().equals(LAYERS)) continue;
            if (java.nio.file.Files.isSymbolicLink(child.toPath())) continue;
            String path = relative + child.getName();
            if (child.isDirectory()) walk(child, path + "/", keys, depth + 1);
            else keys.computeIfAbsent(key(path), k -> new ArrayList<>()).add(path);
        }
    }

    // ---- adding in place ----
    //
    // An add moves the staged pictures into the installed pack by renames, so it costs about as much as the new pictures:
    // the installed pack is never copied (a microSD card has no hard links, so a copy beside it meant copying all of it).
    // All or nothing still: a journal beside the pack, written before the first rename, lets recover() undo an add the app
    // did not live to finish, and renaming it to DONE is the commit point. Nothing reads a pack while its journal is there:
    // every texture operation, and every launch (GameImport.recover), recovers first.

    /**
     * Held through an add's renames and through recovery, so they never overlap. Taken before GameImport.POINTER_LOCK, never
     * inside it: the renames of a large add take seconds, and the UI thread takes POINTER_LOCK (Sidebar.hasPack).
     */
    static final Object LOCK = new Object();
    /** In the game's mods folder, beside the pack: the journal of an add being made, and of one made but not cleaned up. */
    static final String JOURNAL = "textures.adding", DONE = "textures.added";
    /** In the stage: the pictures an Overwrite took out of the pack, one numbered entry each, until the add is done. */
    private static final String DISPLACED = "displaced";
    private static final int MAGIC = 0x5A504131; // "ZPA1"

    /** What an add does, as its journal keeps it. Paths in it are relative ("" is the folder itself), with '/'. */
    static final class Add {
        final File stage; final String staged;
        /** pack paths of the pictures an Overwrite replaces; each goes to stage/displaced/<its index> */
        final List<String> removed;
        /** {staged path, pack path} of each file or folder moved in: the topmost ones the pack lacks */
        final List<String[]> placed;
        Add(File stage, String staged, List<String> removed, List<String[]> placed) {
            this.stage = stage; this.staged = staged; this.removed = removed; this.placed = placed;
        }
        File staged() { return at(stage, staged); }
    }

    /**
     * Adds the staged pack (a folder inside stage, on the pack's own storage) to parent/textures, or makes it the pack when
     * there is none. removed: pack paths of the installed pictures an Overwrite replaces (Skip: none). Files clash only by
     * key, so after those go no staged file may land on one already there: if one would, the pack changed since it was
     * inspected and nothing is changed. uncertain[0] is set when a failed add could not be undone either; its journal is
     * then kept for recover(), and the caller must keep the stage.
     */
    static void add(File parent, File stage, File staged, List<String> removed, GameImport.Mover move, boolean[] uncertain) throws IOException {
        File pack = new File(parent, "textures");
        Add add = new Add(stage, relative(stage, staged), new ArrayList<>(removed), place(staged, pack, removed));
        File journal = new File(parent, JOURNAL), done = new File(parent, DONE);
        // the caller recovers first (under LOCK), so a record here is one recovery could not put right
        if (exists(journal) || exists(done)) throw new IOException("An earlier texture import could not be undone: " + (exists(journal) ? journal : done));
        write(add, new File(parent, JOURNAL + ".tmp"), journal, move);
        try {
            File displaced = new File(stage, DISPLACED); GameImport.mkdir(displaced);
            for (int i = 0; i < add.removed.size(); i++) move.move(at(pack, add.removed.get(i)), new File(displaced, Integer.toString(i)));
            for (String[] p : add.placed) move.move(at(add.staged(), p[0]), at(pack, p[1]));
            move.move(journal, done); // the commit point
        } catch (IOException | RuntimeException e) {
            try { undo(add, pack, move); Files.delete(journal.toPath()); }
            catch (IOException | RuntimeException restore) { uncertain[0] = true; e.addSuppressed(restore); }
            throw e;
        }
        finish(parent, add);
    }

    /**
     * Puts right an add the app stopped in (closed, killed or switched off): undone when its journal is there, cleaned up
     * when it was made. Each step moves a file only from where it is to where it is not, so stopping in here too is safe.
     * stages: the folder adds make their stages in; a record naming a stage anywhere else is refused, as recovery deletes it.
     */
    static void recover(File parent, File stages, GameImport.Mover move) throws IOException {
        File journal = new File(parent, JOURNAL), done = new File(parent, DONE);
        Files.deleteIfExists(new File(parent, JOURNAL + ".tmp").toPath());
        if (exists(done)) { finish(parent, read(done, stages)); return; }
        if (!exists(journal)) return;
        Add add = read(journal, stages);
        undo(add, new File(parent, "textures"), move);
        Files.delete(journal.toPath());
        GameImport.remove(add.stage);
    }

    /** Drops an add's record without putting anything right: for removing the pack an add could not be put right in. */
    static void forget(File parent) throws IOException {
        for (String name : new String[]{JOURNAL + ".tmp", JOURNAL, DONE}) Files.deleteIfExists(new File(parent, name).toPath());
    }

    /** After the commit point: the displaced pictures and the stage go, then folders an Overwrite emptied, then the record. */
    private static void finish(File parent, Add add) throws IOException {
        GameImport.remove(add.stage);
        File pack = new File(parent, "textures");
        for (String path : add.removed) {
            for (File up = at(pack, path).getParentFile(); up != null && !up.equals(pack); up = up.getParentFile()) {
                String[] left = up.list();
                if (left == null || left.length > 0 || !up.delete()) break;
            }
        }
        Files.delete(new File(parent, DONE).toPath());
    }

    /** Back to the pack as it was, latest step first: each placed entry back into the stage, then each displaced picture back. */
    private static void undo(Add add, File pack, GameImport.Mover move) throws IOException {
        File staged = add.staged(), displaced = new File(add.stage, DISPLACED);
        for (int i = add.placed.size() - 1; i >= 0; i--) {
            File in = at(pack, add.placed.get(i)[1]), out = at(staged, add.placed.get(i)[0]);
            // still staged: not moved in yet (what is at its pack path, if anything, is an installed picture an Overwrite
            // had not taken out yet). Neither: nothing of the installed pack to restore.
            if (exists(out) || !exists(in)) continue;
            GameImport.mkdir(out.getParentFile());
            move.move(in, out);
        }
        for (int i = add.removed.size() - 1; i >= 0; i--) {
            File out = new File(displaced, Integer.toString(i)), in = at(pack, add.removed.get(i));
            if (!exists(out)) continue; // not moved yet
            if (exists(in)) throw new IOException("Cannot undo the texture import: " + in + " is in the way of the installed picture");
            move.move(out, in);
        }
    }

    /**
     * Where each staged entry goes: the topmost files and folders the pack lacks, matched by name as
     * GameImport.mergeTree matches them (a folder the pack has is merged into, whatever its case). The whole staged
     * folder when there is no pack.
     */
    static List<String[]> place(File staged, File pack, List<String> removed) throws IOException {
        List<String[]> placed = new ArrayList<>();
        if (!exists(pack)) { placed.add(new String[]{"", ""}); return placed; }
        if (!pack.isDirectory() || Files.isSymbolicLink(pack.toPath())) throw new IOException("The texture pack is not a folder: " + pack);
        place(staged, "", pack, "", new HashSet<>(removed), placed);
        return placed;
    }
    private static void place(File from, String fromPath, File into, String intoPath, Set<String> removed, List<String[]> placed) throws IOException {
        File[] children = from.listFiles();
        if (children == null) throw new IOException("Cannot read " + from);
        Arrays.sort(children);
        for (File child : children) {
            File old = named(into, child.getName(), intoPath, removed);
            String path = fromPath + child.getName();
            if (old == null) placed.add(new String[]{path, intoPath + child.getName()});
            else if (child.isDirectory() && old.isDirectory() && !Files.isSymbolicLink(old.toPath()))
                place(child, path + "/", old, intoPath + old.getName() + "/", removed, placed);
            else throw new IOException("The installed texture pack changed while importing (" + intoPath + old.getName() + " is there now). Import the pack again.");
        }
    }

    /**
     * The entry of dir called name, the same spelling first, else any case (mods made on Windows spell folders either way).
     * Entries at a path in skip (dir's path is dirPath) are left out.
     */
    static File named(File dir, String name, String dirPath, Set<String> skip) {
        String[] names = dir.list(); File same = null;
        if (names != null) for (String other : names) {
            if (skip.contains(dirPath + other)) continue;
            if (other.equals(name)) return new File(dir, other);
            if (same == null && other.equalsIgnoreCase(name)) same = new File(dir, other);
        }
        return same;
    }

    // ---- the journal ----
    /** Written beside, flushed, then renamed into place, so a journal is never half there. */
    private static void write(Add add, File temp, File journal, GameImport.Mover move) throws IOException {
        try {
            try (FileOutputStream file = new FileOutputStream(temp); DataOutputStream out = new DataOutputStream(new BufferedOutputStream(file))) {
                out.writeInt(MAGIC);
                out.writeUTF(add.stage.getAbsolutePath()); out.writeUTF(add.staged);
                out.writeInt(add.removed.size());
                for (String path : add.removed) out.writeUTF(path);
                out.writeInt(add.placed.size());
                for (String[] p : add.placed) { out.writeUTF(p[0]); out.writeUTF(p[1]); }
                out.flush(); file.getFD().sync();
            }
            move.move(temp, journal);
        } finally { Files.deleteIfExists(temp.toPath()); } // gone once renamed; else a journal never begun
    }
    /** A journal is read back as untrusted (it is on a card): its paths must stay inside the stage and the pack. */
    static Add read(File journal, File stages) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(journal)))) {
            if (in.readInt() != MAGIC) throw new IOException("Not a texture import journal");
            File stage = new File(in.readUTF());
            if (!stage.isAbsolute() || !stages.getAbsoluteFile().equals(stage.getParentFile())) throw new IOException("Bad stage path");
            String staged = checked(in.readUTF());
            List<String> removed = new ArrayList<>();
            for (int n = count(in); n > 0; n--) removed.add(checked(in.readUTF()));
            List<String[]> placed = new ArrayList<>();
            for (int n = count(in); n > 0; n--) placed.add(new String[]{checked(in.readUTF()), checked(in.readUTF())});
            if (in.read() != -1) throw new IOException("Trailing bytes");
            return new Add(stage, staged, removed, placed);
        } catch (IOException e) {
            String why = e instanceof EOFException ? "truncated" : e.getMessage();
            throw new IOException("The record of an interrupted texture import is damaged: " + journal + " (" + why + ")", e);
        }
    }
    private static int count(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > 1 << 24) throw new IOException("Bad count " + n);
        return n;
    }
    private static String checked(String path) throws IOException {
        if (path.startsWith("/") || path.endsWith("/") || path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0) throw new IOException("Bad path " + path);
        if (!path.isEmpty()) for (String part : path.split("/", -1))
            if (part.isEmpty() || part.equals(".") || part.equals("..")) throw new IOException("Bad path " + path);
        return path;
    }

    private static File at(File root, String path) { return path.isEmpty() ? root : new File(root, path); }
    private static String relative(File root, File inside) throws IOException {
        String path = root.toPath().relativize(inside.toPath()).toString().replace(File.separatorChar, '/');
        return checked(path);
    }
    private static boolean exists(File file) { return Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS); }
}
