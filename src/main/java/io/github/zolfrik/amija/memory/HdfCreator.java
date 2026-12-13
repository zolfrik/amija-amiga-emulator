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
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * Creates a new, empty hard disk image: all zeros (the Amiga formats it), one formatted
 * volume without a partition table, or a Rigid Disk Block with partitions, each formatted.
 *
 * <p>Formatting writes what an AmigaDOS Format leaves on an empty volume: the boot block with
 * the DosType, the root block in the middle of the partition and the bitmap blocks (plus
 * their extension blocks on a large partition) marking every block free but the root and the
 * bitmap itself. The file is written sparse: only those blocks take room on the host disk.
 */
public final class HdfCreator {

    private static final int BSIZE = 512;
    private static final int RESERVED = 2;
    private static final int BM_LONGS = 127;
    private static final int BM_COVER = BM_LONGS * 32;
    private static final int ROOT_BM_PAGES = 25;

    /** Geometry of a partitioned image: 16 heads of 32 sectors, a cylinder of 256 KB. */
    public static final int HEADS = 16, SECTORS = 32;
    private static final int CYL_BLOCKS = HEADS * SECTORS;

    /** Largest image: the whole disk within the first 4 GB, reachable by every FFS. */
    public static final long MAX_BYTES = 4000L << 20;
    /** Largest formatted partition (and image without partitions): 2 GB, the FFS limit. */
    public static final long MAX_PARTITION_BYTES = 2047L << 20;
    /** Smallest image. */
    public static final long MIN_BYTES = 10L << 20;

    /** How the image is prepared. */
    public enum Layout {
        /** A Rigid Disk Block with partitions, each formatted. */
        PARTITIONED,
        /** One formatted volume over the whole image, no partition table. */
        SINGLE_VOLUME,
        /** All zeros: one unformatted volume, for the Amiga's own Format. */
        EMPTY
    }

    /** The file system written on a formatted volume. */
    public enum FileSystem {
        /** Fast File System, Kickstart 2.0 and later. */
        FFS(0x444F5301),
        /** Fast File System, international mode, Kickstart 2.0 and later. */
        FFS_INTL(0x444F5303),
        /** Old File System, the only one in a Kickstart 1.3 ROM. */
        OFS(0x444F5300);

        public final int dosType;

        FileSystem(int dosType) {
            this.dosType = dosType;
        }
    }

    /** One partition: its volume name and size; the first one is the boot partition. */
    public record Part(String volumeName, long bytes) {}

    private HdfCreator() { }

    /** Bytes of an image of {@code bytes} rounded down to whole cylinders. */
    public static long roundToCylinders(long bytes) {
        long cyl = bytes / (CYL_BLOCKS * (long) BSIZE);
        return cyl * CYL_BLOCKS * BSIZE;
    }

    /**
     * The partitions of a partitioned image of {@code totalBytes}: the boot partition
     * {@code systemName} of {@code systemBytes} (the whole disk when the rest would be less
     * than 10 MB), then volumes named {@code workName}, {@code workName}2, ... of at most
     * {@link #MAX_PARTITION_BYTES} each over the rest. The sizes are those requested; the
     * last partition takes whatever whole cylinders remain.
     */
    public static List<Part> defaultParts(long totalBytes, String systemName, long systemBytes,
                                          String workName) {
        List<Part> parts = new ArrayList<>();
        long usable = roundToCylinders(totalBytes) - CYL_BLOCKS * (long) BSIZE;
        long sys = Math.min(Math.max(systemBytes, MIN_BYTES), Math.min(usable, MAX_PARTITION_BYTES));
        if (usable - sys < MIN_BYTES && usable <= MAX_PARTITION_BYTES) sys = usable;
        parts.add(new Part(systemName, sys));
        long rest = usable - sys;
        for (int n = 1; rest >= MIN_BYTES; n++) {
            long size = Math.min(rest, MAX_PARTITION_BYTES);
            parts.add(new Part(n == 1 ? workName : workName + n, size));
            rest -= size;
        }
        return parts;
    }

    /**
     * Writes a new image to {@code out}, which must not exist. {@code parts} is used by
     * {@link Layout#PARTITIONED} only, the volume name of the first by
     * {@link Layout#SINGLE_VOLUME}.
     */
    public static void create(Path out, long totalBytes, Layout layout, FileSystem fs,
                              List<Part> parts) throws IOException {
        if (totalBytes < MIN_BYTES || totalBytes > MAX_BYTES) {
            throw new IllegalArgumentException("size out of range: " + totalBytes);
        }
        try (FileChannel ch = FileChannel.open(out, StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE, StandardOpenOption.SPARSE)) {
            long size;
            switch (layout) {
                case EMPTY -> size = roundTo(totalBytes, 1L << 20);
                case SINGLE_VOLUME -> {
                    size = roundTo(Math.min(totalBytes, MAX_PARTITION_BYTES), 1L << 20);
                    format(ch, 0, size / BSIZE, fs.dosType, parts.get(0).volumeName());
                }
                default -> size = writeRdb(ch, totalBytes, fs, parts);
            }
            if (ch.size() < size) ch.write(ByteBuffer.allocate(1), size - 1);
        }
    }

