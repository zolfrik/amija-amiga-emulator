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

import java.io.IOException;
import java.io.InputStream;

/**
 * The host half of the Picasso96 driver {@code AmiJa.card}, whose 68k half is the register
 * card's ROM ({@code rom/rtg/rtgcard.asm}). A ROM function writes its registers to the stack,
 * points the PTR register at them and writes its command to CMD; the driver reads the
 * arguments there, does the work on the BoardInfo and the board, and leaves its result in
 * the saved d0.
 *
 * <p>BoardInfo offsets are those of the Picasso96 driver interface.
 */
final class RtgDriver implements RtgBoard.CommandHandler {

    static final int CMD_DIAG = 1, CMD_FINDCARD = 2, CMD_INITCARD = 3, CMD_SETSWITCH = 4,
            CMD_SETCOLORS = 5, CMD_SETDAC = 6, CMD_SETGC = 7, CMD_SETPANNING = 8,
            CMD_BYTESPERROW = 9, CMD_SETDISPLAY = 10, CMD_RESOLVECLK = 11, CMD_GETCLK = 12,
            CMD_FILLRECT = 13, CMD_INVERTRECT = 14, CMD_BLITRECT = 15, CMD_BLITCOMPLETE = 16,
            CMD_TEMPLATE = 17, CMD_PATTERN = 18, CMD_SETSPRITE = 19, CMD_SPRITEPOS = 20,
            CMD_SPRITEIMAGE = 21, CMD_SPRITECOLOR = 22, CMD_SETINTERRUPT = 23;

    static final int ROM_OFFSET = 0x1000;
    private static final int SYMBOLS = 8;
    static final byte[] ROM = loadRom();

    // BoardInfo
    private static final int BI_REGISTER_BASE = 0;
    private static final int BI_MEMORY_BASE = 4;
    private static final int BI_MEMORY_SIZE = 12;
    private static final int BI_BOARD_NAME = 16;
    private static final int BI_RESOLUTIONS = 158;
    private static final int BI_BOARD_TYPE = 170;
    private static final int BI_BITS_PER_CANNON = 184;
    private static final int BI_FLAGS = 186;
    private static final int BI_SOFT_SPRITE_FLAGS = 190;
    private static final int BI_RGB_FORMATS = 200;
    private static final int BI_MAX_HOR_VALUE = 202;
    private static final int BI_MAX_VER_VALUE = 212;
    private static final int BI_MAX_HOR_RES = 222;
    private static final int BI_MAX_VER_RES = 232;
    private static final int BI_MEMORY_CLOCK = 250;
    private static final int BI_PIXEL_CLOCK_COUNT = 254;
    private static final int BI_FILL_RECT = 382;
    private static final int BI_MODE_INFO = 558;
    private static final int BI_XOFFSET = 566;
    private static final int BI_YOFFSET = 568;
    private static final int BI_BORDER = 572;
    private static final int BI_CLUT = 578;
    /** HardInterrupt, the Interrupt the driver adds to the PORTS chain. */
    private static final int BI_HARD_INTERRUPT = 68;
    private static final int IS_DATA = 14;
    private static final int IS_CODE = 18;
    private static final int BI_MOUSE_X = 1382;
    private static final int BI_MOUSE_Y = 1384;
    private static final int BI_MOUSE_WIDTH = 1386;
    private static final int BI_MOUSE_HEIGHT = 1387;
    private static final int BI_MOUSE_IMAGE = 1390;

    private static final int BIF_HARDWARESPRITE = 1;
    private static final int BIF_NOMEMORYMODEMIX = 1 << 1;
    private static final int BIF_VBLANKINTERRUPT = 1 << 4;
    private static final int BIF_BLITTER = 1 << 15;
    private static final int BIF_INDISPLAYCHAIN = 1 << 20;
    private static final int BIF_GRANTDIRECTACCESS = 1 << 26;

    private static final int BOARD_TYPE = 14;
    /** Kinds of mode of a LibResolution: planar, chunky, hicolor, truecolor, truealpha. */
    private static final int MODE_KINDS = 5;

