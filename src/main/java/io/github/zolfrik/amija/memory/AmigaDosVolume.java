/*
 * AmiJa - a cycle-exact Amiga emulator in Java.
 * Copyright (C) 2026 zolfrik
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package io.github.zolfrik.amija.memory;

import java.io.IOException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * An existing OFS/FFS volume (DOS\0 to DOS\3, 512-byte blocks) read and extended in place:
 * paths are looked up, files read, and a new file added to a directory, with its blocks
 * taken from the bitmap. Directory caches (DOS\4, DOS\5), long names (DOS\6, DOS\7) and
 * other filesystems are refused, as is a volume whose bitmap is not marked valid, since
 * then the allocation cannot be trusted.
 */
public final class AmigaDosVolume {

    /** Block access relative to the start of the volume. */
    public interface Blocks {
        void read(long block, byte[] dst);
        void write(long block, byte[] src);
    }

    public static final int BSIZE = 512;
    private static final int LONGS = BSIZE / 4;
    private static final int HT_SIZE = LONGS - 56;           // 72 hash slots
    private static final int T_HEADER = 2, T_DATA = 8, T_LIST = 16;
    private static final int ST_ROOT = 1, ST_USERDIR = 2, ST_FILE = -3;
    private static final int OFS_DATA = BSIZE - 24;

    private final Blocks io;
    private final long numBlocks;
    private final int reserved;
    private final int dosType;
    private final int root;

    private AmigaDosVolume(Blocks io, long numBlocks, int reserved, int dosType, int root) {
        this.io = io;
        this.numBlocks = numBlocks;
        this.reserved = reserved;
        this.dosType = dosType;
        this.root = root;
    }

    /** The volume on a partition of a hard file. */
    public static AmigaDosVolume open(HardFile hf, HardFile.Partition p) throws IOException {
        if (p.sizeBlock * 4 != BSIZE) throw new IOException("block size " + p.sizeBlock * 4);
        long perCyl = (long) p.surfaces * p.blocksPerTrack;
        long start = p.lowCyl * perCyl * BSIZE;
        long blocks = (p.highCyl - p.lowCyl + 1L) * perCyl;
        if (start + blocks * BSIZE > hf.sizeBytes()) {
            blocks = (hf.sizeBytes() - start) / BSIZE;
        }
        Blocks io = new Blocks() {
            @Override public void read(long block, byte[] dst) { hf.read(start + block * BSIZE, dst, 0, BSIZE); }
            @Override public void write(long block, byte[] src) { hf.write(start + block * BSIZE, src, 0, BSIZE); }
        };
        return open(io, blocks, p.reserved);
    }

    /** The volume on {@code numBlocks} blocks, {@code reserved} of them boot blocks. */
    public static AmigaDosVolume open(Blocks io, long numBlocks, int reserved) throws IOException {
        if (numBlocks < reserved + 2) throw new IOException("volume too small");
        byte[] boot = new byte[BSIZE];
        io.read(0, boot);
        int dosType = l(boot, 0);
        if ((dosType & 0xFFFFFF00) != 0x444F5300 || (dosType & 0xFF) > 3) {
            throw new IOException("not an OFS/FFS volume (" + HardFile.dosTypeString(dosType) + ")");
        }
        long guess = (numBlocks - 1 + reserved) / 2;
        byte[] b = new byte[BSIZE];
        for (long candidate : new long[] {guess, guess + 1, guess - 1, numBlocks / 2}) {
            if (candidate < reserved || candidate >= numBlocks) continue;
            io.read(candidate, b);
            if (l(b, 0) == T_HEADER && l(b, BSIZE - 4) == ST_ROOT && l(b, 12) == HT_SIZE
                    && checksumOk(b, 20)) {
                return new AmigaDosVolume(io, numBlocks, reserved, dosType, (int) candidate);
            }
        }
        throw new IOException("root block not found");
    }

    public int dosType() { return dosType; }

    public int rootBlock() { return root; }

    /** True when the bitmap is marked valid (the filesystem closed it). */
    public boolean bitmapValid() {
        return l(block(root), BSIZE - 200) == -1;
    }

    /** The volume's name. */
    public String name() {
        return bstr(block(root), BSIZE - 80);
    }

