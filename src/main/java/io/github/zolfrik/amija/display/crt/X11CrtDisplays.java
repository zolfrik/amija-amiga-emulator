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

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The CRT output on Linux under X11, through XRandR on a connection of its own to the X
 * server. No privilege and nothing installed: the Amiga modes are made for the session when
 * the output starts ({@link #prepare}), added to the CRT's output only, and taken away when it
 * stops. A mode made by hand with the same name ({@link CrtModeExport#name}) is used as it is.
 *
 * <p>An output is named by its connector ({@code VGA-1}, {@code DP-2}), which serves as both
 * device name and instance. Switching sets the CRT's CRTC alone; when the new mode reaches
 * past the screen, the screen is grown first and given back its size on restore. The beam
 * comes from the kernel ({@link DrmVblankBeam}), at the CRTC's index.
 *
 * <p>The connection is not shared with the toolkit and is used under this object's lock.
 */
final class X11CrtDisplays implements CrtDisplays {

    private final Object lock = new Object();
    private MemorySegment dpy;
    private long root;
    private boolean opened;

    /** What setMode changed on an output, to put back. */
    private record Saved(long crtc, int x, int y, long mode, short rotation, long[] outputs,
                         int[] screen) {
    }

    private final Map<String, Saved> saved = new HashMap<>();
    /** Whether the hook that gives the CRTs back at exit is in place. */
    private boolean exitHook;
    /** Modes made by prepare, per output: those to delete from the output and destroy. */
    private final Map<String, List<Long>> made = new HashMap<>();

    @Override
    public boolean available() {
        synchronized (lock) {
            return connection();
        }
    }

    @Override
    public boolean installsModes() {
        return false;
    }

    /** Opens the connection once; false when there is no X server or no XRandR. */
    private boolean connection() {
        if (opened) {
            return dpy != null;
        }
        opened = true;
        if (!Xrandr.LOADED) {
            return false;
        }
        try {
            MemorySegment d = Xrandr.openDisplay();
            if (d.address() == 0) {
                return false;
            }
            dpy = d;
            root = Xrandr.root(d);
            return true;
        } catch (Throwable t) {
            dpy = null;
            return false;
        }
    }

    private Xrandr.Resources resources() {
        try {
            return Xrandr.resources(dpy, root);
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public List<Output> outputs() {
        synchronized (lock) {
            List<Output> out = new ArrayList<>();
            if (!connection()) {
                return out;
            }
            Xrandr.Resources r = resources();
            if (r == null) {
                return out;
            }
            long primary = primaryOutput(r);
            for (Xrandr.OutputInfo o : r.outputs()) {
                if (!o.connected()) {
                    continue;
                }
                Xrandr.CrtcInfo c = o.crtc() == 0 ? null : r.crtc(o.crtc());
                boolean attached = c != null && c.mode() != 0;
                out.add(new Output(o.name(), "X11", attached, o.id() == primary, o.name(),
                        o.name(), attached ? c.x() : 0, attached ? c.y() : 0,
                        attached ? c.width() : 0, attached ? c.height() : 0));
            }
            return out;
        }
    }

    /**
     * The primary output: the one the server names, or, when none is named, the active output
     * at the screen's top left corner, where desktops put their panels.
     */
    static long primaryOutput(Xrandr.Resources r) {
        if (r.primary() != 0) {
            return r.primary();
        }
        for (Xrandr.OutputInfo o : r.outputs()) {
            Xrandr.CrtcInfo c = o.connected() && o.crtc() != 0 ? r.crtc(o.crtc()) : null;
            if (c != null && c.mode() != 0 && c.x() == 0 && c.y() == 0) {
                return o.id();
            }
        }
        return 0;
    }

    private static Xrandr.OutputInfo output(Xrandr.Resources r, String name) {
        for (Xrandr.OutputInfo o : r.outputs()) {
            if (o.name().equals(name)) {
                return o;
            }
        }
        return null;
    }

    @Override
    public void prepare(String deviceName, List<CrtModeline> modes) {
        synchronized (lock) {
            if (!connection()) {
                return;
            }
            Xrandr.Resources r = resources();
            Xrandr.OutputInfo o = r == null ? null : output(r, deviceName);
            if (o == null) {
                return;
            }
            Set<Long> onOutput = new LinkedHashSet<>();
            for (long id : o.modes()) {
                onOutput.add(id);
            }
            List<Long> mine = made.computeIfAbsent(deviceName, k -> new ArrayList<>());
            for (CrtModeline m : modes) {
                String name = CrtModeExport.name(m);
                long id = 0;
                for (Xrandr.ModeInfo mi : r.modes()) {
                    if (mi.name().equals(name)) {
                        id = mi.id();
                        break;
                    }
                }
                boolean created = false;
                if (id == 0) {
                    id = Xrandr.createMode(dpy, root, m, name);
                    created = id != 0;
                }
                if (id == 0 || onOutput.contains(id)) {
                    continue;
                }
                if (Xrandr.addOutputMode(dpy, o.id(), id) == 0) {
                    onOutput.add(id);
                    if (created) {
                        mine.add(id);
                    }
                } else if (created) {
                    Xrandr.destroyMode(dpy, id);
                }
            }
        }
    }

    @Override
    public void unprepare(String deviceName) {
        synchronized (lock) {
            List<Long> mine = made.remove(deviceName);
            if (mine == null || !connection()) {
                return;
            }
            Xrandr.Resources r = resources();
            Xrandr.OutputInfo o = r == null ? null : output(r, deviceName);
            for (long id : mine) {
                if (o != null) {
                    Xrandr.deleteOutputMode(dpy, o.id(), id);
                }
                Xrandr.destroyMode(dpy, id);
            }
        }
    }

    @Override
    public List<Mode> modes(String deviceName) {
        synchronized (lock) {
            Set<Mode> out = new LinkedHashSet<>();
            if (!connection()) {
                return new ArrayList<>(out);
            }
            Xrandr.Resources r = resources();
            Xrandr.OutputInfo o = r == null ? null : output(r, deviceName);
            if (o == null) {
                return new ArrayList<>(out);
            }
            for (long id : o.modes()) {
                Xrandr.ModeInfo m = r.mode(id);
                if (m != null) {
                    out.add(mode(m));
                }
            }
            return new ArrayList<>(out);
        }
    }

    /** A server mode as the output's list shows it: frame size, whole frames per second. */
    static Mode mode(Xrandr.ModeInfo m) {
        double frame = m.hTotal() == 0 || m.vTotal() == 0 ? 0
                : (double) m.dotClock() / ((double) m.hTotal() * m.vTotal());
        return new Mode(m.width(), m.height(), (int) Math.round(frame), m.interlaced());
    }

    @Override
    public int setMode(String deviceName, Mode want) {
        synchronized (lock) {
            if (!connection()) {
                return -1;
            }
            Xrandr.Resources r = resources();
            Xrandr.OutputInfo o = r == null ? null : output(r, deviceName);
            if (o == null || o.crtc() == 0) {
                return -1;
            }
            Xrandr.CrtcInfo c = r.crtc(o.crtc());
            Xrandr.ModeInfo target = null;
            for (long id : o.modes()) {
                Xrandr.ModeInfo m = r.mode(id);
                if (m != null && mode(m).equals(want)) {
                    target = m;
                    break;
                }
            }
            if (c == null || target == null) {
                return -1;
            }
            int[] screen;
            try {
                screen = Xrandr.screenSize(dpy, root);
            } catch (Throwable t) {
                return -1;
            }
            saved.putIfAbsent(deviceName, new Saved(c.id(), c.x(), c.y(), c.mode(),
                    c.rotation(), c.outputs(), screen));
            if (!exitHook) {
                // The X server keeps a mode after its client is gone: an exit that skips the
                // output's stop still gives the CRT its desktop mode back. A killed process
                // cannot, and the CRT stays in the Amiga mode until the next desktop change.
                exitHook = true;
                Runtime.getRuntime().addShutdownHook(new Thread(this::restoreAll,
                        "amija-crt-restore"));
            }
            int[] need = screenFor(r, c.id(), c.x() + target.width(), c.y() + target.height());
            if (need[0] > screen[0] || need[1] > screen[1]) {
                int w = Math.max(need[0], screen[0]);
                int h = Math.max(need[1], screen[1]);
                try {
                    int[] max = Xrandr.maxScreenSize(dpy, root);
                    if (max != null && (w > max[0] || h > max[1])) {
                        return -2;
                    }
                } catch (Throwable t) {
                    return -1;
                }
                int err = Xrandr.setScreenSize(dpy, root, w, h,
                        scaleMm(screen[2], screen[0], w), scaleMm(screen[3], screen[1], h));
                if (err != 0) {
                    return err;
                }
            }
            return Xrandr.setCrtc(dpy, root, c.id(), c.x(), c.y(), target.id(), c.rotation(),
                    c.outputs());
        }
    }

    /**
     * The screen that holds every active CRTC, with CRTC {@code crtc} reaching to
     * {@code right} by {@code bottom}.
     */
    static int[] screenFor(Xrandr.Resources r, long crtc, int right, int bottom) {
        int w = right;
        int h = bottom;
        for (Xrandr.CrtcInfo c : r.crtcs()) {
            if (c.id() == crtc || c.mode() == 0) {
                continue;
            }
            w = Math.max(w, c.x() + c.width());
            h = Math.max(h, c.y() + c.height());
        }
        return new int[]{w, h};
    }

    /** Millimetres of a grown screen, at the dots per millimetre it had. */
    static int scaleMm(int mm, int pixels, int newPixels) {
        return pixels <= 0 || mm <= 0 ? mm : (int) Math.round((double) mm * newPixels / pixels);
    }

    @Override
    public int restore(String deviceName) {
        synchronized (lock) {
            Saved s = saved.remove(deviceName);
            if (s == null || !connection()) {
                return CHANGE_OK;
            }
            int r = Xrandr.setCrtc(dpy, root, s.crtc(), s.x(), s.y(), s.mode(), s.rotation(),
                    s.outputs());
            int[] now;
            try {
                now = Xrandr.screenSize(dpy, root);
            } catch (Throwable t) {
                return r;
            }
            if (now[0] != s.screen()[0] || now[1] != s.screen()[1]) {
                Xrandr.setScreenSize(dpy, root, s.screen()[0], s.screen()[1], s.screen()[2],
                        s.screen()[3]);
            }
            return r;
        }
    }

    /** Gives every switched output its desktop mode back. */
    private void restoreAll() {
        List<String> names;
        synchronized (lock) {
            names = new ArrayList<>(saved.keySet());
        }
        for (String name : names) {
            restore(name);
            unprepare(name);
        }
    }

    @Override
    public Signal signal(String deviceName) {
        synchronized (lock) {
            if (!connection()) {
                return null;
            }
            Xrandr.Resources r = resources();
            Xrandr.OutputInfo o = r == null ? null : output(r, deviceName);
            Xrandr.CrtcInfo c = o == null || o.crtc() == 0 ? null : r.crtc(o.crtc());
            Xrandr.ModeInfo m = c == null ? null : r.mode(c.mode());
            return m == null ? null : signal(m);
        }
    }

    /**
     * The signal of a server mode: the clock is exact (whole hertz), and an interlaced mode,
     * which the server describes as a frame, is reported per field.
     */
    static Signal signal(Xrandr.ModeInfo m) {
        if (m.hTotal() == 0 || m.vTotal() == 0) {
            return null;
        }
        double line = (double) m.dotClock() / m.hTotal();
        double field = m.interlaced() ? 2 * line / m.vTotal() : line / m.vTotal();
        return new Signal(m.dotClock(), line, field, m.width(), m.height(), m.hTotal(),
                m.vTotal(), m.interlaced());
    }

    @Override
    public Beam openBeam(String deviceName) {
        int pipe;
        synchronized (lock) {
            if (!connection()) {
                throw new IllegalStateException("no X server");
            }
            Xrandr.Resources r = resources();
            Xrandr.OutputInfo o = r == null ? null : output(r, deviceName);
            Xrandr.CrtcInfo c = o == null || o.crtc() == 0 ? null : r.crtc(o.crtc());
            if (c == null) {
                throw new IllegalStateException(deviceName + " has no CRTC");
            }
            pipe = c.index();
        }
        return DrmVblankBeam.open(pipe);
    }
}