    /**
     * Every chunky format, CLUT to B5G5R5PC: the board shows them all. Picasso96 takes the
     * little-endian R5G6B5PC for 16-bit screens and refuses them when it is missing.
     */
    private static final int RGBFORMATS = ((1 << (RtgBoard.RGBFB_B5G5R5PC + 1)) - 1)
            & ~1;

    /** Video memory kept by the driver at its top: the mode descriptions. */
    static final int RESERVED = 16 * 1024;

    private static final int PIXEL_CLOCK = 100_000_000;

    /** The resolutions offered, each in every depth the video memory holds. */
    private static final int[][] RESOLUTIONS = {
        { 320, 240 }, { 640, 400 }, { 640, 480 }, { 800, 600 }, { 1024, 768 },
        { 1152, 864 }, { 1280, 720 }, { 1280, 1024 }, { 1600, 1200 }, { 1920, 1080 }
    };

    private final RtgBoard board;
    private final RtgBlitter blitter;
    private GuestMemory mem;

    RtgDriver(RtgBoard board) {
        this.board = board;
        this.blitter = new RtgBlitter(board);
    }

    void setMemory(GuestMemory mem) {
        this.mem = mem;
        blitter.setMemory(mem);
    }

    static boolean romPresent() {
        return ROM.length > 0;
    }

    static int romWord(int off) {
        int r = off - ROM_OFFSET;
        if (r < 0 || r >= ROM.length) return 0;
        int hi = ROM[r] & 0xFF;
        int lo = r + 1 < ROM.length ? ROM[r + 1] & 0xFF : 0;
        return (hi << 8) | lo;
    }

    private static int symbol(int index) {
        int at = ROM.length - 4 - 4 * SYMBOLS + 4 * index;
        return ((ROM[at] & 0xFF) << 24) | ((ROM[at + 1] & 0xFF) << 16)
                | ((ROM[at + 2] & 0xFF) << 8) | (ROM[at + 3] & 0xFF);
    }

    private int romAddr(int offset) {
        return board.registerBase() + ROM_OFFSET + offset;
    }

    // Saved registers: d0-d7 at 0..28, a0-a6 at 32..56.
    private int d(int ptr, int n) { return mem.readLong(ptr + 4 * n); }
    private int a(int ptr, int n) { return mem.readLong(ptr + 32 + 4 * n); }
    private int dw(int ptr, int n) { return (short) mem.readWord(ptr + 4 * n + 2); }
    private int uw(int ptr, int n) { return mem.readWord(ptr + 4 * n + 2) & 0xFFFF; }
    private void result(int ptr, int v) { mem.writeLong(ptr, v); }

