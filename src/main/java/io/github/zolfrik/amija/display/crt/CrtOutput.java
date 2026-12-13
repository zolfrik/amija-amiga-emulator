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

import io.github.zolfrik.amija.hardware.common.FrameSink;
import io.github.zolfrik.amija.display.FrameInfo;

import java.awt.Canvas;
import java.awt.Color;
import java.awt.EventQueue;
import java.awt.Frame;
import java.awt.Graphics;
import java.awt.image.BufferStrategy;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.lang.reflect.InvocationTargetException;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * The picture on a CRT plugged into a second output of the PC
 * ({@code docs/real-crt-native-plan.md} sections 4.2 and 6.1).
 *
 * <p>The output switches the CRT, and only the CRT, to the Amiga mode the frame needs (PAL or
 * NTSC, progressive or interlaced, at the chosen super resolution) and covers it with a
 * borderless window that never takes the focus: keyboard and mouse stay with the emulator's
 * own window on the primary monitor. Each frame shows a fixed window of the raw raster, the
 * same {@link AmigaRaster} the mode was built from, one line per line and each pixel
 * repeated {@code k} times across. Interlaced, the two fields are woven together.
 *
 * <p>The change of mode is temporary: the system puts the CRT back to its desktop mode when the
 * output stops or the process dies, and the primary monitor is never touched.
 *
 * <p>Threads: {@link #submitFrame} runs on the emulation's output stage and only copies the
 * window; a presenter thread switches modes and draws. When the presenter is behind, the
 * newer frame replaces the one waiting.
 */
public final class CrtOutput implements FrameSink {

    /** What the output was started with. */
    public record Settings(String monitorInstance, int superResolution, boolean interlace) {
    }

    /** Why the output cannot start. */
    public enum Problem {
        /** The monitor is not connected, or the system has no CRT output. */
        NO_MONITOR,
        /** The monitor is the primary one: the desktop would go. */
        PRIMARY,
        /** The monitor is not part of the desktop. */
        NOT_ATTACHED,
        /** The output does not offer the Amiga modes: they are not installed. */
        NO_MODES
    }

    /** Largest horizontal shift of the picture, in hires pixels either way. */
    public static final int H_SHIFT_MAX = 64;
    /** Largest vertical shift of the picture, in lines either way. */
    public static final int V_SHIFT_MAX = 20;

    /** Frames the interlace state must hold before the mode follows it. */
    private static final int LACE_HYSTERESIS = 4;
    private static final int MAX_ROWS = Math.max(312 - AmigaRaster.FIRST_ROW_PAL,
            262 - AmigaRaster.FIRST_ROW_NTSC);

    private static final class Pending {
        final int[] pixels = new int[AmigaRaster.CRT_WIDTH * MAX_ROWS];
        int rows;
        boolean ntsc;
        boolean interlaced;
        boolean evenField;
    }

    private final Settings settings;
    private final CrtDisplays displays;
    private final int k;
    private final Object mailbox = new Object();
    private Pending back = new Pending();
    private Pending pending = new Pending();
    private boolean hasPending;
    private volatile boolean running;
    /** Position of the picture: the window of the raw raster moves the other way. */
    private volatile int hShift;
    private volatile int vShift;
    private Thread presenter;

    private String deviceName;
    private List<CrtDisplays.Mode> modes;
    private Frame window;
    private Canvas canvas;
    /** Where the window sits on the desktop: the CRT's top left corner. */
    private int windowX;
    private int windowY;

    // Presenter state.
    private CrtDisplays.Mode shown;
    /** What the card really sends in {@link #shown}, {@code null} when the system does not say. */
    private volatile CrtDisplays.Signal signal;
    /** Paces the emulation on the CRT's beam; detached while the beam cannot be read. */
    private final CrtPacer pacer = new CrtPacer();
    /** The CRT's beam, open while the output runs; {@code null} when it cannot be read. */
    private CrtDisplays.Beam beam;
    private boolean laceState;
    private int laceCount;
    private BufferedImage image;
    private int[] imagePixels;
    private volatile String status = "";

    public CrtOutput(Settings settings) {
        this(settings, CrtDisplays.system());
    }

    CrtOutput(Settings settings, CrtDisplays displays) {
        this.settings = settings;
        this.displays = displays;
        this.k = AmigaRaster.SUPER_RESOLUTION_FACTORS.contains(settings.superResolution())
                ? settings.superResolution() : AmigaRaster.DEFAULT_SUPER_RESOLUTION;
    }

    public Settings settings() {
        return settings;
    }

    /**
     * Moves the picture on the tube: right by {@code h} hires pixels and down by {@code v}
     * lines (negative: left, up), clamped to the limits. It acts from the next frame. The
     * window of the raw raster moves instead of the syncs, so the installed modes stay as
     * they are; what comes into view at the edges is the raster's own border or black.
     */
    public void setGeometry(int h, int v) {
        hShift = Math.max(-H_SHIFT_MAX, Math.min(H_SHIFT_MAX, h));
        vShift = Math.max(-V_SHIFT_MAX, Math.min(V_SHIFT_MAX, v));
    }

    /**
     * Why the output cannot start on {@code instance} now, or {@code null} if it can. Where
     * the system makes the Amiga modes for each session, they are made here, before looking
     * for them.
     */
    static Problem check(CrtDisplays displays, String instance, int k) {
        if (!displays.available()) {
            return Problem.NO_MONITOR;
        }
        CrtDisplays.Output o = displays.outputOf(instance);
        if (o == null) {
            return Problem.NO_MONITOR;
        }
        if (o.primary()) {
            return Problem.PRIMARY;
        }
        if (!o.attached()) {
            return Problem.NOT_ATTACHED;
        }
        if (!displays.installsModes()) {
            displays.prepare(o.deviceName(), AmigaRaster.installedModes(k));
        }
        List<CrtDisplays.Mode> list = displays.modes(o.deviceName());
        return find(list, k, false, false) == null ? Problem.NO_MODES : null;
    }

    /**
     * Opens the window on the CRT and starts presenting.
     *
     * @return {@code null} if started, otherwise why not
     */
    public Problem start() {
        Problem p = check(displays, settings.monitorInstance(), k);
        if (p != null) {
            return p;
        }
        CrtDisplays.Output o = displays.outputOf(settings.monitorInstance());
        deviceName = o.deviceName();
        modes = displays.modes(deviceName);
        try {
            beam = displays.openBeam(deviceName);
        } catch (IllegalStateException e) {
            System.err.println("[CRT] beam not readable, wall clock pace: " + e.getMessage());
            beam = null;
        }
        // The window is made as large as the largest mode it may need, and never resized: a
        // change of mode takes effect on the tube at once, while a resize waits for the event
        // thread and leaves part of the CRT showing the desktop meanwhile. Where the current
        // mode is smaller, the rest of the window lies outside every monitor.
        int coverW = Math.max(1, o.width());
        int coverH = Math.max(1, o.height());
        for (boolean ntsc : new boolean[]{false, true}) {
            for (boolean lace : new boolean[]{false, true}) {
                CrtDisplays.Mode m = find(modes, k, ntsc, lace);
                if (m != null) {
                    coverW = Math.max(coverW, m.width());
                    coverH = Math.max(coverH, m.height());
                }
            }
        }
        int w = coverW;
        int h = coverH;
        windowX = o.x();
        windowY = o.y();
        onEdt(() -> {
            Frame f = new Frame("AmiJa CRT");
            f.setUndecorated(true);
            f.setFocusableWindowState(false);
            f.setAlwaysOnTop(true);
            f.setBackground(Color.BLACK);
            f.setIgnoreRepaint(true);
            Canvas c = new Canvas();
            c.setBackground(Color.BLACK);
            c.setIgnoreRepaint(true);
            f.add(c);
            f.setBounds(o.x(), o.y(), w, h);
            f.setVisible(true);
            c.createBufferStrategy(2);
            window = f;
            canvas = c;
        });
        running = true;
        presenter = new Thread(this::presentLoop, "amija-crt-present");
        presenter.setDaemon(true);
        presenter.start();
        return null;
    }

    /** Stops presenting, closes the window and gives the CRT its desktop mode back. */
    public void stop() {
        running = false;
        synchronized (mailbox) {
            mailbox.notifyAll();
        }
        Thread t = presenter;
        if (t != null) {
            try {
                t.join(TimeUnit.SECONDS.toMillis(2));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        onEdt(() -> {
            if (window != null) {
                window.dispose();
                window = null;
            }
        });
        if (deviceName != null) {
            displays.restore(deviceName);
            displays.unprepare(deviceName);
        }
        pacer.detach();
        if (beam != null) {
            beam.close();
            beam = null;
        }
        signal = null;
    }

    public boolean isRunning() {
        return running;
    }

    /**
     * The signal the card sends in the mode on the tube, as measured after the switch: the
     * line and field rates the pace follows. {@code null} before the first mode, or when
     * the system does not say.
     */
    public CrtDisplays.Signal signal() {
        return signal;
    }

    /** What paces the emulation while the output runs: the CRT's beam. */
    public CrtPacer pacer() {
        return pacer;
    }

    /** The mode on the CRT now, or what keeps it from showing one, and how the pace holds. */
    public String status() {
        String s = status;
        if (pacer.speed() == CrtPacer.DETACHED || s.isEmpty()) {
            return s;
        }
        String order = !pacer.interlaced() ? ""
                : pacer.parityKnown() ? ", fields in order (" + pacer.wrongField() + " out)"
                : ", field order unknown";
        return String.format(java.util.Locale.ROOT, "%s, locked %+.2f, %d skipped, %d repeated%s",
                s, pacer.phaseErrorFrames(), pacer.skipped(), pacer.repeated(), order);
    }

    /**
     * Hands over the frame just completed. Output stage only: copies the window of the raw
     * raster and returns.
     */
    @Override
    public void submitFrame(int[] raw, int rawWidth, FrameInfo info, boolean ntsc) {
        if (!running) {
            return;
        }
        Pending f = back;
        int rows = (ntsc ? 262 : 312) - AmigaRaster.firstRow(ntsc);
        copyWindow(raw, rawWidth, ntsc, hShift, vShift, f.pixels);
        f.rows = rows;
        f.ntsc = ntsc;
        f.interlaced = info != null && info.interlaced();
        f.evenField = info == null || info.evenField();
        synchronized (mailbox) {
            back = pending;
            pending = f;
            hasPending = true;
            mailbox.notifyAll();
        }
    }

    /**
     * Copies the window of the raw raster for a standard, moved by the shifts, into
     * {@code out} ({@link AmigaRaster#CRT_WIDTH} pixels per line). What falls outside the raster
     * is black.
     */
    static void copyWindow(int[] raw, int rawWidth, boolean ntsc, int h, int v, int[] out) {
        int rawHeight = raw.length / rawWidth;
        int firstRow = AmigaRaster.firstRow(ntsc) - v;
        int firstColumn = AmigaRaster.CRT_FIRST_COLUMN - h;
        int rows = (ntsc ? 262 : 312) - AmigaRaster.firstRow(ntsc);
        int x0 = Math.max(0, -firstColumn);
        int x1 = Math.min(AmigaRaster.CRT_WIDTH, rawWidth - firstColumn);
        for (int r = 0; r < rows; r++) {
            int y = firstRow + r;
            int dst = r * AmigaRaster.CRT_WIDTH;
            if (y < 0 || y >= rawHeight || x1 <= x0) {
                java.util.Arrays.fill(out, dst, dst + AmigaRaster.CRT_WIDTH, 0);
                continue;
            }
            java.util.Arrays.fill(out, dst, dst + x0, 0);
            System.arraycopy(raw, y * rawWidth + firstColumn + x0, out, dst + x0, x1 - x0);
            java.util.Arrays.fill(out, dst + x1, dst + AmigaRaster.CRT_WIDTH, 0);
        }
    }

    private void presentLoop() {
        Pending f = new Pending();
        while (running) {
            synchronized (mailbox) {
                while (running && !hasPending) {
                    try {
                        mailbox.wait(500);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                if (!running) {
                    return;
                }
                Pending ready = pending;
                pending = f;
                f = ready;
                hasPending = false;
            }
            present(f);
        }
    }

    private void present(Pending f) {
        if (f.interlaced != laceState) {
            if (++laceCount >= LACE_HYSTERESIS) {
                laceState = f.interlaced;
                laceCount = 0;
            }
        } else {
            laceCount = 0;
        }
        boolean wantLace = laceState && settings.interlace();
        CrtDisplays.Mode want = find(modes, k, f.ntsc, wantLace);
        if (want == null && wantLace) {
            wantLace = false;
            want = find(modes, k, f.ntsc, false);
        }
        if (want == null) {
            status = "no " + (f.ntsc ? "NTSC" : "PAL") + " mode at x" + k;
            pacer.detach();
            return;
        }
        if (!want.equals(shown)) {
            int r = displays.setMode(deviceName, want);
            if (r != CrtDisplays.CHANGE_OK) {
                status = "mode " + want + " refused (" + r + ")";
                shown = null;
                signal = null;
                pacer.detach();
                return;
            }
            shown = want;
            signal = displays.signal(deviceName);
            if (beam != null) {
                beam.modeChanged(signal);
                pacer.modeChanged(signal, AmigaRaster.crtTiming(f.ntsc, wantLace)
                        .superResolution(k));
            }
            CrtDisplays.Output o = displays.outputOf(settings.monitorInstance());
            if (o != null && (o.x() != windowX || o.y() != windowY)) {
                // The desktop may place the CRT elsewhere in a new mode. Not waited for:
                // stop() may hold the event thread while joining this one.
                windowX = o.x();
                windowY = o.y();
                EventQueue.invokeLater(() -> {
                    if (window != null) {
                        window.setLocation(o.x(), o.y());
                    }
                });
            }
            image = new BufferedImage(want.width(), want.height(), BufferedImage.TYPE_INT_RGB);
            imagePixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
            status = signal == null ? want.toString() : want + " (" + signal + ")";
        }
        compose(f.pixels, f.rows, f.evenField, wantLace, k, imagePixels, image.getWidth(),
                image.getHeight());
        draw();
        if (beam != null) {
            pacer.presented(System.nanoTime(), beam.line(), f.evenField);
        }
    }

    /**
     * Copies the window ({@link AmigaRaster#CRT_WIDTH} pixels per line, {@code rows} lines)
     * into the mode's image of {@code w} by {@code h}: each pixel {@code k} wide, one line per
     * line, and when laced the field on its own lines, even or odd, leaving the other field's.
     */
    static void compose(int[] window, int rows, boolean evenField, boolean lace, int k,
            int[] out, int w, int h) {
        int n = Math.min(rows, lace ? h / 2 : h);
        int cols = Math.min(AmigaRaster.CRT_WIDTH, w / k);
        for (int r = 0; r < n; r++) {
            int y = lace ? 2 * r + (evenField ? 0 : 1) : r;
            int dst = y * w;
            int src = r * AmigaRaster.CRT_WIDTH;
            for (int x = 0; x < cols; x++) {
                int c = window[src + x];
                for (int i = 0; i < k; i++) {
                    out[dst++] = c;
                }
            }
        }
    }

    private void draw() {
        Canvas c = canvas;
        if (c == null) {
            return;
        }
        BufferStrategy bs = c.getBufferStrategy();
        if (bs == null) {
            return;
        }
        do {
            do {
                Graphics g = bs.getDrawGraphics();
                try {
                    // Black outside the image: what a larger mode left in the buffers.
                    int cw = c.getWidth();
                    int ch = c.getHeight();
                    g.setColor(Color.BLACK);
                    g.fillRect(image.getWidth(), 0, cw - image.getWidth(), ch);
                    g.fillRect(0, image.getHeight(), image.getWidth(), ch - image.getHeight());
                    g.drawImage(image, 0, 0, null);
                } finally {
                    g.dispose();
                }
            } while (bs.contentsRestored());
            bs.show();
        } while (bs.contentsLost());
    }

    /**
     * The mode for a standard at super resolution {@code k}: {@code 768k} wide, one line per
     * active line, twice as many when interlaced. Systems report the refresh of interlaced
     * modes in more than one way, so it is not compared.
     */
    static CrtDisplays.Mode find(List<CrtDisplays.Mode> list, int k, boolean ntsc,
            boolean lace) {
        CrtModeline m = AmigaRaster.crtTiming(ntsc, lace).superResolution(k);
        int height = lace ? 2 * m.vActive() : m.vActive();
        for (CrtDisplays.Mode mode : list) {
            if (mode.width() == m.hActive() && mode.height() == height
                    && mode.interlaced() == lace) {
                return mode;
            }
        }
        return null;
    }

    private static void onEdt(Runnable r) {
        if (EventQueue.isDispatchThread()) {
            r.run();
            return;
        }
        try {
            EventQueue.invokeAndWait(r);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (InvocationTargetException e) {
            throw new IllegalStateException(e.getCause());
        }
    }
}
