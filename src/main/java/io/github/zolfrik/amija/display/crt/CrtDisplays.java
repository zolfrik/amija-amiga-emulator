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

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The displays of the host system as the CRT output needs them: the outputs and the monitor
 * on each, the modes an output offers, switching one output's mode and back, the signal it
 * really sends and where its beam is. One implementation per system: Windows
 * ({@link WindowsCrtDisplays}) and Linux under X11 ({@link X11CrtDisplays}).
 *
 * <p>An output is addressed by its {@link Output#deviceName()}, which may change from one
 * session to the next; the configuration keeps {@link Output#monitorInstance()}, which does
 * not.
 */
public interface CrtDisplays {

    /** One output of a display adapter, with the monitor attached to it. */
    record Output(String deviceName, String adapter, boolean attached, boolean primary,
                  String monitorName, String monitorInstance, int x, int y, int width,
                  int height) {
    }

    /** One mode an output offers. {@code frequency} is a whole number, for display only. */
    record Mode(int width, int height, int frequency, boolean interlaced) {
        @Override
        public String toString() {
            return width + "x" + height + "@" + frequency + (interlaced ? "i" : "");
        }
    }

    /**
     * The signal of one output, as the system reports it after the card rounded the mode.
     *
     * @param pixelRateHz pixel clock in Hz
     * @param lineRateHz  line rate in Hz
     * @param fieldRateHz vertical rate in Hz: fields per second when interlaced, or frames
     *                    when the system reports it per frame ({@link CrtPacer} tells them
     *                    apart)
     * @param interlaced  whether the card sends interlaced fields
     */
    record Signal(long pixelRateHz, double lineRateHz, double fieldRateHz,
                  int activeWidth, int activeHeight, int totalWidth, int totalHeight,
                  boolean interlaced) {
        @Override
        public String toString() {
            return String.format(Locale.ROOT, "%.3f kHz, %.3f Hz%s", lineRateHz / 1e3,
                    fieldRateHz, interlaced ? " interlaced" : "");
        }
    }

    /**
     * The beam of one output, open until {@link #close()}. One reader serves one thread;
     * reading it allocates nothing.
     */
    interface Beam extends AutoCloseable {

        /**
         * The line the beam draws now, counted from the first active line, or {@code -1}
         * when the system does not say.
         */
        int line();

        /** The mode on the output changed to one sending {@code signal}. */
        default void modeChanged(Signal signal) {
        }

        @Override
        void close();
    }

    /** Returned by {@link #setMode} and {@link #restore} on success. */
    int CHANGE_OK = 0;

    /** True when this system can drive a CRT output here. */
    boolean available();

    /**
     * Why {@link #available()} is false, as a message key the popup shows, or {@code null}
     * when there is nothing to say (an unsupported system shows no CRT section at all).
     */
    default String unavailableReason() {
        return null;
    }

    /**
     * Whether the Amiga modes are installed once, with the administrator, and read by the
     * driver at start (Windows), rather than made by AmiJa for each session (X11).
     */
    boolean installsModes();

    /** Every output that has a monitor, active or not. */
    List<Output> outputs();

    /** The output the monitor {@code instance} hangs on now, or {@code null}. */
    default Output outputOf(String instance) {
        if (instance == null) {
            return null;
        }
        for (Output o : outputs()) {
            if (o.monitorInstance().equalsIgnoreCase(instance)) {
                return o;
            }
        }
        return null;
    }

    /**
     * Makes {@code modes} available on {@code deviceName} for this session, where the system
     * creates modes at run time; a no-op where they are installed. Best effort: what fails
     * shows as a missing mode.
     */
    default void prepare(String deviceName, List<CrtModeline> modes) {
    }

    /** Takes back what {@link #prepare} made, once the output stopped. */
    default void unprepare(String deviceName) {
    }

    /** The modes {@code deviceName} offers, without repeats. */
    List<Mode> modes(String deviceName);

    /**
     * Switches {@code deviceName}, and only it, to {@code mode} for as long as the output
     * runs.
     *
     * @return {@link #CHANGE_OK}, or a system code of the failure
     */
    int setMode(String deviceName, Mode mode);

    /** Puts {@code deviceName} back to its desktop mode. */
    int restore(String deviceName);

    /** What {@code deviceName} sends now, or {@code null} when the system does not say. */
    Signal signal(String deviceName);

    /**
     * Opens the beam of {@code deviceName}.
     *
     * @throws IllegalStateException when it cannot be read here
     */
    Beam openBeam(String deviceName);

    /** The implementation for this system; one that is not {@link #available()} if none. */
    static CrtDisplays system() {
        return Holder.SYSTEM;
    }

    /** Which implementation a system gets, from its name and environment. */
    static CrtDisplays choose(String osName, Map<String, String> env) {
        String os = osName.toLowerCase(Locale.ROOT);
        if (os.startsWith("windows")) {
            return new WindowsCrtDisplays();
        }
        if (os.startsWith("linux")) {
            if (isWayland(env)) {
                return new Unavailable("msg.crt.wayland");
            }
            return new X11CrtDisplays();
        }
        return new Unavailable(null);
    }

    /**
     * A Wayland session. X11 programs run there through a translation layer whose outputs
     * are not the real ones, so the CRT output turns itself off rather than drive them.
     */
    static boolean isWayland(Map<String, String> env) {
        String type = env.getOrDefault("XDG_SESSION_TYPE", "");
        if (type.equalsIgnoreCase("x11")) {
            return false;
        }
        return type.equalsIgnoreCase("wayland")
                || !env.getOrDefault("WAYLAND_DISPLAY", "").isEmpty();
    }

    /** No CRT output on this system. */
    record Unavailable(String reason) implements CrtDisplays {
        @Override
        public boolean available() {
            return false;
        }

        @Override
        public String unavailableReason() {
            return reason;
        }

        @Override
        public boolean installsModes() {
            return false;
        }

        @Override
        public List<Output> outputs() {
            return List.of();
        }

        @Override
        public List<Mode> modes(String deviceName) {
            return List.of();
        }

        @Override
        public int setMode(String deviceName, Mode mode) {
            return -1;
        }

        @Override
        public int restore(String deviceName) {
            return -1;
        }

        @Override
        public Signal signal(String deviceName) {
            return null;
        }

        @Override
        public Beam openBeam(String deviceName) {
            throw new IllegalStateException("no CRT output on this system");
        }
    }

    /** Lazily chosen, once per JVM. */
    final class Holder {
        static final CrtDisplays SYSTEM = choose(System.getProperty("os.name", ""),
                System.getenv());

        private Holder() {
        }
    }
}