    @Override
    public void run(RtgBoard b, int command, int ptr) {
        if (mem == null) return;
        switch (command) {
            case CMD_DIAG -> diag(ptr);
            case CMD_FINDCARD -> result(ptr, findCard(a(ptr, 0)));
            case CMD_INITCARD -> result(ptr, initCard(a(ptr, 0)));
            case CMD_SETSWITCH -> {
                boolean old = board.shown();
                board.setShown((dw(ptr, 0) & 0xFFFF) != 0);
                result(ptr, old ? 1 : 0);
            }
            case CMD_SETCOLORS -> setColors(a(ptr, 0), dw(ptr, 0) & 0xFFFF, dw(ptr, 1) & 0xFFFF);
            case CMD_SETDAC -> board.setFormat(d(ptr, 7));
            case CMD_SETGC -> setGC(a(ptr, 0), a(ptr, 1), dw(ptr, 0));
            case CMD_SETPANNING -> setPanning(ptr);
            case CMD_BYTESPERROW ->
                result(ptr, (dw(ptr, 0) & 0xFFFF) * RtgBoard.bytesPerPixel(d(ptr, 7)));
            case CMD_SETDISPLAY -> {
                boolean old = board.displayOn();
                board.setDisplayOn((dw(ptr, 0) & 0xFFFF) != 0);
                result(ptr, old ? 1 : 0);
            }
            case CMD_RESOLVECLK -> {
                int mi = a(ptr, 1);
                mem.writeLong(mi + 44, d(ptr, 0));
                mem.writeByte(mi + 42, 98);
                mem.writeByte(mi + 43, 14);
                result(ptr, 0);
            }
            case CMD_GETCLK -> result(ptr, PIXEL_CLOCK);
            case CMD_FILLRECT -> blitter.fillRect(a(ptr, 1), uw(ptr, 0), uw(ptr, 1), uw(ptr, 2),
                    uw(ptr, 3), d(ptr, 4), d(ptr, 5), d(ptr, 7));
            case CMD_INVERTRECT -> blitter.invertRect(a(ptr, 1), uw(ptr, 0), uw(ptr, 1), uw(ptr, 2),
                    uw(ptr, 3), d(ptr, 4), d(ptr, 7));
            case CMD_BLITRECT -> blitter.blitRect(a(ptr, 1), uw(ptr, 0), uw(ptr, 1), uw(ptr, 2),
                    uw(ptr, 3), uw(ptr, 4), uw(ptr, 5), d(ptr, 6), d(ptr, 7));
            case CMD_BLITCOMPLETE -> blitter.blitRectNoMaskComplete(a(ptr, 1), a(ptr, 2), uw(ptr, 0),
                    uw(ptr, 1), uw(ptr, 2), uw(ptr, 3), uw(ptr, 4), uw(ptr, 5), d(ptr, 6) & 0x0F, d(ptr, 7));
            case CMD_TEMPLATE -> blitter.blitTemplate(a(ptr, 1), a(ptr, 2), uw(ptr, 0), uw(ptr, 1),
                    uw(ptr, 2), uw(ptr, 3), d(ptr, 4), d(ptr, 7));
            case CMD_SETINTERRUPT -> board.setInterruptEnabled((dw(ptr, 0) & 0xFF) != 0);
            case CMD_SETSPRITE -> {
                board.setSpriteOn((dw(ptr, 0) & 0xFF) != 0);
                result(ptr, -1);
            }
            case CMD_SPRITEPOS -> spritePosition(a(ptr, 0));
            case CMD_SPRITEIMAGE -> {
                spriteImage(a(ptr, 0));
                spritePosition(a(ptr, 0));
            }
            case CMD_SPRITECOLOR -> {
                // Sprite colours 1-3; colour 0 is transparent.
                int index = dw(ptr, 0) & 0xFF;
                if (index <= 2) {
                    board.setSpriteColor(index + 1,
                            ((d(ptr, 1) & 0xFF) << 16) | ((d(ptr, 2) & 0xFF) << 8) | (d(ptr, 3) & 0xFF));
                }
            }
            case CMD_PATTERN -> blitter.blitPattern(a(ptr, 1), a(ptr, 2), uw(ptr, 0), uw(ptr, 1),
                    uw(ptr, 2), uw(ptr, 3), d(ptr, 4), d(ptr, 7));
            default -> { }
        }
    }

    /** The sprite's place on the visible picture: the mouse position less the panning. */
    private void spritePosition(int bi) {
        int x = (short) mem.readWord(bi + BI_MOUSE_X) - (short) mem.readWord(bi + BI_XOFFSET);
        int y = (short) mem.readWord(bi + BI_MOUSE_Y) - (short) mem.readWord(bi + BI_YOFFSET);
        board.setSpritePosition(x, y);
    }

    /**
     * The sprite's image from MouseImage: after a 4-byte header, each row is two 16-bit
     * planes, the first giving bit 0 of the pixel, the second bit 1.
     */
    private void spriteImage(int bi) {
        int w = Math.min(mem.readByte(bi + BI_MOUSE_WIDTH), 16);
        int h = mem.readByte(bi + BI_MOUSE_HEIGHT);
        int image = mem.readLong(bi + BI_MOUSE_IMAGE);
        byte[] px = new byte[w * h];
        if (image != 0) {
            for (int y = 0; y < h; y++) {
                int p0 = mem.readWord(image + 4 + 4 * y);
                int p1 = mem.readWord(image + 6 + 4 * y);
                for (int x = 0; x < w; x++) {
                    int bit = 15 - x;
                    px[y * w + x] = (byte) (((p0 >> bit) & 1) | (((p1 >> bit) & 1) << 1));
                }
            }
        }
        board.setSpriteImage(w, h, px);
    }

