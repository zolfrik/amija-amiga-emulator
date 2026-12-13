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

package io.github.zolfrik.amija.hostfs;

import io.github.zolfrik.amija.media.CdImage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The ISO 9660 file system of a CD image as a read-only AmigaDOS volume.
 *
 * <p>Names come, in order of preference, from Rock Ridge ({@code NM}) on the primary tree,
 * from the primary tree itself when Rock Ridge is present without {@code NM} (discs mastered
 * on the Amiga store their long names there), from the Joliet tree, and last from the
 * primary tree as is. The Amiga Rock Ridge entry {@code AS} gives protection bits and file
 * notes; without it every object is {@code ----rwed} with no note. The version suffix
 * ({@code ;1}) and a trailing dot of an extensionless name are dropped.
 */
public final class IsoSource implements FsSource {

    /** Reads 2048-byte logical sectors of the file system. */
    public interface SectorReader {
        boolean read(int lba, byte[] out, int at);
    }

    private record Node(String name, boolean dir, int extent, long size, int protection,
                        String comment, long millis) { }

    private final SectorReader reader;
    private final AutoCloseable owner;
    private final String volumeName;
    private final long totalBytes;
    private final boolean rockRidge;
    private final boolean joliet;
    private final Node root;
    private final Map<Integer, List<Node>> dirCache = new HashMap<>();

    private final byte[] sector = new byte[2048];
    private int sectorLba = -1;

    public IsoSource(SectorReader reader, AutoCloseable owner) throws FsException {
        this.reader = reader;
        this.owner = owner;
        byte[] pvd = new byte[2048];
        byte[] svd = null;
        boolean havePvd = false;
        for (int lba = 16; lba < 32; lba++) {
            byte[] vd = new byte[2048];
            if (!reader.read(lba, vd, 0)) break;
            if (vd[1] != 'C' || vd[2] != 'D' || vd[3] != '0' || vd[4] != '0' || vd[5] != '1') break;
            int type = vd[0] & 0xFF;
            if (type == 1 && !havePvd) {
                System.arraycopy(vd, 0, pvd, 0, 2048);
                havePvd = true;
            } else if (type == 2 && vd[88] == '%' && vd[89] == '/'
                    && (vd[90] == '@' || vd[90] == 'C' || vd[90] == 'E')) {
                svd = vd;
            } else if (type == 255) {
                break;
            }
        }
        if (!havePvd) throw new FsException(Dos.ERROR_NO_DISK);
        this.totalBytes = (le32(pvd, 80) & 0xFFFFFFFFL) * 2048;

        Node primaryRoot = rootOf(pvd);
        this.rockRidge = hasRockRidge(primaryRoot.extent);
        this.joliet = !rockRidge && svd != null;
        if (joliet) {
            this.root = rootOf(svd);
            this.volumeName = ucs2(svd, 40, 32).trim();
        } else {
            this.root = primaryRoot;
            this.volumeName = new String(pvd, 40, 32, StandardCharsets.ISO_8859_1).trim();
        }
    }

    /** Opens the first data track of a CD image ({@code .iso}, {@code .cue}, or a zip). */
    public static IsoSource open(Path image) throws IOException, FsException {
        CdImage cd = CdImage.open(image);
        try {
            return new IsoSource(cd::readDataSector, cd);
        } catch (FsException e) {
            cd.close();
            throw e;
        }
    }

    private static Node rootOf(byte[] vd) {
        int extent = le32(vd, 156 + 2);
        long size = le32(vd, 156 + 10) & 0xFFFFFFFFL;
        return new Node("", true, extent, size, 0, "", recordDate(vd, 156 + 18));
    }

    @Override public String volumeName() { return volumeName.isEmpty() ? "CD" : volumeName; }

    @Override public boolean readOnly() { return true; }

    private boolean readSector(int lba) {
        if (lba == sectorLba) return true;
        if (!reader.read(lba, sector, 0)) {
            sectorLba = -1;
            return false;
        }
        sectorLba = lba;
        return true;
    }

    // ------------------------------------------------------------------------------------
    // Directories
    // ------------------------------------------------------------------------------------

    private boolean hasRockRidge(int rootExtent) {
        if (!readSector(rootExtent)) return false;
        int len = sector[0] & 0xFF;
        int nameLen = sector[32] & 0xFF;
        int su = 33 + nameLen + ((nameLen & 1) == 0 ? 1 : 0);
        return len >= su + 7 && sector[su] == 'S' && sector[su + 1] == 'P'
                && (sector[su + 4] & 0xFF) == 0xBE && (sector[su + 5] & 0xFF) == 0xEF;
    }

    private List<Node> children(Node dir) {
        List<Node> cached = dirCache.get(dir.extent);
        if (cached != null) return cached;
        List<Node> out = new ArrayList<>();
        int sectors = (int) ((dir.size + 2047) / 2048);
        for (int s = 0; s < sectors; s++) {
            if (!readSector(dir.extent + s)) break;
            byte[] data = sector.clone();
            for (int at = 0; at < 2048; ) {
                int len = data[at] & 0xFF;
                if (len == 0) break;
                if (at + len > 2048) break;
                Node n = record(data, at, len);
                if (n != null) out.add(n);
                at += len;
            }
        }
        dirCache.put(dir.extent, out);
        return out;
    }

