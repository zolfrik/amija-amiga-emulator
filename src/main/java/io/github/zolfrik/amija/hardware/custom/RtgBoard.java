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

/**
 * The AmiJa RTG graphics board: a chunky framebuffer for Picasso96, on the Zorro II bus.
 *
 * <p>It is two AutoConfig boards, as real Zorro II graphics boards are: the <b>video
 * memory</b>, a memory board of 1, 2 or 4 MB that is not added to the system memory list
 * (the driver manages it), and a 64 KB <b>register</b> page. The registers say what the
 * board shows: whether it shows anything at all (the monitor switch), where the visible
 * bitmap starts in the video memory, its size, row length and pixel format, a 256-entry
 * palette, the panning offset and a frame counter.
 *
 * <p>Register page (word registers; a long register is two words, high first):
 * <pre>
 *   $00 PTR      long   argument pointer of a driver command
 *   $04 CMD      word   write: run driver command, reading its arguments at PTR
 *   $06 ID       word   read: $5254 ("RT")
 *   $10 SWITCH   word   bit 0: the board's picture is shown
 *   $12 FORMAT   word   pixel format, Picasso96 numbering (1 = CLUT ... 13 = B5G5R5PC)
 *   $14 WIDTH    word   visible width in pixels
 *   $16 HEIGHT   word   visible height in pixels
 *   $18 BPR      word   bytes per row of the visible bitmap
 *   $1C OFFSET   long   offset of the visible bitmap in the video memory
 *   $20 PANX     word   horizontal panning in pixels
 *   $22 PANY     word   vertical panning in rows
 *   $24 PALIDX   word   palette index of the next PALDATA write
 *   $28 PALDATA  long   $00RRGGBB; the write of the low word stores it and steps PALIDX
 *   $30 FRAMES   long   read: vertical blanks since power-on
 *   $1000        ROM    the Picasso96 driver (see {@link RtgDriver})
 * </pre>
 */
public final class RtgBoard {

    /** Video memory sizes in KB the board can carry. */
    public static final int[] VRAM_SIZES_KB = { 1024, 2048, 4096 };

    public static final int MANUFACTURER = 0x0539;
    public static final int PRODUCT_VRAM = 0x8B;
    public static final int PRODUCT_REGS = 0x8C;

    public static final int REG_PTR = 0x00;
    public static final int REG_CMD = 0x04;
    public static final int REG_ID = 0x06;
    public static final int REG_SWITCH = 0x10;
    public static final int REG_FORMAT = 0x12;
    public static final int REG_WIDTH = 0x14;
    public static final int REG_HEIGHT = 0x16;
    public static final int REG_BPR = 0x18;
    public static final int REG_OFFSET = 0x1C;
    public static final int REG_PANX = 0x20;
    public static final int REG_PANY = 0x22;
    public static final int REG_PALIDX = 0x24;
    public static final int REG_PALDATA = 0x28;
    public static final int REG_FRAMES = 0x30;
    /** Reads 1 while the board's vertical blank interrupt is pending; a write clears it. */
    public static final int REG_IRQ = 0x34;

    /** Pixel formats, in Picasso96's numbering. */
    public static final int RGBFB_CLUT = 1, RGBFB_R8G8B8 = 2, RGBFB_B8G8R8 = 3,
            RGBFB_R5G6B5PC = 4, RGBFB_R5G5B5PC = 5, RGBFB_A8R8G8B8 = 6, RGBFB_A8B8G8R8 = 7,
            RGBFB_R8G8B8A8 = 8, RGBFB_B8G8R8A8 = 9, RGBFB_R5G6B5 = 10, RGBFB_R5G5B5 = 11,
            RGBFB_B5G6R5PC = 12, RGBFB_B5G5R5PC = 13;

    /** Runs a driver command: {@code ptr} is the argument block in Amiga memory. */
    public interface CommandHandler {
        void run(RtgBoard board, int command, int ptr);
    }

    private final byte[] vram;
    private transient boolean accelerated = true;
    private final int[] palette = new int[256];

    private boolean shown;
    /** The driver's display enable: off blanks the picture. */
    private boolean displayOn = true;
    private int format = RGBFB_CLUT;
    private int width;
    private int height;
    private int bytesPerRow;
    private int offset;
    private int panX;
    private int panY;
    private int palIndex;
    private int palHigh;
    private int ptr;
    private int frames;
    /** Bumped by every change of what the board shows; the display compares it. */
    private int changes;