    /** The diag area was copied to RAM at {@code copy}: point its resident tag at the ROM. */
    private void diag(int copy) {
        int tag = copy + symbol(0);
        mem.writeLong(tag + 2, tag);                      // rt_MatchTag
        mem.writeLong(tag + 6, copy + symbol(4));         // rt_EndSkip
        mem.writeLong(tag + 14, romAddr(symbol(2)));      // rt_Name
        mem.writeLong(tag + 18, romAddr(symbol(3)));      // rt_IdString
        mem.writeLong(tag + 22, romAddr(symbol(1)));      // rt_Init
    }

    private int findCard(int bi) {
        if (!board.memoryMapped() || !board.registersMapped()) return 0;
        mem.writeLong(bi + BI_REGISTER_BASE, board.registerBase());
        mem.writeLong(bi + BI_MEMORY_BASE, board.memoryBase());
        mem.writeLong(bi + BI_MEMORY_SIZE, board.vramSize() - RESERVED);
        return -1;
    }

    private int initCard(int bi) {
        mem.writeLong(bi + BI_BOARD_NAME, romAddr(symbol(6)));
        mem.writeLong(bi + BI_BOARD_TYPE, BOARD_TYPE);
        mem.writeWord(bi + BI_BITS_PER_CANNON, 8);
        mem.writeWord(bi + BI_RGB_FORMATS, RGBFORMATS);
        // The formats whose pointer the library draws itself: none with the hardware sprite.
        mem.writeWord(bi + BI_SOFT_SPRITE_FLAGS, board.accelerated() ? 0 : RGBFORMATS);
        mem.writeLong(bi + BI_MEMORY_CLOCK, PIXEL_CLOCK);
        for (int i = 0; i < MODE_KINDS; i++) {
            mem.writeLong(bi + BI_PIXEL_CLOCK_COUNT + 4 * i, 1);
            mem.writeWord(bi + BI_MAX_HOR_VALUE + 2 * i, 0x4000);
            mem.writeWord(bi + BI_MAX_VER_VALUE + 2 * i, 0x4000);
            mem.writeWord(bi + BI_MAX_HOR_RES + 2 * i, i == 0 ? 0 : 2048);
            mem.writeWord(bi + BI_MAX_VER_RES + 2 * i, i == 0 ? 0 : 2048);
        }
        int flags = mem.readLong(bi + BI_FLAGS) & 0xFFFF0000;
        flags |= BIF_NOMEMORYMODEMIX | BIF_INDISPLAYCHAIN | BIF_GRANTDIRECTACCESS;
        if (board.accelerated()) {
            flags |= BIF_BLITTER | BIF_HARDWARESPRITE | BIF_VBLANKINTERRUPT;
            // The ROM's InitCard adds it to the PORTS chain once this returns.
            mem.writeLong(bi + BI_HARD_INTERRUPT + IS_DATA, bi);
            mem.writeLong(bi + BI_HARD_INTERRUPT + IS_CODE, romAddr(symbol(7)));
        }
        mem.writeLong(bi + BI_FLAGS, flags);
        // The ROM's table: pairs of BoardInfo offset and ROM offset, up to a zero offset.
        // Without acceleration the blitter and sprite vectors keep the library's own routines.
        for (int t = symbol(5); ; t += 4) {
            int at = ((ROM[t] & 0xFF) << 8) | (ROM[t + 1] & 0xFF);
            if (at == 0) break;
            if (at >= BI_FILL_RECT && !board.accelerated()) {
                continue;
            }
            int entry = ((ROM[t + 2] & 0xFF) << 8) | (ROM[t + 3] & 0xFF);
            mem.writeLong(bi + at, romAddr(entry));
        }
        addResolutions(bi);
        return -1;
    }