    private static long roundTo(long v, long m) {
        return v / m * m;
    }

    // -------------------------------------------------------------------------
    // Rigid Disk Block
    // -------------------------------------------------------------------------

    private static long writeRdb(FileChannel ch, long totalBytes, FileSystem fs, List<Part> parts)
            throws IOException {
        long size = roundToCylinders(totalBytes);
        int cylinders = (int) (size / (CYL_BLOCKS * (long) BSIZE));
        // Cylinder 0 holds the RDB: block 0 the RDSK, blocks 1.. the PART chain.
        ByteBuffer rdsk = block();
        put4(rdsk, 0, "RDSK");
        rdsk.putInt(4, 64);
        rdsk.putInt(12, 7);                       // host id
        rdsk.putInt(16, BSIZE);
        rdsk.putInt(20, 0x07);                    // last disk, no LUNs, no target IDs
        rdsk.putInt(24, -1);                      // bad block list
        rdsk.putInt(28, 1);                       // partition list
        rdsk.putInt(32, -1);                      // file system header list
        rdsk.putInt(36, -1);                      // drive init
        for (int o = 40; o < 64; o += 4) rdsk.putInt(o, -1);
        rdsk.putInt(64, cylinders);
        rdsk.putInt(68, SECTORS);
        rdsk.putInt(72, HEADS);
        rdsk.putInt(76, 1);                       // interleave
        rdsk.putInt(80, cylinders);               // park
        rdsk.putInt(96, cylinders);               // write precompensation
        rdsk.putInt(100, cylinders);              // reduced write
        rdsk.putInt(104, 3);                      // step rate
        rdsk.putInt(128, 0);                      // RDB blocks: the whole of cylinder 0
        rdsk.putInt(132, CYL_BLOCKS - 1);
        rdsk.putInt(136, 1);                      // first cylinder for partitions
        rdsk.putInt(140, cylinders - 1);
        rdsk.putInt(144, CYL_BLOCKS);
        rdsk.putInt(152, parts.size());           // highest RDB block used
        putText(rdsk, 160, "AmiJa", 8);
        putText(rdsk, 168, "HARDFILE", 16);
        putText(rdsk, 184, "1.0", 4);
        putText(rdsk, 188, "AmiJa", 8);
        putText(rdsk, 196, "ZORRO II HD", 16);
        putText(rdsk, 212, "1.0", 4);
        checksum(rdsk, 8, 64);
        ch.write(rdsk, 0);

        int lowCyl = 1;
        for (int i = 0; i < parts.size(); i++) {
            Part p = parts.get(i);
            boolean last = i == parts.size() - 1;
            int cyls = (int) (p.bytes() / (CYL_BLOCKS * (long) BSIZE));
            int highCyl = last ? cylinders - 1 : lowCyl + cyls - 1;
            if (highCyl < lowCyl || highCyl >= cylinders) {
                throw new IllegalArgumentException("partitions exceed the disk");
            }
            ByteBuffer part = block();
            put4(part, 0, "PART");
            part.putInt(4, 64);
            part.putInt(12, 7);
            part.putInt(16, last ? -1 : i + 2);   // next PART
            part.putInt(20, i == 0 ? 1 : 0);      // bootable
            part.putInt(24, -1);
            part.putInt(28, -1);
            String dev = "DH" + i;
            part.put(36, (byte) dev.length());
            for (int c = 0; c < dev.length(); c++) part.put(37 + c, (byte) dev.charAt(c));
            for (int o = 68; o < 128; o += 4) part.putInt(o, -1);
            int e = 128;
            part.putInt(e, 16);                   // table size
            part.putInt(e + 4, BSIZE / 4);        // block size in longwords
            part.putInt(e + 12, HEADS);
            part.putInt(e + 16, 1);               // sectors per block
            part.putInt(e + 20, SECTORS);
            part.putInt(e + 24, RESERVED);
            part.putInt(e + 36, lowCyl);
            part.putInt(e + 40, highCyl);
            part.putInt(e + 44, 30);              // buffers
            part.putInt(e + 48, 0);               // buffer memory: any
            part.putInt(e + 52, 0x1FE00);         // max transfer
            part.putInt(e + 56, 0x7FFFFFFE);      // DMA mask
            part.putInt(e + 60, 0);               // boot priority
            part.putInt(e + 64, fs.dosType);
            checksum(part, 8, 64);
            ch.write(part, (long) (i + 1) * BSIZE);

            long start = (long) lowCyl * CYL_BLOCKS * BSIZE;
            long blocks = (long) (highCyl - lowCyl + 1) * CYL_BLOCKS;
            format(ch, start, blocks, fs.dosType, p.volumeName());
            lowCyl = highCyl + 1;
        }
        return size;
    }