    // Hardware sprite: up to 64x64 two-bit pixels, colour 0 transparent, drawn over the
    // picture at a position relative to its visible top left corner.
    static final int SPRITE_MAX = 64;
    private boolean spriteOn;
    /** Vertical blank interrupt: enabled by the driver, pending until acknowledged. */
    private boolean irqEnabled;
    private boolean irqPending;
    private int spriteX;
    private int spriteY;
    private int spriteW;
    private int spriteH;
    private final byte[] spriteData = new byte[SPRITE_MAX * SPRITE_MAX];
    private final int[] spriteColors = new int[4];

    private final Card memory;
    private final Card registers;
    private transient CommandHandler handler;
    private final transient RtgDriver driver;

    /** A board with {@code vramKb} of video memory, rounded down to a valid size. */
    public RtgBoard(int vramKb) {
        int kb = normalizeKb(vramKb);
        if (kb == 0) throw new IllegalArgumentException("video memory: " + vramKb + " KB");
        vram = new byte[kb * 1024];
        memory = new Card(PRODUCT_VRAM, vram.length, false);
        registers = new Card(PRODUCT_REGS, 0x10000, RtgDriver.romPresent());
        driver = new RtgDriver(this);
        handler = driver;
    }

    /** Access to the Amiga memory for the driver, supplied by Agnus. */
    public void setBus(HdController.Bus bus) {
        driver.setMemory(new io.github.zolfrik.amija.hostfs.GuestMemory() {
            @Override public int readByte(int addr) { return bus.readByte(addr); }
            @Override public void writeByte(int addr, int value) { bus.writeByte(addr, value); }
        });
    }

    /** The largest valid video memory size not above {@code kb}, or 0. */
    public static int normalizeKb(int kb) {
        int r = 0;
        for (int s : VRAM_SIZES_KB) if (kb >= s) r = s;
        return r;
    }

    public void setCommandHandler(CommandHandler h) {
        handler = h;
    }

    /** The video memory board in the AutoConfig chain. */
    public AutoConfigDevice memoryCard() {
        return memory;
    }

    /** The register board in the AutoConfig chain. */
    public AutoConfigDevice registerCard() {
        return registers;
    }

    public int vramSize() {
        return vram.length;
    }

    /** The video memory itself (the display reads it, the driver commands draw into it). */
    public byte[] vram() {
        return vram;
    }

    /**
     * Something for the emulator to do at every reset of the board (power-on and the
     * Amiga's resets), when no filesystem of the Amiga holds its volumes; null for nothing.
     */
    public void setResetHook(Runnable hook) {
        this.resetHook = hook;
    }

    private transient Runnable resetHook;

    public void reset() {
        Runnable hook = resetHook;
        if (hook != null) hook.run();
        memory.reset();
        registers.reset();
        shown = false;
        displayOn = true;
        ptr = 0;
        spriteOn = false;
        irqEnabled = false;
        irqPending = false;
        changes++;
    }

    // =========================================================================
    // What the board shows
    // =========================================================================

    public boolean shown() { return shown; }

    /** Whether the driver offers Picasso96 the board's drawing engine (default on). */
    public boolean accelerated() { return accelerated; }
    public void setAccelerated(boolean on) { accelerated = on; }
    public boolean displayOn() { return displayOn; }
    public int format() { return format; }
    public int width() { return width; }
    public int height() { return height; }
    public int bytesPerRow() { return bytesPerRow; }
    public int offset() { return offset; }
    public int panX() { return panX; }
    public int panY() { return panY; }
    public int frames() { return frames; }
    public int changes() { return changes; }

    public void setShown(boolean on) { shown = on; changes++; }
    public void setDisplayOn(boolean on) { displayOn = on; changes++; }
    public void setFormat(int f) { format = f; changes++; }
    public void setSize(int w, int h) { width = w; height = h; changes++; }
    public void setBytesPerRow(int bpr) { bytesPerRow = bpr; changes++; }
    public void setOffset(int off) { offset = off; changes++; }
    public void setPanning(int x, int y) { panX = x; panY = y; changes++; }

    public boolean spriteOn() { return spriteOn; }
    public void setSpriteOn(boolean on) { spriteOn = on; }
    public void setSpritePosition(int x, int y) { spriteX = x; spriteY = y; }
    public void setSpriteColor(int index, int rgb) { spriteColors[index & 3] = rgb & 0xFFFFFF; }

    /** The sprite's image: {@code w x h} pixel values 0-3, row after row. */
    public void setSpriteImage(int w, int h, byte[] pixels) {
        spriteW = Math.min(w, SPRITE_MAX);
        spriteH = Math.min(h, SPRITE_MAX);
        java.util.Arrays.fill(spriteData, (byte) 0);
        for (int y = 0; y < spriteH; y++) {
            System.arraycopy(pixels, y * w, spriteData, y * SPRITE_MAX, spriteW);
        }
    }