    /**
     * The header block of the entry at {@code path} ("Devs/Monitors/AmiJa", case ignored),
     * the root for an empty path, or -1 when it does not exist.
     */
    public int find(String path) {
        int dir = root;
        for (String part : path.split("/")) {
            if (part.isEmpty()) continue;
            if (!isDirectory(dir)) return -1;
            dir = lookup(dir, part);
            if (dir < 0) return -1;
        }
        return dir;
    }

    public boolean isDirectory(int header) {
        int type = l(block(header), BSIZE - 4);
        return type == ST_ROOT || type == ST_USERDIR;
    }

    public boolean isFile(int header) {
        return l(block(header), BSIZE - 4) == ST_FILE;
    }

    /** The names in a directory. */
    public List<String> list(int dir) {
        List<String> names = new ArrayList<>();
        byte[] d = block(dir);
        for (int i = 0; i < HT_SIZE; i++) {
            int h = l(d, 24 + 4 * i);
            for (int guard = 0; h != 0 && guard < 10000; guard++) {
                byte[] e = block(h);
                names.add(bstr(e, BSIZE - 80));
                h = l(e, BSIZE - 16);
            }
        }
        return names;
    }

    /** The content of a file. */
    public byte[] readFile(int header) throws IOException {
        byte[] h = block(header);
        if (l(h, BSIZE - 4) != ST_FILE) throw new IOException("not a file");
        int size = l(h, BSIZE - 188);
        if (size < 0) throw new IOException("bad file size");
        byte[] out = new byte[size];
        int pos = 0;
        byte[] table = h;
        byte[] data = new byte[BSIZE];
        for (int guard = 0; pos < size && guard < 1 << 20; guard++) {
            int count = l(table, 8);
            for (int j = 0; j < count && pos < size; j++) {
                int blk = l(table, BSIZE - 204 - 4 * j);
                checkBlock(blk);
                io.read(blk, data);
                int off = ffs() ? 0 : 24;
                int n = ffs() ? BSIZE : Math.min(l(data, 12), OFS_DATA);
                n = Math.min(n, size - pos);
                System.arraycopy(data, off, out, pos, n);
                pos += n;
            }
            int ext = l(table, BSIZE - 8);
            if (pos >= size || ext == 0) break;
            checkBlock(ext);
            table = block(ext);
        }
        if (pos < size) throw new IOException("file truncated");
        return out;
    }

