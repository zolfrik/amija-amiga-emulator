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
package io.github.zolfrik.amija.hardware.custom;

import io.github.zolfrik.amija.hostfs.GuestMemory;

/**
 * The drawing engine of the RTG board: the Picasso96 blitter functions, done at once on the
 * video memory. A rectangle is described by a RenderInfo (memory, bytes per row) and a pixel
 * format; pens of formats wider than a byte are pixel values in the board's byte order, the
 * low bytes of the long. Masks apply to 8-bit pixels only.
 */
final class RtgBlitter {

    // RenderInfo
    private static final int RI_MEMORY = 0;
    private static final int RI_BYTES_PER_ROW = 4;
    // Template
    private static final int TP_MEMORY = 0;
    private static final int TP_BYTES_PER_ROW = 4;
    private static final int TP_XOFFSET = 6;
    private static final int TP_DRAW_MODE = 7;
    private static final int TP_FG_PEN = 8;
    private static final int TP_BG_PEN = 12;
    // Pattern
    private static final int PT_MEMORY = 0;
    private static final int PT_XOFFSET = 4;
    private static final int PT_YOFFSET = 6;
    private static final int PT_FG_PEN = 8;
    private static final int PT_BG_PEN = 12;
    private static final int PT_SIZE = 16;
    private static final int PT_DRAW_MODE = 17;

    static final int JAM1 = 0, JAM2 = 1, COMPLEMENT = 2, INVERSVID = 4;

    private final RtgBoard board;
    private GuestMemory mem;

    RtgBlitter(RtgBoard board) {
        this.board = board;
    }

    void setMemory(GuestMemory mem) {
        this.mem = mem;
    }

    // ---- memory -------------------------------------------------------------------------

    private int read(int addr) {
        int off = addr - board.memoryBase();
        byte[] v = board.vram();
        if (off >= 0 && off < v.length) return v[off] & 0xFF;
        return mem.readByte(addr);
    }

    private void write(int addr, int value) {
        int off = addr - board.memoryBase();
        byte[] v = board.vram();
        if (off >= 0 && off < v.length) {
            v[off] = (byte) value;
        } else {
            mem.writeByte(addr, value);
        }
    }

    private static int penByte(int pen, int bpp, int i) {
        return (pen >>> (8 * (bpp - 1 - i))) & 0xFF;
    }

    private void putPixel(int addr, int bpp, int pen, int mask) {
        if (bpp == 1) {
            int m = mask & 0xFF;
            write(addr, m == 0xFF ? pen & 0xFF : (read(addr) & ~m) | (pen & m));
        } else {
            for (int i = 0; i < bpp; i++) write(addr + i, penByte(pen, bpp, i));
        }
    }

    private void invertPixel(int addr, int bpp, int mask) {
        if (bpp == 1) {
            write(addr, read(addr) ^ (mask & 0xFF));
        } else {
            for (int i = 0; i < bpp; i++) write(addr + i, read(addr + i) ^ 0xFF);
        }
    }

    private int pixelAddr(int ri, int x, int y, int bpp) {
        return mem.readLong(ri + RI_MEMORY) + y * (short) mem.readWord(ri + RI_BYTES_PER_ROW) + x * bpp;
    }

    // ---- operations ---------------------------------------------------------------------

    void fillRect(int ri, int x, int y, int w, int h, int pen, int mask, int format) {
        int bpp = RtgBoard.bytesPerPixel(format);
        for (int row = 0; row < h; row++) {
            int p = pixelAddr(ri, x, y + row, bpp);
            for (int col = 0; col < w; col++, p += bpp) putPixel(p, bpp, pen, mask);
        }
    }

    void invertRect(int ri, int x, int y, int w, int h, int mask, int format) {
        int bpp = RtgBoard.bytesPerPixel(format);
        for (int row = 0; row < h; row++) {
            int p = pixelAddr(ri, x, y + row, bpp);
            for (int col = 0; col < w; col++, p += bpp) invertPixel(p, bpp, mask);
        }
    }

    /** A copy inside one RenderInfo; the rectangles may overlap. */
    void blitRect(int ri, int sx, int sy, int dx, int dy, int w, int h, int mask, int format) {
        int bpp = RtgBoard.bytesPerPixel(format);
        int m = bpp == 1 ? mask & 0xFF : 0xFF;
        byte[] src = readRect(ri, sx, sy, w, h, bpp);
        int rowBytes = w * bpp;
        for (int row = 0; row < h; row++) {
            int p = pixelAddr(ri, dx, dy + row, bpp);
            for (int i = 0; i < rowBytes; i++) {
                int s = src[row * rowBytes + i] & 0xFF;
                write(p + i, m == 0xFF ? s : (read(p + i) & ~m) | (s & m));
            }
        }
    }