    /** Sets a palette entry to {@code rgb} ($RRGGBB). */
    public void setColor(int index, int rgb) {
        palette[index & 0xFF] = rgb & 0xFFFFFF;
        changes++;
    }

    public int color(int index) {
        return palette[index & 0xFF];
    }

    /** Bytes one pixel of {@code format} takes. */
    public static int bytesPerPixel(int format) {
        return switch (format) {
            case RGBFB_CLUT -> 1;
            case RGBFB_R8G8B8, RGBFB_B8G8R8 -> 3;
            case RGBFB_A8R8G8B8, RGBFB_A8B8G8R8, RGBFB_R8G8B8A8, RGBFB_B8G8R8A8 -> 4;
            default -> 2;
        };
    }

    /** A vertical blank of the board. */
    public void vblank() {
        frames++;
        if (irqEnabled) irqPending = true;
    }

    /** Enables or disables the vertical blank interrupt; disabling drops a pending one. */
    public void setInterruptEnabled(boolean on) {
        irqEnabled = on;
        if (!on) irqPending = false;
    }

    public boolean interruptEnabled() {
        return irqEnabled;
    }

    /** True while the board holds the PORTS interrupt line low. */
    public boolean interruptAsserted() {
        return irqPending;
    }

    /**
     * What the board shows at one instant, copied so that another thread can convert it while
     * the Amiga changes screen. The video memory is not part of it and is read live.
     */
    public static final class Picture {
        private boolean shown;
        private boolean displayOn;
        private int format;
        private int width;
        private int height;
        private int bytesPerRow;
        private int base;
        private final int[] palette = new int[256];
        private boolean spriteOn;
        private int spriteX;
        private int spriteY;
        private int spriteW;
        private int spriteH;
        private final byte[] spriteData = new byte[SPRITE_MAX * SPRITE_MAX];
        private final int[] spriteColors = new int[4];
        private byte[] vram;

        /** True when the board's picture is on screen and not empty. */
        public boolean shown() { return shown; }
        public int width() { return width; }
        public int height() { return height; }

        /** Forgets the picture: {@link #shown()} is false. */
        public void clear() {
            shown = false;
            vram = null;
        }

        /**
         * Converts the visible picture to $RRGGBB pixels, {@code width} by {@code height}, rows
         * {@code stride} apart in {@code out}. Pixels outside the video memory are black.
         */
        public void render(int[] out, int stride) {
            if (!displayOn) {
                for (int y = 0; y < height; y++) java.util.Arrays.fill(out, y * stride, y * stride + width, 0);
                return;
            }
            int bpp = bytesPerPixel(format);
            for (int y = 0; y < height; y++) {
                int src = base + y * bytesPerRow;
                int dst = y * stride;
                for (int x = 0; x < width; x++, src += bpp) {
                    out[dst + x] = (src >= 0 && src + bpp <= vram.length) ? pixel(src) : 0;
                }
            }
            if (spriteOn) drawSprite(out, stride);
        }

        private void drawSprite(int[] out, int stride) {
            for (int y = 0; y < spriteH; y++) {
                int sy = spriteY + y;
                if (sy < 0 || sy >= height) continue;
                for (int x = 0; x < spriteW; x++) {
                    int sx = spriteX + x;
                    int v = spriteData[y * SPRITE_MAX + x];
                    if (v != 0 && sx >= 0 && sx < width) out[sy * stride + sx] = spriteColors[v];
                }
            }
        }

        private int b(int i) {
            return vram[i] & 0xFF;
        }

        private int pixel(int i) {
            return switch (format) {
                case RGBFB_CLUT -> palette[b(i)];
                case RGBFB_R8G8B8 -> rgb(b(i), b(i + 1), b(i + 2));
                case RGBFB_B8G8R8 -> rgb(b(i + 2), b(i + 1), b(i));
                case RGBFB_A8R8G8B8 -> rgb(b(i + 1), b(i + 2), b(i + 3));
                case RGBFB_A8B8G8R8 -> rgb(b(i + 3), b(i + 2), b(i + 1));
                case RGBFB_R8G8B8A8 -> rgb(b(i), b(i + 1), b(i + 2));
                case RGBFB_B8G8R8A8 -> rgb(b(i + 2), b(i + 1), b(i));
                case RGBFB_R5G6B5 -> rgb565((b(i) << 8) | b(i + 1));
                case RGBFB_R5G6B5PC -> rgb565((b(i + 1) << 8) | b(i));
                case RGBFB_R5G5B5 -> rgb555((b(i) << 8) | b(i + 1));
                case RGBFB_R5G5B5PC -> rgb555((b(i + 1) << 8) | b(i));
                case RGBFB_B5G6R5PC -> bgr565((b(i + 1) << 8) | b(i));
                case RGBFB_B5G5R5PC -> bgr555((b(i + 1) << 8) | b(i));
                default -> 0;
            };
        }
    }

