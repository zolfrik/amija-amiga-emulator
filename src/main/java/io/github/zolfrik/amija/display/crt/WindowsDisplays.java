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

import io.github.zolfrik.amija.display.crt.CrtDisplays.Mode;
import io.github.zolfrik.amija.display.crt.CrtDisplays.Output;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The displays of Windows as the CRT output needs them: which outputs exist, which monitor
 * hangs on each, the modes an output offers, and switching one output's mode.
 *
 * <p>Everything goes through {@code user32} with the Foreign Function API and needs no
 * privilege. Outputs are named by their Windows device name ({@code \\.\DISPLAY2}), which can
 * change when the driver restarts; the monitor's device instance
 * ({@code DISPLAY\DEFAULT_MONITOR\5&AF3D6E5&1&UID258}) does not, so that is what the
 * configuration keeps. Off Windows, or when linking fails, {@link #available()} is false and
 * every query answers empty.
 */
public final class WindowsDisplays {

    // DISPLAY_DEVICEW: cb, DeviceName[32], DeviceString[128], StateFlags, DeviceID[128],
    // DeviceKey[128], in UTF-16.
    private static final int DD_SIZE = 4 + 64 + 256 + 4 + 256 + 256;
    private static final int DD_NAME = 4;
    private static final int DD_STRING = 68;
    private static final int DD_FLAGS = 324;
    private static final int DD_ID = 328;

    // DEVMODEW, display variant.
    private static final int DM_SIZE = 220;
    private static final int DM_SIZE_FIELD = 68;
    private static final int DM_FIELDS = 72;
    private static final int DM_POSITION_X = 76;
    private static final int DM_POSITION_Y = 80;
    private static final int DM_BITS = 168;
    private static final int DM_WIDTH = 172;
    private static final int DM_HEIGHT = 176;
    private static final int DM_FLAGS = 180;
    private static final int DM_FREQUENCY = 184;

    private static final int FIELD_BITS = 0x40000;
    private static final int FIELD_WIDTH = 0x80000;
    private static final int FIELD_HEIGHT = 0x100000;
    private static final int FIELD_FLAGS = 0x200000;
    private static final int FIELD_FREQUENCY = 0x400000;
    private static final int DISPLAY_INTERLACED = 0x2;

    private static final int ATTACHED_TO_DESKTOP = 0x1;
    private static final int PRIMARY_DEVICE = 0x4;
    private static final int GET_DEVICE_INTERFACE_NAME = 0x1;
    private static final int ENUM_CURRENT_SETTINGS = -1;
    private static final int RAW_MODE = 0x2;
    /** {@code CDS_FULLSCREEN}: the change lasts while this process lives. */
    private static final int FULLSCREEN = 0x4;
    /** {@code DISP_CHANGE_SUCCESSFUL}. */
    public static final int CHANGE_OK = CrtDisplays.CHANGE_OK;

    private static final MethodHandle ENUM_DEVICES;
    private static final MethodHandle ENUM_SETTINGS;
    private static final MethodHandle CHANGE_SETTINGS;

    static {
        MethodHandle devices = null;
        MethodHandle settings = null;
        MethodHandle change = null;
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
            try {
                Linker linker = Linker.nativeLinker();
                SymbolLookup user32 = SymbolLookup.libraryLookup("user32", Arena.global());
                devices = linker.downcallHandle(user32.find("EnumDisplayDevicesW").orElseThrow(),
                        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                                ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
                settings = linker.downcallHandle(
                        user32.find("EnumDisplaySettingsExW").orElseThrow(),
                        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                                ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
                change = linker.downcallHandle(
                        user32.find("ChangeDisplaySettingsExW").orElseThrow(),
                        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                                ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                                ValueLayout.ADDRESS));
            } catch (Throwable t) {
                devices = null;
                settings = null;
                change = null;
            }
        }
        ENUM_DEVICES = devices;
        ENUM_SETTINGS = settings;
        CHANGE_SETTINGS = change;
    }

    private WindowsDisplays() {
    }

    /** True on Windows when {@code user32} could be linked. */
    public static boolean available() {
        return CHANGE_SETTINGS != null;
    }

    /** Every output of every adapter that has a monitor, attached to the desktop or not. */
    public static List<Output> outputs() {
        List<Output> out = new ArrayList<>();
        if (!available()) {
            return out;
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment adapter = displayDevice(arena);
            for (int i = 0; enumDevices(MemorySegment.NULL, i, adapter, 0); i++) {
                String name = wide(adapter, DD_NAME, 32);
                int flags = adapter.get(ValueLayout.JAVA_INT, DD_FLAGS);
                MemorySegment monitor = displayDevice(arena);
                MemorySegment nameSeg = arena.allocateFrom(name, StandardCharsets.UTF_16LE);
                if (!enumDevices(nameSeg, 0, monitor, GET_DEVICE_INTERFACE_NAME)) {
                    continue;
                }
                String instance = monitorInstance(wide(monitor, DD_ID, 128));
                if (instance == null) {
                    continue;
                }
                MemorySegment dm = devMode(arena);
                boolean attached = (flags & ATTACHED_TO_DESKTOP) != 0;
                int x = 0;
                int y = 0;
                int w = 0;
                int h = 0;
                if (attached && enumSettings(nameSeg, ENUM_CURRENT_SETTINGS, dm, 0)) {
                    x = dm.get(ValueLayout.JAVA_INT, DM_POSITION_X);
                    y = dm.get(ValueLayout.JAVA_INT, DM_POSITION_Y);
                    w = dm.get(ValueLayout.JAVA_INT, DM_WIDTH);
                    h = dm.get(ValueLayout.JAVA_INT, DM_HEIGHT);
                }
                out.add(new Output(name, wide(adapter, DD_STRING, 128), attached,
                        (flags & PRIMARY_DEVICE) != 0, wide(monitor, DD_STRING, 128), instance,
                        x, y, w, h));
            }
        }
        return out;
    }

    /**
     * The device ID of the adapter that owns output {@code deviceName}, as Windows shows it
     * ({@code PCI\VEN_8086&DEV_5917&SUBSYS_...}), or {@code null}. On a PC with two graphics
     * chips it says which one drives the output.
     */
    public static String adapterId(String deviceName) {
        if (!available() || deviceName == null) {
            return null;
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment adapter = displayDevice(arena);
            for (int i = 0; enumDevices(MemorySegment.NULL, i, adapter, 0); i++) {
                if (wide(adapter, DD_NAME, 32).equalsIgnoreCase(deviceName)) {
                    return wide(adapter, DD_ID, 128);
                }
            }
        }
        return null;
    }

    /** The output the monitor {@code instance} hangs on now, or {@code null}. */
    public static Output outputOf(String instance) {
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

    /** The modes {@code deviceName} offers, as the driver lists them, without repeats. */
    public static List<Mode> modes(String deviceName) {
        Set<Mode> out = new LinkedHashSet<>();
        if (!available()) {
            return new ArrayList<>(out);
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment name = arena.allocateFrom(deviceName, StandardCharsets.UTF_16LE);
            MemorySegment dm = devMode(arena);
            for (int i = 0; enumSettings(name, i, dm, RAW_MODE); i++) {
                out.add(mode(dm));
                dm = devMode(arena);
            }
        }
        return new ArrayList<>(out);
    }

    /** The mode {@code deviceName} shows now, or {@code null}. */
    public static Mode current(String deviceName) {
        if (!available()) {
            return null;
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment name = arena.allocateFrom(deviceName, StandardCharsets.UTF_16LE);
            MemorySegment dm = devMode(arena);
            return enumSettings(name, ENUM_CURRENT_SETTINGS, dm, 0) ? mode(dm) : null;
        }
    }

    /**
     * Switches {@code deviceName} to {@code mode} for as long as this process lives; the other
     * outputs are not touched.
     *
     * @return {@link #CHANGE_OK}, or the {@code DISP_CHANGE_*} code of the failure
     */
    public static int setMode(String deviceName, Mode mode) {
        if (!available()) {
            return -1;
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment name = arena.allocateFrom(deviceName, StandardCharsets.UTF_16LE);
            MemorySegment dm = devMode(arena);
            dm.set(ValueLayout.JAVA_INT, DM_FIELDS,
                    FIELD_BITS | FIELD_WIDTH | FIELD_HEIGHT | FIELD_FLAGS | FIELD_FREQUENCY);
            dm.set(ValueLayout.JAVA_INT, DM_BITS, 32);
            dm.set(ValueLayout.JAVA_INT, DM_WIDTH, mode.width());
            dm.set(ValueLayout.JAVA_INT, DM_HEIGHT, mode.height());
            dm.set(ValueLayout.JAVA_INT, DM_FLAGS, mode.interlaced() ? DISPLAY_INTERLACED : 0);
            dm.set(ValueLayout.JAVA_INT, DM_FREQUENCY, mode.frequency());
            return (int) CHANGE_SETTINGS.invokeExact(name, dm, MemorySegment.NULL, FULLSCREEN,
                    MemorySegment.NULL);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** Puts {@code deviceName} back to the mode saved in the registry, the desktop's own. */
    public static int restore(String deviceName) {
        if (!available()) {
            return -1;
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment name = arena.allocateFrom(deviceName, StandardCharsets.UTF_16LE);
            return (int) CHANGE_SETTINGS.invokeExact(name, MemorySegment.NULL,
                    MemorySegment.NULL, 0, MemorySegment.NULL);
        } catch (Throwable t) {
            return -1;
        }
    }

    /**
     * The device instance of a monitor from its interface name:
     * {@code \\?\DISPLAY#DEFAULT_MONITOR#5&af3d6e5&1&UID258#{e6f07b5f-...}} becomes
     * {@code DISPLAY\DEFAULT_MONITOR\5&af3d6e5&1&UID258}.
     */
    static String monitorInstance(String interfaceName) {
        if (interfaceName == null || !interfaceName.startsWith("\\\\?\\")) {
            return null;
        }
        String[] parts = interfaceName.substring(4).split("#");
        if (parts.length < 3) {
            return null;
        }
        return parts[0] + "\\" + parts[1] + "\\" + parts[2];
    }

    private static Mode mode(MemorySegment dm) {
        return new Mode(dm.get(ValueLayout.JAVA_INT, DM_WIDTH),
                dm.get(ValueLayout.JAVA_INT, DM_HEIGHT),
                dm.get(ValueLayout.JAVA_INT, DM_FREQUENCY),
                (dm.get(ValueLayout.JAVA_INT, DM_FLAGS) & DISPLAY_INTERLACED) != 0);
    }

    private static MemorySegment displayDevice(Arena arena) {
        MemorySegment dd = arena.allocate(DD_SIZE);
        dd.set(ValueLayout.JAVA_INT, 0, DD_SIZE);
        return dd;
    }

    private static MemorySegment devMode(Arena arena) {
        MemorySegment dm = arena.allocate(DM_SIZE);
        dm.set(ValueLayout.JAVA_SHORT, DM_SIZE_FIELD, (short) DM_SIZE);
        return dm;
    }

    private static boolean enumDevices(MemorySegment device, int index, MemorySegment out,
            int flags) {
        try {
            return (int) ENUM_DEVICES.invokeExact(device, index, out, flags) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean enumSettings(MemorySegment device, int index, MemorySegment out,
            int flags) {
        try {
            return (int) ENUM_SETTINGS.invokeExact(device, index, out, flags) != 0;
        } catch (Throwable t) {
            return false;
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