    /**
     * A copy between two RenderInfos combining source S and destination D with a minterm:
     * bit 3 of {@code op} selects S and D, bit 2 S and not D, bit 1 not S and D, bit 0 neither.
     */
    void blitRectNoMaskComplete(int srcRi, int dstRi, int sx, int sy, int dx, int dy, int w, int h,
                                int op, int format) {
        int bpp = RtgBoard.bytesPerPixel(format);
        byte[] src = readRect(srcRi, sx, sy, w, h, bpp);
        int rowBytes = w * bpp;
        for (int row = 0; row < h; row++) {
            int p = pixelAddr(dstRi, dx, dy + row, bpp);
            for (int i = 0; i < rowBytes; i++) {
                int s = src[row * rowBytes + i] & 0xFF;
                write(p + i, minterm(op, s, read(p + i)));
            }
        }
    }

    static int minterm(int op, int s, int d) {
        int r = 0;
        if ((op & 1) != 0) r |= ~s & ~d;
        if ((op & 2) != 0) r |= ~s & d;
        if ((op & 4) != 0) r |= s & ~d;
        if ((op & 8) != 0) r |= s & d;
        return r & 0xFF;
    }

    /** A one-bit template drawn with the pens and draw mode it carries. */
    void blitTemplate(int ri, int tpl, int x, int y, int w, int h, int mask, int format) {
        int bpp = RtgBoard.bytesPerPixel(format);
        int memory = mem.readLong(tpl + TP_MEMORY);
        int bpr = (short) mem.readWord(tpl + TP_BYTES_PER_ROW);
        int xoff = mem.readByte(tpl + TP_XOFFSET);
        int mode = mem.readByte(tpl + TP_DRAW_MODE);
        int fg = mem.readLong(tpl + TP_FG_PEN);
        int bg = mem.readLong(tpl + TP_BG_PEN);
        for (int row = 0; row < h; row++) {
            int line = memory + row * bpr;
            int p = pixelAddr(ri, x, y + row, bpp);
            for (int col = 0; col < w; col++, p += bpp) {
                int bit = xoff + col;
                boolean set = (read(line + (bit >> 3)) & (0x80 >> (bit & 7))) != 0;
                draw(p, bpp, set, mode, fg, bg, mask);
            }
        }
    }

    /** A 16-pixel-wide pattern, 2^size rows high, repeated over the rectangle. */
    void blitPattern(int ri, int pat, int x, int y, int w, int h, int mask, int format) {
        int bpp = RtgBoard.bytesPerPixel(format);
        int memory = mem.readLong(pat + PT_MEMORY);
        int xoff = mem.readWord(pat + PT_XOFFSET);
        int yoff = mem.readWord(pat + PT_YOFFSET);
        int fg = mem.readLong(pat + PT_FG_PEN);
        int bg = mem.readLong(pat + PT_BG_PEN);
        int rows = 1 << mem.readByte(pat + PT_SIZE);
        int mode = mem.readByte(pat + PT_DRAW_MODE);
        for (int row = 0; row < h; row++) {
            int a = memory + 2 * ((yoff + row) & (rows - 1));
            int bits = (read(a) << 8) | read(a + 1);
            int p = pixelAddr(ri, x, y + row, bpp);
            for (int col = 0; col < w; col++, p += bpp) {
                boolean set = (bits & (0x8000 >> ((xoff + col) & 15))) != 0;
                draw(p, bpp, set, mode, fg, bg, mask);
            }
        }
    }

    private void draw(int p, int bpp, boolean set, int mode, int fg, int bg, int mask) {
        if ((mode & INVERSVID) != 0) set = !set;
        if ((mode & COMPLEMENT) != 0) {
            if (set) invertPixel(p, bpp, mask);
        } else if (set) {
            putPixel(p, bpp, fg, mask);
        } else if ((mode & JAM2) != 0) {
            putPixel(p, bpp, bg, mask);
        }
    }

    private byte[] readRect(int ri, int x, int y, int w, int h, int bpp) {
        int rowBytes = w * bpp;
        byte[] out = new byte[Math.max(0, rowBytes * h)];
        for (int row = 0; row < h; row++) {
            int p = pixelAddr(ri, x, y + row, bpp);
            for (int i = 0; i < rowBytes; i++) out[row * rowBytes + i] = (byte) read(p + i);
        }
        return out;
    }
}
