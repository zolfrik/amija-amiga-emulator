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

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * The beam of a Linux output, from the kernel's vertical blank counter: asked for the current
 * count, the kernel answers with the time the latest field began its picture, and the beam is
 * as many lines below the top as have passed since. No privilege beyond opening the card's
 * device node, which the user of a desktop session has; no display server involved.
 *
 * <p>The time is on the monotonic clock, the same as {@link System#nanoTime()} on Linux. The
 * card and the pipe are those of the X11 CRTC, taken in the same order: the X server of a
 * kernel-modesetting driver lists its CRTCs as the kernel does. Interlaced, the count goes up
 * once per field and does not say which field: the line is counted per field.
 */
final class DrmVblankBeam implements CrtDisplays.Beam {

    /** {@code DRM_IOCTL_WAIT_VBLANK}: {@code _IOWR('d', 0x3a, union drm_wait_vblank)}. */
    static final long IOCTL_WAIT_VBLANK = ioctlReadWrite('d', 0x3a, 24);
    /** {@code _DRM_VBLANK_RELATIVE}: with sequence 0, a query that does not wait. */
    static final int VBLANK_RELATIVE = 0x1;
    private static final int O_RDWR = 0x2;
    private static final int O_CLOEXEC = 0x80000;
    // union drm_wait_vblank, reply: type, sequence, tval_sec (long), tval_usec (long).
    private static final int REQUEST_SIZE = 24;
    private static final int REPLY_SEC = 8;
    private static final int REPLY_USEC = 16;

    private static final MethodHandle OPEN;
    private static final MethodHandle IOCTL;
    private static final MethodHandle CLOSE;

    static {
        MethodHandle open = null;
        MethodHandle ioctl = null;
        MethodHandle close = null;
        try {
            Linker linker = Linker.nativeLinker();
            SymbolLookup libc = linker.defaultLookup();
            open = linker.downcallHandle(libc.find("open").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT));
            ioctl = linker.downcallHandle(libc.find("ioctl").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_LONG, ValueLayout.ADDRESS),
                    Linker.Option.firstVariadicArg(2));
            close = linker.downcallHandle(libc.find("close").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
        } catch (Throwable t) {
            open = null;
        }
        OPEN = open;
        IOCTL = ioctl;
        CLOSE = close;
    }

    private final int fd;
    private final int requestType;
    private final Arena arena = Arena.ofShared();
    private final MemorySegment req;
    private volatile boolean closed;
    private volatile double fieldNs;
    private volatile double fieldLines;

    private DrmVblankBeam(int fd, int pipe) {
        this.fd = fd;
        this.requestType = requestType(pipe);
        req = arena.allocate(REQUEST_SIZE, 8);
    }

    /**
     * Opens the beam of the CRTC at {@code pipe} (its index among the X server's CRTCs): the
     * first card node of {@code /dev/dri} that answers for that pipe.
     *
     * @throws IllegalStateException when no card answers
     */
    static DrmVblankBeam open(int pipe) {
        if (OPEN == null) {
            throw new IllegalStateException("libc not linked");
        }
        List<Path> cards = new ArrayList<>();
        try (Stream<Path> s = Files.list(Path.of("/dev/dri"))) {
            s.filter(p -> p.getFileName().toString().matches("card\\d+")).sorted()
                    .forEach(cards::add);
        } catch (Exception e) {
            throw new IllegalStateException("no /dev/dri: " + e.getMessage());
        }
        for (Path card : cards) {
            int fd;
            try (Arena a = Arena.ofConfined()) {
                fd = (int) OPEN.invokeExact(a.allocateFrom(card.toString()), O_RDWR | O_CLOEXEC);
            } catch (Throwable t) {
                continue;
            }
            if (fd < 0) {
                continue;
            }
            DrmVblankBeam beam = new DrmVblankBeam(fd, pipe);
            if (beam.query()) {
                return beam;
            }
            beam.close();
        }
        throw new IllegalStateException("no card answers for pipe " + pipe);
    }

    /** The request type that asks the count of {@code pipe} without waiting. */
    static int requestType(int pipe) {
        if (pipe == 0) {
            return VBLANK_RELATIVE;
        }
        // The pipe goes in bits 1-5 (high CRTC field), which the kernel reads first.
        return VBLANK_RELATIVE | ((pipe << 1) & 0x3E);
    }

    /** {@code _IOWR(type, nr, size)} as Linux encodes it on x86-64 and ARM64. */
    static long ioctlReadWrite(char type, int nr, int size) {
        return (3L << 30) | ((long) size << 16) | ((long) type << 8) | nr;
    }

    /** Asks the kernel; the answer is left in {@link #req}. */
    private boolean query() {
        if (closed) {
            return false;
        }
        try {
            req.fill((byte) 0);
            req.set(ValueLayout.JAVA_INT, 0, requestType);
            return (int) IOCTL.invokeExact(fd, IOCTL_WAIT_VBLANK, req) == 0;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public void modeChanged(CrtDisplays.Signal signal) {
        if (signal == null || signal.fieldRateHz() <= 0) {
            fieldNs = 0;
            return;
        }
        fieldNs = 1e9 / signal.fieldRateHz();
        fieldLines = signal.interlaced() ? signal.totalHeight() / 2.0 : signal.totalHeight();
    }

    @Override
    public int line() {
        double period = fieldNs;
        if (period <= 0 || !query()) {
            return -1;
        }
        try {
            long sec = req.get(ValueLayout.JAVA_LONG, REPLY_SEC);
            long usec = req.get(ValueLayout.JAVA_LONG, REPLY_USEC);
            return lineAt(System.nanoTime(), sec * 1_000_000_000L + usec * 1_000L, period,
                    fieldLines);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** The beam's line at {@code nowNs} when the field began its picture at {@code startNs}. */
    static int lineAt(long nowNs, long startNs, double fieldNs, double fieldLines) {
        double since = (nowNs - startNs) % fieldNs;
        if (since < 0) {
            since += fieldNs;
        }
        return (int) Math.min(fieldLines - 1, Math.floor(since / fieldNs * fieldLines));
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            int ignored = (int) CLOSE.invokeExact(fd);
        } catch (Throwable t) {
            // The descriptor dies with the process anyway.
        }
        try {
            arena.close();
        } catch (IllegalStateException e) {
            // A reading still in flight: the arena goes with the GC.
        }
    }
}