    /** Copies what the board shows now into {@code p}. */
    public void capture(Picture p) {
        p.shown = shown && width > 0 && height > 0;
        p.displayOn = displayOn;
        p.format = format;
        p.width = width;
        p.height = height;
        p.bytesPerRow = bytesPerRow;
        p.base = offset + panY * bytesPerRow + panX * bytesPerPixel(format);
        p.vram = vram;
        System.arraycopy(palette, 0, p.palette, 0, palette.length);
        p.spriteOn = spriteOn;
        if (spriteOn) {
            p.spriteX = spriteX;
            p.spriteY = spriteY;
            p.spriteW = spriteW;
            p.spriteH = spriteH;
            System.arraycopy(spriteData, 0, p.spriteData, 0, spriteData.length);
            System.arraycopy(spriteColors, 0, p.spriteColors, 0, spriteColors.length);
        }
    }

    /** Converts what the board shows now (see {@link Picture#render}). */
    public void render(int[] out, int stride) {
        Picture p = new Picture();
        capture(p);
        p.render(out, stride);
    }

    private static int rgb(int r, int g, int b) {
        return (r << 16) | (g << 8) | b;
    }

    private static int five(int v) {
        return (v << 3) | (v >> 2);
    }

    private static int six(int v) {
        return (v << 2) | (v >> 4);
    }

    private static int rgb565(int w) {
        return rgb(five((w >> 11) & 31), six((w >> 5) & 63), five(w & 31));
    }

    private static int rgb555(int w) {
        return rgb(five((w >> 10) & 31), five((w >> 5) & 31), five(w & 31));
    }

    private static int bgr565(int w) {
        return rgb(five(w & 31), six((w >> 5) & 63), five((w >> 11) & 31));
    }

    private static int bgr555(int w) {
        return rgb(five(w & 31), five((w >> 5) & 31), five((w >> 10) & 31));
    }

    // =========================================================================
    // Bus access
    // =========================================================================

    /** True when the video memory board is configured and {@code addr} falls in it. */
    public boolean inMemory(int addr) {
        return memory.mapped() && addr >= memory.base && addr < memory.base + vram.length;
    }

    /** True when the register board is configured and {@code addr} falls in its page. */
    public boolean inRegisters(int addr) {
        return registers.mapped() && (addr & 0xFF0000) == registers.base;
    }

    public int memoryBase() { return memory.base; }
    public int registerBase() { return registers.base; }
    public boolean memoryMapped() { return memory.mapped(); }
    public boolean registersMapped() { return registers.mapped(); }

    public int readByte(int addr) {
        return vram[addr - memory.base] & 0xFF;
    }

    public int readWord(int addr) {
        int i = (addr & ~1) - memory.base;
        return ((vram[i] & 0xFF) << 8) | (vram[i + 1] & 0xFF);
    }

    public void writeByte(int addr, int value) {
        vram[addr - memory.base] = (byte) value;
    }

    public void writeWord(int addr, int value) {
        int i = (addr & ~1) - memory.base;
        vram[i] = (byte) (value >> 8);
        vram[i + 1] = (byte) value;
    }

    /** A word register read at the page offset {@code off}. */
    public int readRegister(int off) {
        if (off >= RtgDriver.ROM_OFFSET) return RtgDriver.romWord(off & 0xFFFE);
        return switch (off & 0xFFFE) {
            case REG_PTR -> ptr >>> 16;
            case REG_PTR + 2 -> ptr & 0xFFFF;
            case REG_ID -> 0x5254;
            case REG_SWITCH -> shown ? 1 : 0;
            case REG_FORMAT -> format;
            case REG_WIDTH -> width;
            case REG_HEIGHT -> height;
            case REG_BPR -> bytesPerRow;
            case REG_OFFSET -> offset >>> 16;
            case REG_OFFSET + 2 -> offset & 0xFFFF;
            case REG_PANX -> panX;
            case REG_PANY -> panY;
            case REG_PALIDX -> palIndex;
            case REG_FRAMES -> frames >>> 16;
            case REG_FRAMES + 2 -> frames & 0xFFFF;
            case REG_IRQ -> irqPending ? 1 : 0;
            default -> 0;
        };
    }