    /**
     * Writes a LibResolution and its ModeInfos for every resolution the memory holds, in the
     * memory the driver keeps at the top of the video memory, and links them to the
     * BoardInfo's list.
     */
    private void addResolutions(int bi) {
        int usable = board.vramSize() - RESERVED;
        int at = board.memoryBase() + usable;
        int end = at + RESERVED;
        int[] depths = { 8, 16, 24, 32 };
        int[] kinds = { 1, 2, 3, 4 };
        int n = 0;
        for (int[] r : RESOLUTIONS) {
            int w = r[0], h = r[1];
            if (w * h > usable) continue;
            if (at + 80 + 4 * 48 > end) break;
            int res = at;
            at += 80;
            for (int i = 0; i < 80; i++) mem.writeByte(res + i, 0);
            int[] modes = new int[MODE_KINDS];
            for (int k = 0; k < depths.length; k++) {
                if ((long) w * h * ((depths[k] + 7) / 8) > usable) continue;
                int mi = at;
                at += 48;
                for (int i = 0; i < 48; i++) mem.writeByte(mi + i, 0);
                mem.writeWord(mi + 18, w);
                mem.writeWord(mi + 20, h);
                mem.writeByte(mi + 22, depths[k]);
                mem.writeWord(mi + 24, w);              // HorTotal
                mem.writeWord(mi + 34, h);              // VerTotal
                mem.writeByte(mi + 42, 98);
                mem.writeByte(mi + 43, 14);
                mem.writeLong(mi + 44, w * h * 60);
                modes[kinds[k]] = mi;
            }
            writeAscii(res + 14, "P96-0:");
            writeAscii(res + 20, "AmiJa:" + w + "x" + h);
            mem.writeLong(res + 10, res + 14);          // ln_Name
            mem.writeLong(res + 42, 0x50001000 + (n++ << 16));     // DisplayID
            mem.writeWord(res + 46, w);
            mem.writeWord(res + 48, h);
            mem.writeWord(res + 50, 2);                 // P96F_PUBLIC
            for (int k = 0; k < MODE_KINDS; k++) mem.writeLong(res + 52 + 4 * k, modes[k]);
            mem.writeLong(res + 72, bi);
            addTail(bi + BI_RESOLUTIONS, res);
        }
    }

    private void writeAscii(int addr, String s) {
        for (int i = 0; i < s.length(); i++) mem.writeByte(addr + i, s.charAt(i));
    }

    private void addTail(int list, int node) {
        int tailPred = mem.readLong(list + 8);
        mem.writeLong(node, list + 4);
        mem.writeLong(node + 4, tailPred);
        mem.writeLong(tailPred, node);
        mem.writeLong(list + 8, node);
    }

    private void setColors(int bi, int start, int count) {
        for (int i = start; i < start + count && i < 256; i++) {
            int c = bi + BI_CLUT + 3 * i;
            board.setColor(i, (mem.readByte(c) << 16) | (mem.readByte(c + 1) << 8) | mem.readByte(c + 2));
        }
    }

    private void setGC(int bi, int modeInfo, int border) {
        mem.writeLong(bi + BI_MODE_INFO, modeInfo);
        mem.writeWord(bi + BI_BORDER, border);
        board.setSize(mem.readWord(modeInfo + 18), mem.readWord(modeInfo + 20));
    }

    /** a0 BoardInfo, a1 bitmap memory, d0 bitmap width, d1/d2 offsets, d7 format. */
    private void setPanning(int ptr) {
        int bi = a(ptr, 0);
        int memory = a(ptr, 1);
        int width = dw(ptr, 0) & 0xFFFF;
        int x = dw(ptr, 1);
        int y = dw(ptr, 2);
        int format = d(ptr, 7);
        mem.writeWord(bi + BI_XOFFSET, x);
        mem.writeWord(bi + BI_YOFFSET, y);
        board.setFormat(format);
        board.setBytesPerRow(width * RtgBoard.bytesPerPixel(format));
        board.setOffset(memory - board.memoryBase());
        board.setPanning(x, y);
    }

    private static byte[] loadRom() {
        try (InputStream in = RtgDriver.class.getResourceAsStream("/rtg/rtgcard.rom")) {
            if (in == null) {
                System.err.println("[RTG] Resource /rtg/rtgcard.rom not found: no driver");
                return new byte[0];
            }
            byte[] rom = in.readAllBytes();
            int n = rom.length;
            if (n < 4 + 4 * SYMBOLS || rom[n - 4] != 'A' || rom[n - 3] != 'J' || rom[n - 2] != 'R'
                    || rom[n - 1] != 'T') {
                System.err.println("[RTG] /rtg/rtgcard.rom has no symbol table: no driver");
                return new byte[0];
            }
            return rom;
        } catch (IOException e) {
            System.err.println("[RTG] Cannot read /rtg/rtgcard.rom: " + e.getMessage());
            return new byte[0];
        }
    }
}