    /**
     * Adds the file {@code name} holding {@code data} to the directory {@code dir}.
     *
     * @throws IOException when the bitmap is not valid, the name exists, or the volume is full
     */
    public void addFile(int dir, String name, byte[] data) throws IOException {
        if (!bitmapValid()) throw new IOException("the bitmap is not marked valid");
        if (!isDirectory(dir)) throw new IOException("not a directory");
        byte[] nameBytes = name.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        if (nameBytes.length == 0 || nameBytes.length > 30 || name.contains("/") || name.contains(":")) {
            throw new IOException("bad name: " + name);
        }
        if (lookup(dir, name) >= 0) throw new IOException(name + " exists");

        int perBlock = ffs() ? BSIZE : OFS_DATA;
        int dataBlocks = (data.length + perBlock - 1) / perBlock;
        int extBlocks = dataBlocks <= HT_SIZE ? 0 : (dataBlocks - 1) / HT_SIZE;
        Bitmap bitmap = new Bitmap();
        int[] blocks = bitmap.allocate(1 + extBlocks + dataBlocks, dir);
        int header = blocks[0];
        int[] ext = new int[extBlocks];
        System.arraycopy(blocks, 1, ext, 0, extBlocks);
        int[] dataAt = new int[dataBlocks];
        System.arraycopy(blocks, 1 + extBlocks, dataAt, 0, dataBlocks);

        // Data blocks.
        for (int j = 0; j < dataBlocks; j++) {
            byte[] b = new byte[BSIZE];
            int from = j * perBlock;
            int n = Math.min(perBlock, data.length - from);
            if (ffs()) {
                System.arraycopy(data, from, b, 0, n);
            } else {
                put(b, 0, T_DATA);
                put(b, 4, header);
                put(b, 8, j + 1);
                put(b, 12, n);
                put(b, 16, j + 1 < dataBlocks ? dataAt[j + 1] : 0);
                System.arraycopy(data, from, b, 24, n);
                checksum(b, 20);
            }
            io.write(dataAt[j], b);
        }
        // Header and extension blocks: each holds up to 72 data block pointers.
        int[] date = now();
        for (int t = 0; t <= extBlocks; t++) {
            byte[] b = new byte[BSIZE];
            int self = t == 0 ? header : ext[t - 1];
            int first = t * HT_SIZE;
            int count = Math.min(HT_SIZE, dataBlocks - first);
            put(b, 0, t == 0 ? T_HEADER : T_LIST);
            put(b, 4, self);
            put(b, 8, count);
            for (int j = 0; j < count; j++) put(b, BSIZE - 204 - 4 * j, dataAt[first + j]);
            put(b, BSIZE - 8, t < extBlocks ? ext[t] : 0);
            put(b, BSIZE - 4, ST_FILE);
            if (t == 0) {
                put(b, 16, dataBlocks > 0 ? dataAt[0] : 0);
                put(b, BSIZE - 188, data.length);
                put(b, BSIZE - 92, date[0]);
                put(b, BSIZE - 88, date[1]);
                put(b, BSIZE - 84, date[2]);
                b[BSIZE - 80] = (byte) nameBytes.length;
                System.arraycopy(nameBytes, 0, b, BSIZE - 79, nameBytes.length);
                put(b, BSIZE - 12, dir);
            } else {
                put(b, BSIZE - 12, header);
            }
            checksum(b, 20);
            io.write(self, b);
        }
        bitmap.write();

        // Linked into the directory last: the head of its hash chain.
        byte[] d = block(dir);
        int slot = 24 + 4 * hash(name);
        byte[] h = block(header);
        put(h, BSIZE - 16, l(d, slot));
        checksum(h, 20);
        io.write(header, h);
        put(d, slot, header);
        put(d, BSIZE - 92, date[0]);
        put(d, BSIZE - 88, date[1]);
        put(d, BSIZE - 84, date[2]);
        checksum(d, 20);
        io.write(dir, d);
        if (dir != root) {
            byte[] r = block(root);
            put(r, BSIZE - 40, date[0]);
            put(r, BSIZE - 36, date[1]);
            put(r, BSIZE - 32, date[2]);
            checksum(r, 20);
            io.write(root, r);
        }
    }

    // =========================================================================

    /** The bitmap: one bit per block after the boot blocks, set = free. */
    private final class Bitmap {
        private final List<Integer> where = new ArrayList<>();
        private final List<byte[]> maps = new ArrayList<>();
        private final boolean[] dirty;

        Bitmap() throws IOException {
            byte[] r = block(root);
            long bits = numBlocks - reserved;
            int needed = (int) ((bits + (LONGS - 1) * 32L - 1) / ((LONGS - 1) * 32L));
            for (int i = 0; i < 25 && where.size() < needed; i++) {
                int b = l(r, BSIZE - 196 + 4 * i);
                if (b == 0) break;
                where.add(b);
            }
            int ext = l(r, BSIZE - 96);
            for (int guard = 0; ext != 0 && where.size() < needed && guard < 10000; guard++) {
                checkBlock(ext);
                byte[] e = block(ext);
                for (int i = 0; i < LONGS - 1 && where.size() < needed; i++) {
                    int b = l(e, 4 * i);
                    if (b == 0) break;
                    where.add(b);
                }
                ext = l(e, BSIZE - 4);
            }
            if (where.size() < needed) throw new IOException("bitmap incomplete");
            for (int b : where) {
                checkBlock(b);
                byte[] m = block(b);
                if (!checksumOk(m, 0)) throw new IOException("bitmap block " + b + " corrupt");
                maps.add(m);
            }
            dirty = new boolean[maps.size()];
        }

        boolean free(long block) {
            long i = block - reserved;
            byte[] m = maps.get((int) (i / ((LONGS - 1) * 32L)));
            int bit = (int) (i % ((LONGS - 1) * 32L));
            return (l(m, 4 + 4 * (bit / 32)) & (1 << (bit % 32))) != 0;
        }

