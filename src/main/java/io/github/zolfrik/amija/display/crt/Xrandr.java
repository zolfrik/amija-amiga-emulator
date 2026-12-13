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

package io.github.zolfrik.amija.display.crt;

import java.lang.foreign.AddressLayout;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The few calls of {@code libX11} and {@code libXrandr} the CRT output needs, through the
 * Foreign Function API, with the structures of the 64-bit Linux ABI (x86-64 and ARM64 share
 * it). The libraries are looked up when this class loads; without them {@link #LOADED} is
 * false and nothing else may be called.
 *
 * <p>X errors go to a process-wide handler, which the toolkit of the JVM owns. Every request
 * that can fail runs in {@link #guarded}, which swaps in a handler that only records the
 * error, waits for the server's answer and puts the previous handler back, so a refused mode
 * is a return code and never the end of the process.
 */
final class Xrandr {

    // XRRScreenResources
    static final int RES_NCRTC = 16;
    static final int RES_CRTCS = 24;
    static final int RES_NOUTPUT = 32;
    static final int RES_OUTPUTS = 40;
    static final int RES_NMODE = 48;
    static final int RES_MODES = 56;
    // XRRModeInfo
    static final int MODE_SIZE = 80;
    static final int MODE_ID = 0;
    static final int MODE_WIDTH = 8;
    static final int MODE_HEIGHT = 12;
    static final int MODE_DOT_CLOCK = 16;
    static final int MODE_HSYNC_START = 24;
    static final int MODE_HSYNC_END = 28;
    static final int MODE_HTOTAL = 32;
    static final int MODE_HSKEW = 36;
    static final int MODE_VSYNC_START = 40;
    static final int MODE_VSYNC_END = 44;
    static final int MODE_VTOTAL = 48;
    static final int MODE_NAME = 56;
    static final int MODE_NAME_LENGTH = 64;
    static final int MODE_FLAGS = 72;
    static final long FLAG_HSYNC_NEGATIVE = 0x2;
    static final long FLAG_VSYNC_NEGATIVE = 0x8;
    static final long FLAG_INTERLACE = 0x10;
    static final long FLAG_DOUBLE_SCAN = 0x20;
    // XRROutputInfo
    static final int OUT_CRTC = 8;
    static final int OUT_NAME = 16;
    static final int OUT_NAME_LEN = 24;
    static final int OUT_CONNECTION = 48;
    static final int OUT_NMODE = 80;
    static final int OUT_MODES = 88;
    static final int CONNECTED = 0;
    // XRRCrtcInfo
    static final int CRTC_X = 8;
    static final int CRTC_Y = 12;
    static final int CRTC_WIDTH = 16;
    static final int CRTC_HEIGHT = 20;
    static final int CRTC_MODE = 24;
    static final int CRTC_ROTATION = 32;
    static final int CRTC_NOUTPUT = 36;
    static final int CRTC_OUTPUTS = 40;
    // XErrorEvent
    static final int ERROR_CODE = 32;

    static final boolean LOADED;
    private static final MethodHandle OPEN_DISPLAY;
    private static final MethodHandle CLOSE_DISPLAY;
    private static final MethodHandle DEFAULT_ROOT;
    private static final MethodHandle DEFAULT_SCREEN;
    private static final MethodHandle DISPLAY_WIDTH;
    private static final MethodHandle DISPLAY_HEIGHT;
    private static final MethodHandle DISPLAY_WIDTH_MM;
    private static final MethodHandle DISPLAY_HEIGHT_MM;
    private static final MethodHandle SYNC;
    private static final MethodHandle SET_ERROR_HANDLER;
    private static final MethodHandle GET_RESOURCES;
    private static final MethodHandle FREE_RESOURCES;
    private static final MethodHandle GET_OUTPUT_INFO;
    private static final MethodHandle FREE_OUTPUT_INFO;
    private static final MethodHandle GET_CRTC_INFO;
    private static final MethodHandle FREE_CRTC_INFO;
    private static final MethodHandle GET_OUTPUT_PRIMARY;
    private static final MethodHandle CREATE_MODE;
    private static final MethodHandle DESTROY_MODE;
    private static final MethodHandle ADD_OUTPUT_MODE;
    private static final MethodHandle DELETE_OUTPUT_MODE;
    private static final MethodHandle SET_CRTC_CONFIG;
    private static final MethodHandle SET_SCREEN_SIZE;
    private static final MethodHandle GET_GEOMETRY;
    private static final MethodHandle GET_SCREEN_SIZE_RANGE;
    private static final MemorySegment RECORDING_HANDLER;

    /** The code of the last X error a {@link #guarded} request met; 0 = none. */
    private static volatile int lastError;

    static {
        boolean ok = false;
        MethodHandle[] h = new MethodHandle[25];
        MemorySegment handler = MemorySegment.NULL;
        try {
            Linker linker = Linker.nativeLinker();
            SymbolLookup x11 = SymbolLookup.libraryLookup("libX11.so.6", Arena.global());
            SymbolLookup xrr = SymbolLookup.libraryLookup("libXrandr.so.2", Arena.global());
            ValueLayout a = ValueLayout.ADDRESS;
            ValueLayout i = ValueLayout.JAVA_INT;
            ValueLayout l = ValueLayout.JAVA_LONG;
            ValueLayout s = ValueLayout.JAVA_SHORT;
            h[0] = linker.downcallHandle(x11.find("XOpenDisplay").orElseThrow(),
                    FunctionDescriptor.of(a, a));
            h[1] = linker.downcallHandle(x11.find("XCloseDisplay").orElseThrow(),
                    FunctionDescriptor.of(i, a));
            h[2] = linker.downcallHandle(x11.find("XDefaultRootWindow").orElseThrow(),
                    FunctionDescriptor.of(l, a));
            h[3] = linker.downcallHandle(x11.find("XDefaultScreen").orElseThrow(),
                    FunctionDescriptor.of(i, a));
            h[4] = linker.downcallHandle(x11.find("XDisplayWidth").orElseThrow(),
                    FunctionDescriptor.of(i, a, i));
            h[5] = linker.downcallHandle(x11.find("XDisplayHeight").orElseThrow(),
                    FunctionDescriptor.of(i, a, i));
            h[6] = linker.downcallHandle(x11.find("XDisplayWidthMM").orElseThrow(),
                    FunctionDescriptor.of(i, a, i));
            h[7] = linker.downcallHandle(x11.find("XDisplayHeightMM").orElseThrow(),
                    FunctionDescriptor.of(i, a, i));
            h[8] = linker.downcallHandle(x11.find("XSync").orElseThrow(),
                    FunctionDescriptor.of(i, a, i));
            h[9] = linker.downcallHandle(x11.find("XSetErrorHandler").orElseThrow(),
                    FunctionDescriptor.of(a, a));
            h[10] = linker.downcallHandle(
                    xrr.find("XRRGetScreenResourcesCurrent").orElseThrow(),
                    FunctionDescriptor.of(a, a, l));
            h[11] = linker.downcallHandle(xrr.find("XRRFreeScreenResources").orElseThrow(),
                    FunctionDescriptor.ofVoid(a));
            h[12] = linker.downcallHandle(xrr.find("XRRGetOutputInfo").orElseThrow(),
                    FunctionDescriptor.of(a, a, a, l));
            h[13] = linker.downcallHandle(xrr.find("XRRFreeOutputInfo").orElseThrow(),
                    FunctionDescriptor.ofVoid(a));
            h[14] = linker.downcallHandle(xrr.find("XRRGetCrtcInfo").orElseThrow(),
                    FunctionDescriptor.of(a, a, a, l));
            h[15] = linker.downcallHandle(xrr.find("XRRFreeCrtcInfo").orElseThrow(),
                    FunctionDescriptor.ofVoid(a));
            h[16] = linker.downcallHandle(xrr.find("XRRGetOutputPrimary").orElseThrow(),
                    FunctionDescriptor.of(l, a, l));
            h[17] = linker.downcallHandle(xrr.find("XRRCreateMode").orElseThrow(),
                    FunctionDescriptor.of(l, a, l, a));
            h[18] = linker.downcallHandle(xrr.find("XRRDestroyMode").orElseThrow(),
                    FunctionDescriptor.ofVoid(a, l));
            h[19] = linker.downcallHandle(xrr.find("XRRAddOutputMode").orElseThrow(),
                    FunctionDescriptor.ofVoid(a, l, l));
            h[20] = linker.downcallHandle(xrr.find("XRRDeleteOutputMode").orElseThrow(),
                    FunctionDescriptor.ofVoid(a, l, l));
            h[21] = linker.downcallHandle(xrr.find("XRRSetCrtcConfig").orElseThrow(),
                    FunctionDescriptor.of(i, a, a, l, l, i, i, l, s, a, i));
            h[22] = linker.downcallHandle(xrr.find("XRRSetScreenSize").orElseThrow(),
                    FunctionDescriptor.ofVoid(a, l, i, i, i, i));
            h[23] = linker.downcallHandle(xrr.find("XRRGetScreenSizeRange").orElseThrow(),
                    FunctionDescriptor.of(i, a, l, a, a, a, a));
            h[24] = linker.downcallHandle(x11.find("XGetGeometry").orElseThrow(),
                    FunctionDescriptor.of(i, a, l, a, a, a, a, a, a, a));
            MethodHandle record = MethodHandles.lookup().findStatic(Xrandr.class,
                    "recordError", MethodType.methodType(int.class, MemorySegment.class,
                            MemorySegment.class));
            // XErrorEvent: 40 bytes, the error code at ERROR_CODE.
            AddressLayout event = ValueLayout.ADDRESS.withTargetLayout(
                    MemoryLayout.sequenceLayout(40, ValueLayout.JAVA_BYTE));
            handler = linker.upcallStub(record, FunctionDescriptor.of(i, a, event),
                    Arena.global());
            ok = true;
        } catch (Throwable t) {
            ok = false;
        }
        LOADED = ok;
        OPEN_DISPLAY = h[0];
        CLOSE_DISPLAY = h[1];
        DEFAULT_ROOT = h[2];
        DEFAULT_SCREEN = h[3];
        DISPLAY_WIDTH = h[4];
        DISPLAY_HEIGHT = h[5];
        DISPLAY_WIDTH_MM = h[6];
        DISPLAY_HEIGHT_MM = h[7];
        SYNC = h[8];
        SET_ERROR_HANDLER = h[9];
        GET_RESOURCES = h[10];
        FREE_RESOURCES = h[11];
        GET_OUTPUT_INFO = h[12];
        FREE_OUTPUT_INFO = h[13];
        GET_CRTC_INFO = h[14];
        FREE_CRTC_INFO = h[15];
        GET_OUTPUT_PRIMARY = h[16];
        CREATE_MODE = h[17];
        DESTROY_MODE = h[18];
        ADD_OUTPUT_MODE = h[19];
        DELETE_OUTPUT_MODE = h[20];
        SET_CRTC_CONFIG = h[21];
        SET_SCREEN_SIZE = h[22];
        GET_SCREEN_SIZE_RANGE = h[23];
        GET_GEOMETRY = h[24];
        RECORDING_HANDLER = handler;
    }

    private Xrandr() {
    }

    /** The error handler swapped in by {@link #guarded}: records the code and goes on. */
    @SuppressWarnings("unused")
    private static int recordError(MemorySegment display, MemorySegment event) {
        lastError = Byte.toUnsignedInt(event.get(ValueLayout.JAVA_BYTE, ERROR_CODE));
        return 0;
    }

    /** A request that can fail. */
    interface Request {
        void run() throws Throwable;
    }

    /**
     * Runs {@code r} with errors recorded instead of fatal, then waits for the server.
     *
     * @return 0, or the code of the first X error the request met
     */
    static int guarded(MemorySegment dpy, Request r) {
        lastError = 0;
        MemorySegment previous = MemorySegment.NULL;
        try {
            previous = (MemorySegment) SET_ERROR_HANDLER.invokeExact(RECORDING_HANDLER);
            r.run();
            int ignored = (int) SYNC.invokeExact(dpy, 0);
        } catch (Throwable t) {
            if (lastError == 0) {
                lastError = -1;
            }
        } finally {
            try {
                MemorySegment ignored = (MemorySegment) SET_ERROR_HANDLER.invokeExact(previous);
            } catch (Throwable t) {
                // Nothing else to put back.
            }
        }
        return lastError;
    }

    static MemorySegment openDisplay() throws Throwable {
        return (MemorySegment) OPEN_DISPLAY.invokeExact(MemorySegment.NULL);
    }

    static void closeDisplay(MemorySegment dpy) throws Throwable {
        int ignored = (int) CLOSE_DISPLAY.invokeExact(dpy);
    }

    static long root(MemorySegment dpy) throws Throwable {
        return (long) DEFAULT_ROOT.invokeExact(dpy);
    }

    /**
     * Width, height, millimetres wide and high of the default screen now. The size is the root
     * window's, asked of the server: the library's own copy is the one of when the connection
     * opened. The millimetres follow from it, at the dots per millimetre of that moment.
     */
    static int[] screenSize(MemorySegment dpy, long root) throws Throwable {
        int screen = (int) DEFAULT_SCREEN.invokeExact(dpy);
        int w0 = (int) DISPLAY_WIDTH.invokeExact(dpy, screen);
        int h0 = (int) DISPLAY_HEIGHT.invokeExact(dpy, screen);
        int mmw = (int) DISPLAY_WIDTH_MM.invokeExact(dpy, screen);
        int mmh = (int) DISPLAY_HEIGHT_MM.invokeExact(dpy, screen);
        try (Arena arena = Arena.ofConfined()) {
            // Root window (8 bytes), then x, y, width, height, border and depth.
            MemorySegment v = arena.allocate(32, 8);
            int ok = (int) GET_GEOMETRY.invokeExact(dpy, root, v, v.asSlice(8), v.asSlice(12),
                    v.asSlice(16), v.asSlice(20), v.asSlice(24), v.asSlice(28));
            if (ok == 0) {
                throw new IllegalStateException("no root window geometry");
            }
            int w = v.get(ValueLayout.JAVA_INT, 16);
            int h = v.get(ValueLayout.JAVA_INT, 20);
            return new int[]{w, h, X11CrtDisplays.scaleMm(mmw, w0, w),
                    X11CrtDisplays.scaleMm(mmh, h0, h)};
        }
    }

    /** Largest screen the server allows: width, height; {@code null} if it does not say. */
    static int[] maxScreenSize(MemorySegment dpy, long root) throws Throwable {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment v = arena.allocate(ValueLayout.JAVA_INT, 4);
            int ok = (int) GET_SCREEN_SIZE_RANGE.invokeExact(dpy, root, v,
                    v.asSlice(4), v.asSlice(8), v.asSlice(12));
            return ok == 0 ? null : new int[]{v.getAtIndex(ValueLayout.JAVA_INT, 2),
                    v.getAtIndex(ValueLayout.JAVA_INT, 3)};
        }
    }

    static int setScreenSize(MemorySegment dpy, long root, int w, int h, int mmw, int mmh) {
        return guarded(dpy, () -> SET_SCREEN_SIZE.invokeExact(dpy, root, w, h, mmw, mmh));
    }

    // ---------------------------------------------------------------------
    // Snapshots of the server's state, copied out of its structures

    /** A mode as the server lists it. */
    record ModeInfo(long id, String name, int width, int height, long dotClock, int hSyncStart,
                    int hSyncEnd, int hTotal, int vSyncStart, int vSyncEnd, int vTotal,
                    long flags) {
        boolean interlaced() {
            return (flags & FLAG_INTERLACE) != 0;
        }
    }

    /** An output: its id, name, connection, CRTC (0 = none) and modes. */
    record OutputInfo(long id, String name, boolean connected, long crtc, long[] modes) {
    }

    /** A CRTC: where it is, what it shows, in which rotation, to which outputs. */
    record CrtcInfo(long id, int index, int x, int y, int width, int height, long mode,
                    short rotation, long[] outputs) {
    }

    /** The server's resources at one moment. */
    record Resources(List<ModeInfo> modes, List<OutputInfo> outputs, List<CrtcInfo> crtcs,
                     long primary) {
        ModeInfo mode(long id) {
            for (ModeInfo m : modes) {
                if (m.id() == id) {
                    return m;
                }
            }
            return null;
        }

        CrtcInfo crtc(long id) {
            for (CrtcInfo c : crtcs) {
                if (c.id() == id) {
                    return c;
                }
            }
            return null;
        }
    }

    /** Reads the screen's resources. */
    static Resources resources(MemorySegment dpy, long root) throws Throwable {
        MemorySegment res = ((MemorySegment) GET_RESOURCES.invokeExact(dpy, root))
                .reinterpret(64);
        if (res.address() == 0) {
            throw new IllegalStateException("no screen resources");
        }
        try {
            List<ModeInfo> modes = new ArrayList<>();
            int nmode = res.get(ValueLayout.JAVA_INT, RES_NMODE);
            MemorySegment mp = res.get(ValueLayout.ADDRESS, RES_MODES)
                    .reinterpret((long) nmode * MODE_SIZE);
            for (int i = 0; i < nmode; i++) {
                modes.add(readMode(mp.asSlice((long) i * MODE_SIZE, MODE_SIZE)));
            }
            List<CrtcInfo> crtcs = new ArrayList<>();
            int ncrtc = res.get(ValueLayout.JAVA_INT, RES_NCRTC);
            MemorySegment cp = res.get(ValueLayout.ADDRESS, RES_CRTCS).reinterpret(8L * ncrtc);
            for (int i = 0; i < ncrtc; i++) {
                long id = cp.getAtIndex(ValueLayout.JAVA_LONG, i);
                MemorySegment ci = ((MemorySegment) GET_CRTC_INFO.invokeExact(dpy, res, id))
                        .reinterpret(64);
                if (ci.address() == 0) {
                    continue;
                }
                try {
                    int no = ci.get(ValueLayout.JAVA_INT, CRTC_NOUTPUT);
                    crtcs.add(new CrtcInfo(id, i, ci.get(ValueLayout.JAVA_INT, CRTC_X),
                            ci.get(ValueLayout.JAVA_INT, CRTC_Y),
                            ci.get(ValueLayout.JAVA_INT, CRTC_WIDTH),
                            ci.get(ValueLayout.JAVA_INT, CRTC_HEIGHT),
                            ci.get(ValueLayout.JAVA_LONG, CRTC_MODE),
                            ci.get(ValueLayout.JAVA_SHORT, CRTC_ROTATION),
                            longs(ci.get(ValueLayout.ADDRESS, CRTC_OUTPUTS), no)));
                } finally {
                    FREE_CRTC_INFO.invokeExact(ci);
                }
            }
            List<OutputInfo> outputs = new ArrayList<>();
            int nout = res.get(ValueLayout.JAVA_INT, RES_NOUTPUT);
            MemorySegment op = res.get(ValueLayout.ADDRESS, RES_OUTPUTS).reinterpret(8L * nout);
            for (int i = 0; i < nout; i++) {
                long id = op.getAtIndex(ValueLayout.JAVA_LONG, i);
                MemorySegment oi = ((MemorySegment) GET_OUTPUT_INFO.invokeExact(dpy, res, id))
                        .reinterpret(96);
                if (oi.address() == 0) {
                    continue;
                }
                try {
                    int len = oi.get(ValueLayout.JAVA_INT, OUT_NAME_LEN);
                    String name = new String(oi.get(ValueLayout.ADDRESS, OUT_NAME)
                            .reinterpret(len).toArray(ValueLayout.JAVA_BYTE),
                            StandardCharsets.UTF_8);
                    outputs.add(new OutputInfo(id, name,
                            oi.get(ValueLayout.JAVA_SHORT, OUT_CONNECTION) == CONNECTED,
                            oi.get(ValueLayout.JAVA_LONG, OUT_CRTC),
                            longs(oi.get(ValueLayout.ADDRESS, OUT_MODES),
                                    oi.get(ValueLayout.JAVA_INT, OUT_NMODE))));
                } finally {
                    FREE_OUTPUT_INFO.invokeExact(oi);
                }
            }
            long primary = (long) GET_OUTPUT_PRIMARY.invokeExact(dpy, root);
            return new Resources(modes, outputs, crtcs, primary);
        } finally {
            FREE_RESOURCES.invokeExact(res);
        }
    }

    private static long[] longs(MemorySegment p, int n) {
        if (n <= 0 || p.address() == 0) {
            return new long[0];
        }
        return p.reinterpret(8L * n).toArray(ValueLayout.JAVA_LONG);
    }

    /** One {@code XRRModeInfo} copied out. */
    static ModeInfo readMode(MemorySegment m) {
        int len = m.get(ValueLayout.JAVA_INT, MODE_NAME_LENGTH);
        MemorySegment np = m.get(ValueLayout.ADDRESS, MODE_NAME);
        String name = np.address() == 0 || len <= 0 ? ""
                : new String(np.reinterpret(len).toArray(ValueLayout.JAVA_BYTE),
                StandardCharsets.UTF_8);
        return new ModeInfo(m.get(ValueLayout.JAVA_LONG, MODE_ID), name,
                m.get(ValueLayout.JAVA_INT, MODE_WIDTH), m.get(ValueLayout.JAVA_INT, MODE_HEIGHT),
                m.get(ValueLayout.JAVA_LONG, MODE_DOT_CLOCK),
                m.get(ValueLayout.JAVA_INT, MODE_HSYNC_START),
                m.get(ValueLayout.JAVA_INT, MODE_HSYNC_END),
                m.get(ValueLayout.JAVA_INT, MODE_HTOTAL),
                m.get(ValueLayout.JAVA_INT, MODE_VSYNC_START),
                m.get(ValueLayout.JAVA_INT, MODE_VSYNC_END),
                m.get(ValueLayout.JAVA_INT, MODE_VTOTAL),
                m.get(ValueLayout.JAVA_LONG, MODE_FLAGS));
    }

    /**
     * Fills an {@code XRRModeInfo} with {@code m}: negative syncs, interlaced vertical figures
     * in lines of a whole frame, as the server counts them.
     */
    static void writeMode(MemorySegment out, CrtModeline m, MemorySegment name, int nameLength) {
        int v = m.interlaced() ? 2 : 1;
        out.fill((byte) 0);
        out.set(ValueLayout.JAVA_INT, MODE_WIDTH, m.hActive());
        out.set(ValueLayout.JAVA_INT, MODE_HEIGHT, m.vActive() * v);
        out.set(ValueLayout.JAVA_LONG, MODE_DOT_CLOCK, m.pixelClockHz());
        out.set(ValueLayout.JAVA_INT, MODE_HSYNC_START, m.hSyncStart());
        out.set(ValueLayout.JAVA_INT, MODE_HSYNC_END, m.hSyncEnd());
        out.set(ValueLayout.JAVA_INT, MODE_HTOTAL, m.hTotal());
        out.set(ValueLayout.JAVA_INT, MODE_VSYNC_START, m.vSyncStart() * v);
        out.set(ValueLayout.JAVA_INT, MODE_VSYNC_END, m.vSyncEnd() * v);
        out.set(ValueLayout.JAVA_INT, MODE_VTOTAL, m.frameLines());
        out.set(ValueLayout.ADDRESS, MODE_NAME, name);
        out.set(ValueLayout.JAVA_INT, MODE_NAME_LENGTH, nameLength);
        out.set(ValueLayout.JAVA_LONG, MODE_FLAGS, FLAG_HSYNC_NEGATIVE | FLAG_VSYNC_NEGATIVE
                | (m.interlaced() ? FLAG_INTERLACE : 0));
    }

    // ---------------------------------------------------------------------
    // Changes

    /** Creates {@code m} under {@code name}; returns its id, 0 on failure. */
    static long createMode(MemorySegment dpy, long root, CrtModeline m, String name) {
        long[] id = {0};
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment info = arena.allocate(MODE_SIZE, 8);
            byte[] bytes = name.getBytes(StandardCharsets.UTF_8);
            MemorySegment n = arena.allocateFrom(name, StandardCharsets.UTF_8);
            writeMode(info, m, n, bytes.length);
            int err = guarded(dpy, () -> id[0] = (long) CREATE_MODE.invokeExact(dpy, root, info));
            return err == 0 ? id[0] : 0;
        }
    }

    static int addOutputMode(MemorySegment dpy, long output, long mode) {
        return guarded(dpy, () -> ADD_OUTPUT_MODE.invokeExact(dpy, output, mode));
    }

    static int deleteOutputMode(MemorySegment dpy, long output, long mode) {
        return guarded(dpy, () -> DELETE_OUTPUT_MODE.invokeExact(dpy, output, mode));
    }

    static int destroyMode(MemorySegment dpy, long mode) {
        return guarded(dpy, () -> DESTROY_MODE.invokeExact(dpy, mode));
    }

    /**
     * Sets one CRTC. Needs the resources handle, so it reads them again.
     *
     * @return 0, or the status or X error of the failure
     */
    static int setCrtc(MemorySegment dpy, long root, long crtc, int x, int y, long mode,
                       short rotation, long[] outputs) {
        int[] status = {0};
        int err;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment outs = outputs.length == 0 ? MemorySegment.NULL
                    : arena.allocateFrom(ValueLayout.JAVA_LONG, outputs);
            MemorySegment res = (MemorySegment) GET_RESOURCES.invokeExact(dpy, root);
            if (res.address() == 0) {
                return -1;
            }
            try {
                err = guarded(dpy, () -> status[0] = (int) SET_CRTC_CONFIG.invokeExact(dpy, res,
                        crtc, 0L, x, y, mode, rotation, outs, outputs.length));
            } finally {
                FREE_RESOURCES.invokeExact(res);
            }
        } catch (Throwable t) {
            return -1;
        }
        return err != 0 ? err : status[0];
    }
}