    // -------------------------------------------------------------------------
    // Formatting
    // -------------------------------------------------------------------------

    /**
     * Formats the {@code blocks} blocks at byte {@code start} as an empty AmigaDOS volume:
     * boot block, root block at {@code (blocks + 1) / 2}, bitmap blocks right after the root,
     * bitmap extension blocks after those when the root's 25 pointers are not enough.
     */
    static void format(FileChannel ch, long start, long blocks, int dosType, String volumeName)
            throws IOException {
        if (blocks > Integer.MAX_VALUE) throw new IllegalArgumentException("volume too large");
        int n = (int) blocks;
        int root = (n - 1 + RESERVED) / 2;
        int bitmapCount = (n - RESERVED + BM_COVER - 1) / BM_COVER;
        int extCount = bitmapCount > ROOT_BM_PAGES
                ? (bitmapCount - ROOT_BM_PAGES + BM_LONGS - 1) / BM_LONGS : 0;
        int firstBitmap = root + 1;
        int firstExt = firstBitmap + bitmapCount;
        int lastUsed = firstExt + extCount - 1;
        if (lastUsed >= n) throw new IllegalArgumentException("volume too small");

        ByteBuffer boot = block();
        boot.putInt(0, dosType);
        boot.putInt(8, root);
        ch.write(boot, start);

        int[] date = amigaDate(LocalDateTime.now());
        ByteBuffer r = block();
        r.putInt(0, 2);                           // T_HEADER
        r.putInt(12, BSIZE / 4 - 56);             // hash table size
        r.putInt(312, -1);                        // bitmap valid
        for (int i = 0; i < Math.min(bitmapCount, ROOT_BM_PAGES); i++) {
            r.putInt(316 + i * 4, firstBitmap + i);
        }
        r.putInt(416, extCount > 0 ? firstExt : 0);
        for (int o : new int[] { 420, 472, 484 }) {
            r.putInt(o, date[0]);
            r.putInt(o + 4, date[1]);
            r.putInt(o + 8, date[2]);
        }
        byte[] name = volumeName.getBytes(StandardCharsets.ISO_8859_1);
        int len = Math.min(name.length, 30);
        r.put(432, (byte) len);
        r.put(433, name, 0, len);
        r.putInt(508, 1);                         // ST_ROOT
        checksum(r, 20, BSIZE / 4);
        ch.write(r, start + (long) root * BSIZE);

        for (int b = 0; b < bitmapCount; b++) {
            ByteBuffer bm = block();
            long first = RESERVED + (long) b * BM_COVER;
            for (int w = 0; w < BM_LONGS; w++) {
                int word = 0;
                for (int bit = 0; bit < 32; bit++) {
                    long blk = first + w * 32L + bit;
                    boolean free = blk < n && (blk < root || blk > lastUsed);
                    if (free) word |= 1 << bit;
                }
                bm.putInt(4 + w * 4, word);
            }
            checksum(bm, 0, BSIZE / 4);
            ch.write(bm, start + (long) (firstBitmap + b) * BSIZE);
        }
        for (int x = 0; x < extCount; x++) {
            ByteBuffer ext = block();
            int from = ROOT_BM_PAGES + x * BM_LONGS;
            for (int i = 0; i < BM_LONGS && from + i < bitmapCount; i++) {
                ext.putInt(i * 4, firstBitmap + from + i);
            }
            ext.putInt(508, x + 1 < extCount ? firstExt + x + 1 : 0);
            ch.write(ext, start + (long) (firstExt + x) * BSIZE);
        }
    }

    /** AmigaDOS date stamp: days since 1978-01-01, minutes since midnight, ticks of 1/50 s. */
    static int[] amigaDate(LocalDateTime t) {
        int days = (int) ChronoUnit.DAYS.between(LocalDateTime.of(1978, 1, 1, 0, 0).toLocalDate(),
                t.toLocalDate());
        int mins = t.getHour() * 60 + t.getMinute();
        int ticks = t.getSecond() * 50 + t.getNano() / 20_000_000;
        return new int[] { days, mins, ticks };
    }

    private static ByteBuffer block() {
        return ByteBuffer.allocate(BSIZE);
    }

    /** Sets the longword at {@code at} so the first {@code longs} longwords sum to zero. */
    private static void checksum(ByteBuffer b, int at, int longs) {
        b.putInt(at, 0);
        int sum = 0;
        for (int i = 0; i < longs; i++) sum += b.getInt(i * 4);
        b.putInt(at, -sum);
    }

    private static void put4(ByteBuffer b, int off, String id) {
        for (int i = 0; i < 4; i++) b.put(off + i, (byte) id.charAt(i));
    }

    private static void putText(ByteBuffer b, int off, String s, int max) {
        for (int i = 0; i < Math.min(s.length(), max); i++) b.put(off + i, (byte) s.charAt(i));
    }
}