        void take(long block) {
            long i = block - reserved;
            int page = (int) (i / ((LONGS - 1) * 32L));
            byte[] m = maps.get(page);
            int bit = (int) (i % ((LONGS - 1) * 32L));
            int off = 4 + 4 * (bit / 32);
            put(m, off, l(m, off) & ~(1 << (bit % 32)));
            dirty[page] = true;
        }

        /** {@code count} free blocks, the first ones after {@code near}, wrapping around. */
        int[] allocate(int count, int near) throws IOException {
            int[] out = new int[count];
            int found = 0;
            long span = numBlocks - reserved;
            for (long k = 0; k < span && found < count; k++) {
                long b = reserved + (near - reserved + 1 + k) % span;
                if (b == root) continue;
                if (free(b)) {
                    take(b);
                    out[found++] = (int) b;
                }
            }
            if (found < count) throw new IOException("volume full");
            return out;
        }

        void write() {
            for (int i = 0; i < maps.size(); i++) {
                if (!dirty[i]) continue;
                byte[] m = maps.get(i);
                checksum(m, 0);
                io.write(where.get(i), m);
            }
        }
    }

    private int lookup(int dir, String name) {
        byte[] d = block(dir);
        int h = l(d, 24 + 4 * hash(name));
        for (int guard = 0; h != 0 && guard < 10000; guard++) {
            if (h < reserved || h >= numBlocks) return -1;
            byte[] e = block(h);
            if (sameName(bstr(e, BSIZE - 80), name)) return h;
            h = l(e, BSIZE - 16);
        }
        return -1;
    }

    private boolean international() {
        return (dosType & 0xFF) >= 2;
    }

    private boolean ffs() {
        return (dosType & 1) != 0;
    }

    private int upper(int c) {
        if (c >= 'a' && c <= 'z') return c - 32;
        if (international() && c >= 224 && c <= 254 && c != 247) return c - 32;
        return c;
    }

    private boolean sameName(String a, String b) {
        if (a.length() != b.length()) return false;
        for (int i = 0; i < a.length(); i++) {
            if (upper(a.charAt(i) & 0xFF) != upper(b.charAt(i) & 0xFF)) return false;
        }
        return true;
    }

    int hash(String name) {
        int h = name.length();
        for (int i = 0; i < name.length(); i++) {
            h = (h * 13 + upper(name.charAt(i) & 0xFF)) & 0x7FF;
        }
        return h % HT_SIZE;
    }

    /** Days since 1978-01-01, minutes past midnight, ticks (1/50 s) past the minute. */
    private static int[] now() {
        LocalDateTime t = LocalDateTime.now();
        int days = (int) (t.toLocalDate().toEpochDay() - LocalDate.of(1978, 1, 1).toEpochDay());
        int mins = t.getHour() * 60 + t.getMinute();
        int ticks = (int) (Duration.ofSeconds(t.getSecond(), t.getNano()).toMillis() / 20);
        return new int[] {days, mins, ticks};
    }

    private void checkBlock(long b) throws IOException {
        if (b < reserved || b >= numBlocks) throw new IOException("block " + b + " out of the volume");
    }

    private byte[] block(long n) {
        byte[] b = new byte[BSIZE];
        io.read(n, b);
        return b;
    }

    private static String bstr(byte[] b, int off) {
        int n = Math.min(b[off] & 0xFF, 30);
        return new String(b, off + 1, n, java.nio.charset.StandardCharsets.ISO_8859_1);
    }

    private static boolean checksumOk(byte[] b, int at) {
        int sum = 0;
        for (int i = 0; i < BSIZE; i += 4) sum += l(b, i);
        return sum == 0;
    }

    private static void checksum(byte[] b, int at) {
        put(b, at, 0);
        int sum = 0;
        for (int i = 0; i < BSIZE; i += 4) sum += l(b, i);
        put(b, at, -sum);
    }

    private static int l(byte[] b, int o) {
        return ((b[o] & 0xFF) << 24) | ((b[o + 1] & 0xFF) << 16) | ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF);
    }

    private static void put(byte[] b, int o, int v) {
        b[o] = (byte) (v >>> 24);
        b[o + 1] = (byte) (v >>> 16);
        b[o + 2] = (byte) (v >>> 8);
        b[o + 3] = (byte) v;
    }
}