    /** A word register write at the page offset {@code off}. */
    public void writeRegister(int off, int value) {
        value &= 0xFFFF;
        switch (off & 0xFFFE) {
            case REG_PTR -> ptr = (ptr & 0xFFFF) | (value << 16);
            case REG_PTR + 2 -> ptr = (ptr & 0xFFFF0000) | value;
            case REG_CMD -> {
                CommandHandler h = handler;
                if (h != null) h.run(this, value, ptr);
            }
            case REG_SWITCH -> setShown((value & 1) != 0);
            case REG_FORMAT -> setFormat(value);
            case REG_WIDTH -> setSize(value, height);
            case REG_HEIGHT -> setSize(width, value);
            case REG_BPR -> setBytesPerRow(value);
            case REG_OFFSET -> setOffset((offset & 0xFFFF) | (value << 16));
            case REG_OFFSET + 2 -> setOffset((offset & 0xFFFF0000) | value);
            case REG_PANX -> setPanning(value, panY);
            case REG_PANY -> setPanning(panX, value);
            case REG_PALIDX -> palIndex = value & 0xFF;
            case REG_IRQ -> irqPending = false;
            case REG_PALDATA -> palHigh = value & 0xFF;
            case REG_PALDATA + 2 -> {
                setColor(palIndex, (palHigh << 16) | value);
                palIndex = (palIndex + 1) & 0xFF;
            }
            default -> { }
        }
    }

    // =========================================================================
    // AutoConfig
    // =========================================================================

    /** One of the two boards: its descriptor and AutoConfig state. */
    static final class Card implements AutoConfigDevice {

        private static final int ERT_ZORROII = 0xC0;
        private static final int UNCONFIGURED = 0, CONFIGURED = 1, SHUTUP = 2;

        private static final int ERTF_DIAGVALID = 0x10;

        private final int product;
        private final int size;
        private final boolean rom;
        int state = UNCONFIGURED;
        int base;

        Card(int product, int size, boolean rom) {
            this.product = product;
            this.size = size;
            this.rom = rom;
        }

        boolean mapped() {
            return state == CONFIGURED;
        }

        int size() {
            return size;
        }

        private int sizeBits() {
            return switch (size >> 16) {
                case 0x01 -> 0b001;
                case 0x10 -> 0b101;
                case 0x20 -> 0b110;
                case 0x40 -> 0b111;
                default -> 0b000;
            };
        }

        private int descriptorByte(int idx) {
            int serial = 0x414D4A47; // "AMJG"
            return switch (idx) {
                case 0x0 -> ERT_ZORROII | (rom ? ERTF_DIAGVALID : 0) | sizeBits();
                case 0x1 -> product;
                case 0x4 -> (MANUFACTURER >> 8) & 0xFF;
                case 0x5 -> MANUFACTURER & 0xFF;
                case 0x6 -> (serial >>> 24) & 0xFF;
                case 0x7 -> (serial >>> 16) & 0xFF;
                case 0x8 -> (serial >>> 8) & 0xFF;
                case 0x9 -> serial & 0xFF;
                case 0xA -> rom ? (RtgDriver.ROM_OFFSET >> 8) & 0xFF : 0;
                case 0xB -> rom ? RtgDriver.ROM_OFFSET & 0xFF : 0;
                default -> 0x00;
            };
        }

        @Override public boolean autoconfiguring() { return state == UNCONFIGURED; }

        @Override public int configuredBaseAddr() { return base; }

        @Override
        public void reset() {
            state = UNCONFIGURED;
            base = 0;
        }

        @Override
        public int peekConfigByte(int addr) {
            if (state != UNCONFIGURED) return 0xFF;
            int off = addr & 0xFF;
            int r = 0xFF;
            if ((off & 1) == 0 && off < 0x40) {
                int b = descriptorByte(off >> 2);
                int nibble = ((off & 2) != 0) ? (b & 0x0F) : ((b >> 4) & 0x0F);
                r = (off < 4) ? (nibble << 4) : (~(nibble << 4) & 0xFF);
            } else if (off == 0x40 || off == 0x42) {
                r = 0x00;
            }
            return r & 0xFF;
        }

        @Override
        public boolean pokeConfigByte(int addr, int value) {
            if (state != UNCONFIGURED) return false;
            switch (addr & 0xFF) {
                case 0x4A -> {
                    base = (base & 0xF00000) | ((value & 0xF0) << 12);
                    return false;
                }
                case 0x48 -> {
                    base = (base & 0x0F0000) | ((value & 0xF0) << 16);
                    state = CONFIGURED;
                    return true;
                }
                case 0x4C -> {
                    state = SHUTUP;
                    return false;
                }
                default -> {
                    return false;
                }
            }
        }
    }
}