    private Node record(byte[] d, int at, int len) {
        int flags = d[at + 25] & 0xFF;
        int nameLen = d[at + 32] & 0xFF;
        if (nameLen == 1 && (d[at + 33] == 0 || d[at + 33] == 1)) return null; // . and ..
        if ((flags & 1) != 0 && !rockRidge) return null; // hidden
        boolean dir = (flags & 2) != 0;
        int extent = le32(d, at + 2);
        long size = le32(d, at + 10) & 0xFFFFFFFFL;
        long millis = recordDate(d, at + 18);
        String name;
        if (joliet) {
            name = ucs2(d, at + 33, nameLen);
        } else {
            name = new String(d, at + 33, nameLen, StandardCharsets.ISO_8859_1);
        }
        int semi = name.lastIndexOf(';');
        if (semi > 0) name = name.substring(0, semi);
        if (name.endsWith(".") && !dir) name = name.substring(0, name.length() - 1);

        int protection = 0;
        String comment = "";
        if (rockRidge) {
            int su = at + 33 + nameLen + ((nameLen & 1) == 0 ? 1 : 0);
            SystemUse u = new SystemUse();
            parseSystemUse(d, su, at + len, u, 0);
            if (u.relocated) return null;
            if (u.name != null) name = u.name;
            if (u.childExtent >= 0) {
                dir = true;
                extent = u.childExtent;
                size = u.childSize;
            }
            protection = u.protection;
            comment = u.comment;
        }
        if (name.isEmpty()) return null;
        return new Node(name, dir, extent, dir ? size : size, protection, comment, millis);
    }

    private static final class SystemUse {
        String name;
        StringBuilder nameParts;
        boolean relocated;
        int childExtent = -1;
        long childSize;
        int protection;
        String comment = "";
        StringBuilder commentParts;
    }

    private void parseSystemUse(byte[] d, int from, int to, SystemUse u, int depth) {
        int p = from;
        while (p + 4 <= to) {
            char a = (char) (d[p] & 0xFF);
            char b = (char) (d[p + 1] & 0xFF);
            int len = d[p + 2] & 0xFF;
            if (len < 4 || p + len > to) break;
            if (a == 'N' && b == 'M') {
                int f = d[p + 4] & 0xFF;
                String part = new String(d, p + 5, len - 5, StandardCharsets.ISO_8859_1);
                if ((f & 6) == 0) {
                    if (u.nameParts == null) u.nameParts = new StringBuilder();
                    u.nameParts.append(part);
                    if ((f & 1) == 0) u.name = u.nameParts.toString();
                }
            } else if (a == 'R' && b == 'E') {
                u.relocated = true;
            } else if (a == 'C' && b == 'L') {
                u.childExtent = le32(d, p + 4);
            } else if (a == 'A' && b == 'S') {
                int f = d[p + 4] & 0xFF;
                int q = p + 5;
                if ((f & 1) != 0 && q + 4 <= p + len) {
                    u.protection = d[q + 3] & 0xFF;
                    q += 4;
                }
                if ((f & 2) != 0 && q < p + len) {
                    int clen = d[q] & 0xFF;
                    int avail = p + len - q - 1;
                    int n = Math.min(clen, avail);
                    if (clen - 1 == avail) n = avail;
                    if (u.commentParts == null) u.commentParts = new StringBuilder();
                    u.commentParts.append(new String(d, q + 1, Math.max(0, n), StandardCharsets.ISO_8859_1));
                    u.comment = u.commentParts.toString();
                }
            } else if (a == 'C' && b == 'E' && depth < 8) {
                int block = le32(d, p + 4);
                int off = le32(d, p + 12);
                int clen = le32(d, p + 20);
                byte[] ce = new byte[2048];
                if (off >= 0 && clen > 0 && off + clen <= 2048 && reader.read(block, ce, 0)) {
                    parseSystemUse(ce, off, off + clen, u, depth + 1);
                }
            } else if (a == 'S' && b == 'T') {
                break;
            }
            p += len;
        }
        if (u.childExtent >= 0 && depth == 0) {
            // The size of a relocated directory is in its own "." record.
            if (readSector(u.childExtent)) u.childSize = le32(sector, 10) & 0xFFFFFFFFL;
        }
    }

    /** The node at {@code path}, or null. */
    private Node node(String path) {
        Node n = root;
        if (path.isEmpty()) return n;
        for (String comp : path.split("/")) {
            if (!n.dir) return null;
            Node next = null;
            for (Node c : children(n)) {
                if (Dos.sameName(c.name, comp)) {
                    next = c;
                    break;
                }
            }
            if (next == null) return null;
            n = next;
        }
        return n;
    }

