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

import io.github.zolfrik.amija.display.crt.CrtDisplays.Signal;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * What an output of Windows really sends, as the pace of the CRT output needs it: the signal
 * the card generates (pixel clock and line and field rates as exact fractions, after the card
 * rounded the mode to what its clock can make) and the line the beam is on now.
 *
 * <p>The signal comes from the display configuration ({@code QueryDisplayConfig} in
 * {@code user32}), the beam from the kernel graphics interface ({@code D3DKMTGetScanLine} in
 * {@code gdi32}). Neither needs a privilege. Outputs are named by their Windows device name
 * ({@code \\.\DISPLAY2}). Off Windows, or when linking fails, {@link #available()} is false,
 * {@link #signal} answers {@code null} and {@link #openBeam} fails.
 */
public final class WindowsSignal {

    // QueryDisplayConfig flags and structures (x64 layout).
    private static final int QDC_ONLY_ACTIVE_PATHS = 0x2;
    private static final int ERROR_INSUFFICIENT_BUFFER = 122;
    private static final int PATH_SIZE = 72;
    private static final int PATH_SOURCE_ADAPTER = 0;
    private static final int PATH_SOURCE_ID = 8;
    private static final int PATH_TARGET_MODE_INDEX = 32;
    private static final int MODE_SIZE = 64;
    private static final int MODE_TYPE = 0;
    private static final int MODE_TYPE_TARGET = 2;
    private static final int MODE_PIXEL_RATE = 16;
    private static final int MODE_HSYNC = 24;
    private static final int MODE_VSYNC = 32;
    private static final int MODE_ACTIVE = 40;
    private static final int MODE_TOTAL = 48;
    private static final int MODE_SCANLINE_ORDERING = 60;
    private static final int ORDERING_PROGRESSIVE = 1;
    private static final int INVALID_INDEX = 0xFFFFFFFF;
    // DISPLAYCONFIG_SOURCE_DEVICE_NAME: header (type, size, adapter LUID, id), name[32].
    private static final int GET_SOURCE_NAME = 1;
    private static final int SOURCE_NAME_SIZE = 20 + 64;
    private static final int SOURCE_NAME_TEXT = 20;

    // D3DKMT_OPENADAPTERFROMGDIDISPLAYNAME: name[32], hAdapter, AdapterLuid, VidPnSourceId.
    private static final int OPEN_SIZE = 80;
    private static final int OPEN_ADAPTER = 64;
    private static final int OPEN_SOURCE = 76;
    // D3DKMT_GETSCANLINE: hAdapter, VidPnSourceId, InVerticalBlank (BOOLEAN), ScanLine.
    private static final int SCAN_SIZE = 16;
    private static final int SCAN_SOURCE = 4;
    private static final int SCAN_VBLANK = 8;
    private static final int SCAN_LINE = 12;

    private static final MethodHandle BUFFER_SIZES;
    private static final MethodHandle QUERY_CONFIG;
    private static final MethodHandle DEVICE_INFO;
    private static final MethodHandle OPEN_ADAPTER_FN;
    private static final MethodHandle GET_SCAN_LINE;
    private static final MethodHandle CLOSE_ADAPTER;

    static {
        MethodHandle sizes = null;
        MethodHandle query = null;
        MethodHandle info = null;
        MethodHandle open = null;
        MethodHandle scan = null;
        MethodHandle close = null;
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
            try {
                Linker linker = Linker.nativeLinker();
                SymbolLookup user32 = SymbolLookup.libraryLookup("user32", Arena.global());
                SymbolLookup gdi32 = SymbolLookup.libraryLookup("gdi32", Arena.global());
                ValueLayout i = ValueLayout.JAVA_INT;
                ValueLayout a = ValueLayout.ADDRESS;
                sizes = linker.downcallHandle(
                        user32.find("GetDisplayConfigBufferSizes").orElseThrow(),
                        FunctionDescriptor.of(i, i, a, a));
                query = linker.downcallHandle(user32.find("QueryDisplayConfig").orElseThrow(),
                        FunctionDescriptor.of(i, i, a, a, a, a, a));
                info = linker.downcallHandle(
                        user32.find("DisplayConfigGetDeviceInfo").orElseThrow(),
                        FunctionDescriptor.of(i, a));
                open = linker.downcallHandle(
                        gdi32.find("D3DKMTOpenAdapterFromGdiDisplayName").orElseThrow(),
                        FunctionDescriptor.of(i, a));
                scan = linker.downcallHandle(gdi32.find("D3DKMTGetScanLine").orElseThrow(),
                        FunctionDescriptor.of(i, a));
                close = linker.downcallHandle(gdi32.find("D3DKMTCloseAdapter").orElseThrow(),
                        FunctionDescriptor.of(i, a));
            } catch (Throwable t) {
                sizes = null;
                query = null;
                info = null;
                open = null;
                scan = null;
                close = null;
            }
        }
        BUFFER_SIZES = sizes;
        QUERY_CONFIG = query;
        DEVICE_INFO = info;
        OPEN_ADAPTER_FN = open;
        GET_SCAN_LINE = scan;
        CLOSE_ADAPTER = close;
    }

    private WindowsSignal() {
    }

    /** True on Windows when both libraries could be linked. */
    public static boolean available() {
        return CLOSE_ADAPTER != null;
    }

    /**
     * The signal {@code deviceName} sends now, or {@code null} when the output is not active
     * or the system does not say.
     */
    public static Signal signal(String deviceName) {
        if (!available() || deviceName == null) {
            return null;
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment paths = null;
            MemorySegment modes = null;
            int pathCount = 0;
            for (int attempt = 0; attempt < 4; attempt++) {
                MemorySegment np = arena.allocate(ValueLayout.JAVA_INT);
                MemorySegment nm = arena.allocate(ValueLayout.JAVA_INT);
                if ((int) BUFFER_SIZES.invokeExact(QDC_ONLY_ACTIVE_PATHS, np, nm) != 0) {
                    return null;
                }
                int p = np.get(ValueLayout.JAVA_INT, 0);
                int m = nm.get(ValueLayout.JAVA_INT, 0);
                paths = arena.allocate((long) Math.max(1, p) * PATH_SIZE, 8);
                modes = arena.allocate((long) Math.max(1, m) * MODE_SIZE, 8);
                int r = (int) QUERY_CONFIG.invokeExact(QDC_ONLY_ACTIVE_PATHS, np, paths, nm,
                        modes, MemorySegment.NULL);
                if (r == 0) {
                    pathCount = np.get(ValueLayout.JAVA_INT, 0);
                    break;
                }
                if (r != ERROR_INSUFFICIENT_BUFFER) {
                    return null;
                }
                paths = null;
            }
            if (paths == null) {
                return null;
            }
            for (int n = 0; n < pathCount; n++) {
                long path = (long) n * PATH_SIZE;
                if (!deviceName.equalsIgnoreCase(sourceName(arena, paths, path))) {
                    continue;
                }
                int index = paths.get(ValueLayout.JAVA_INT, path + PATH_TARGET_MODE_INDEX);
                if (index == INVALID_INDEX
                        || (long) (index + 1) * MODE_SIZE > modes.byteSize()) {
                    return null;
                }
                long mode = (long) index * MODE_SIZE;
                if (modes.get(ValueLayout.JAVA_INT, mode + MODE_TYPE) != MODE_TYPE_TARGET) {
                    return null;
                }
                return targetSignal(modes, mode);
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** The signal stored in one target mode of the display configuration. */
    static Signal targetSignal(MemorySegment modes, long mode) {
        long pixelRate = modes.get(ValueLayout.JAVA_LONG_UNALIGNED, mode + MODE_PIXEL_RATE);
        double hSync = rational(modes, mode + MODE_HSYNC);
        double vSync = rational(modes, mode + MODE_VSYNC);
        int ordering = modes.get(ValueLayout.JAVA_INT, mode + MODE_SCANLINE_ORDERING);
        return new Signal(pixelRate, hSync, vSync,
                modes.get(ValueLayout.JAVA_INT, mode + MODE_ACTIVE),
                modes.get(ValueLayout.JAVA_INT, mode + MODE_ACTIVE + 4),
                modes.get(ValueLayout.JAVA_INT, mode + MODE_TOTAL),
                modes.get(ValueLayout.JAVA_INT, mode + MODE_TOTAL + 4),
                ordering > ORDERING_PROGRESSIVE);
    }

    private static double rational(MemorySegment s, long at) {
        long num = Integer.toUnsignedLong(s.get(ValueLayout.JAVA_INT, at));
        long den = Integer.toUnsignedLong(s.get(ValueLayout.JAVA_INT, at + 4));
        return den == 0 ? 0 : (double) num / den;
    }

    /** The GDI name ({@code \\.\DISPLAYn}) of the source of one path. */
    private static String sourceName(Arena arena, MemorySegment paths, long path)
            throws Throwable {
        MemorySegment req = arena.allocate(SOURCE_NAME_SIZE, 8);
        req.set(ValueLayout.JAVA_INT, 0, GET_SOURCE_NAME);
        req.set(ValueLayout.JAVA_INT, 4, SOURCE_NAME_SIZE);
        req.set(ValueLayout.JAVA_LONG_UNALIGNED, 8,
                paths.get(ValueLayout.JAVA_LONG_UNALIGNED, path + PATH_SOURCE_ADAPTER));
        req.set(ValueLayout.JAVA_INT, 16,
                paths.get(ValueLayout.JAVA_INT, path + PATH_SOURCE_ID));
        if ((int) DEVICE_INFO.invokeExact(req) != 0) {
            return null;
        }
        return wide(req, SOURCE_NAME_TEXT, 32);
    }

    /**
     * Opens the beam of {@code deviceName} for reading.
     *
     * @throws IllegalStateException when the output cannot be opened
     */
    public static BeamReader openBeam(String deviceName) {
        if (!available()) {
            throw new IllegalStateException("not available");
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment req = arena.allocate(OPEN_SIZE, 8);
            MemorySegment name = arena.allocateFrom(deviceName, StandardCharsets.UTF_16LE);
            MemorySegment.copy(name, 0, req, 0, Math.min(name.byteSize(), 62));
            int status = (int) OPEN_ADAPTER_FN.invokeExact(req);
            if (status != 0) {
                throw new IllegalStateException(String.format(Locale.ROOT,
                        "D3DKMTOpenAdapterFromGdiDisplayName(%s): 0x%08X", deviceName, status));
            }
            return new BeamReader(req.get(ValueLayout.JAVA_INT, OPEN_ADAPTER),
                    req.get(ValueLayout.JAVA_INT, OPEN_SOURCE));
        } catch (IllegalStateException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /**
     * The beam of one output, open until {@link #close()}. Reading it costs one kernel call
     * and allocates nothing; one reader serves one thread.
     */
    public static final class BeamReader implements CrtDisplays.Beam {

        private final int adapter;
        private final Arena arena = Arena.ofShared();
        private final MemorySegment req;
        private volatile boolean closed;
        private boolean lastInVerticalBlank;

        private BeamReader(int adapter, int source) {
            this.adapter = adapter;
            req = arena.allocate(SCAN_SIZE, 8);
            req.set(ValueLayout.JAVA_INT, 0, adapter);
            req.set(ValueLayout.JAVA_INT, SCAN_SOURCE, source);
        }

        /**
         * The line the beam draws now, counted from the first active line of the field, or
         * {@code -1} when the system does not say.
         */
        @Override
        public int line() {
            if (closed) {
                return -1;
            }
            try {
                if ((int) GET_SCAN_LINE.invokeExact(req) != 0) {
                    return -1;
                }
                lastInVerticalBlank = req.get(ValueLayout.JAVA_BYTE, SCAN_VBLANK) != 0;
                return req.get(ValueLayout.JAVA_INT, SCAN_LINE);
            } catch (Throwable t) {
                // Closed by another thread meanwhile, or the call failed.
                return -1;
            }
        }

        /** Whether the last {@link #line()} fell in vertical blank. */
        public boolean lastInVerticalBlank() {
            return lastInVerticalBlank;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            try (Arena a = Arena.ofConfined()) {
                MemorySegment c = a.allocate(ValueLayout.JAVA_INT);
                c.set(ValueLayout.JAVA_INT, 0, adapter);
                int ignored = (int) CLOSE_ADAPTER.invokeExact(c);
            } catch (Throwable t) {
                // The handle dies with the process anyway.
            }
            try {
                arena.close();
            } catch (IllegalStateException e) {
                // A reading still in flight on another thread: the arena goes with the GC.
            }
        }
    }

    /** A NUL-terminated UTF-16 field of {@code chars} characters at {@code offset}. */
    private static String wide(MemorySegment s, long offset, int chars) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < chars; i++) {
            char c = s.get(ValueLayout.JAVA_CHAR_UNALIGNED, offset + 2L * i);
            if (c == 0) {
                break;
            }
            b.append(c);
        }
        return b.toString();
    }
}