    private FsEntry entry(Node n, String path) {
        String name = path.isEmpty() ? volumeName() : n.name;
        return new FsEntry(name, path, n.dir, n.dir ? 0 : n.size,
                n.protection, n.comment, n.millis);
    }

    @Override
    public FsEntry stat(String path) {
        Node n = node(path);
        return n == null ? null : entry(n, path);
    }

    @Override
    public FsEntry find(String dirPath, String name) {
        Node d = node(dirPath);
        if (d == null || !d.dir) return null;
        for (Node c : children(d)) {
            if (Dos.sameName(c.name, name)) return entry(c, FsSource.join(dirPath, c.name));
        }
        return null;
    }

    @Override
    public List<FsEntry> list(String dirPath) throws FsException {
        Node d = node(dirPath);
        if (d == null) throw new FsException(Dos.ERROR_OBJECT_NOT_FOUND);
        if (!d.dir) throw new FsException(Dos.ERROR_OBJECT_WRONG_TYPE);
        List<FsEntry> out = new ArrayList<>();
        for (Node c : children(d)) out.add(entry(c, FsSource.join(dirPath, c.name)));
        return out;
    }

    @Override
    public FsFile open(String path, boolean write) throws FsException {
        if (write) throw new FsException(Dos.ERROR_DISK_WRITE_PROTECTED);
        Node n = node(path);
        if (n == null) throw new FsException(Dos.ERROR_OBJECT_NOT_FOUND);
        if (n.dir) throw new FsException(Dos.ERROR_OBJECT_WRONG_TYPE);
        return new IsoFile(n);
    }

    private static FsException protectedDisk() {
        return new FsException(Dos.ERROR_DISK_WRITE_PROTECTED);
    }

    @Override public FsEntry createFile(String d, String n) throws FsException { throw protectedDisk(); }
    @Override public FsEntry createDir(String d, String n) throws FsException { throw protectedDisk(); }
    @Override public void delete(String p) throws FsException { throw protectedDisk(); }
    @Override public void rename(String p, String d, String n) throws FsException { throw protectedDisk(); }
    @Override public void setProtection(String p, int v) throws FsException { throw protectedDisk(); }
    @Override public void setComment(String p, String c) throws FsException { throw protectedDisk(); }
    @Override public void setDate(String p, long m) throws FsException { throw protectedDisk(); }

    @Override public long totalBytes() { return totalBytes; }

    /** The logical sector of the disc. */
    @Override public int blockSize() { return 2048; }

    @Override public long freeBytes() { return 0; }

    @Override
    public void close() throws IOException {
        if (owner != null) {
            try {
                owner.close();
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException(e);
            }
        }
    }

    private final class IsoFile implements FsFile {
        private final Node node;

        IsoFile(Node node) {
            this.node = node;
        }

        @Override
        public int read(long pos, byte[] b, int off, int len) throws FsException {
            if (pos >= node.size) return 0;
            int n = (int) Math.min(len, node.size - pos);
            int done = 0;
            while (done < n) {
                long p = pos + done;
                int lba = node.extent + (int) (p / 2048);
                int in = (int) (p % 2048);
                int chunk = Math.min(2048 - in, n - done);
                if (!readSector(lba)) throw new FsException(Dos.ERROR_READ_PROTECTED);
                System.arraycopy(sector, in, b, off + done, chunk);
                done += chunk;
            }
            return n;
        }

        @Override
        public void write(long pos, byte[] b, int off, int len) throws FsException {
            throw protectedDisk();
        }

        @Override public long size() { return node.size; }

        @Override
        public void setSize(long size) throws FsException {
            throw protectedDisk();
        }

        @Override public void close() { }
    }

    // ------------------------------------------------------------------------------------

    private static int le32(byte[] b, int i) {
        return (b[i] & 0xFF) | ((b[i + 1] & 0xFF) << 8) | ((b[i + 2] & 0xFF) << 16)
                | ((b[i + 3] & 0xFF) << 24);
    }

    private static String ucs2(byte[] b, int at, int len) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i + 1 < len; i += 2) {
            char c = (char) (((b[at + i] & 0xFF) << 8) | (b[at + i + 1] & 0xFF));
            if (c == 0) break;
            sb.append(c <= 0xFF ? c : '?');
        }
        return sb.toString();
    }

    /**
     * A directory record's 7-byte date. AmigaDOS dates carry no time zone: the recorded
     * wall time is the file's date and the record's GMT offset (byte 6) is ignored. It is
     * returned as the host instant whose local time is that wall time.
     */
    private static long recordDate(byte[] b, int at) {
        int year = 1900 + (b[at] & 0xFF);
        int month = b[at + 1];
        int day = b[at + 2];
        int hour = b[at + 3];
        int minute = b[at + 4];
        int second = b[at + 5];
        try {
            LocalDateTime t = LocalDateTime.of(year, month, day, hour, minute, second);
            return t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        } catch (RuntimeException e) {
            return 0;
        }
    }
}
