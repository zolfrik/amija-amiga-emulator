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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Writes the Amiga modes to files, for the ways of installing them that AmiJa does not drive
 * itself: an EDID emulator plugged between the output and the CRT, a kernel EDID on Linux,
 * the custom resolution panel of a video driver, or {@code xrandr} typed by hand.
 *
 * <p>Two files: the EDID that Install writes, byte for byte, and a text file with every mode
 * as a table of timings and as {@code xrandr} commands. The modes are those Install writes for
 * the same super resolution ({@link WindowsCrtInstall#modes(int)}).
 */
public final class CrtModeExport {

    /** The EDID, 128 or 256 bytes, analog input. */
    public static final String EDID_FILE = "amija-crt-edid.bin";
    /** The timings and the {@code xrandr} commands. */
    public static final String MODELINES_FILE = "amija-crt-modelines.txt";

    /** Output name used in the {@code xrandr} examples; the user replaces it with theirs. */
    static final String XRANDR_OUTPUT = "VGA-1";

    private CrtModeExport() {
    }

    /**
     * Writes both files into {@code dir}, creating it, replacing earlier exports.
     *
     * @return the EDID file written
     */
    public static Path export(Path dir, int k) throws IOException {
        List<CrtModeline> modes = WindowsCrtInstall.modes(k);
        Files.createDirectories(dir);
        Path edid = dir.resolve(EDID_FILE);
        Files.write(edid, EdidBuilder.build(modes, EdidBuilder.Input.ANALOG));
        Files.writeString(dir.resolve(MODELINES_FILE), modelinesText(modes, k),
                StandardCharsets.UTF_8);
        return edid;
    }

    /** The name of a mode: standard, scan, size as the system lists it. */
    static String name(CrtModeline m) {
        return String.format(Locale.ROOT, "AmiJa_%s%s_%dx%d", isPal(m) ? "PAL" : "NTSC",
                m.interlaced() ? "_lace" : "", m.hActive(), frameActive(m));
    }

    /**
     * The mode as an X11 modeline: clock in MHz, then the horizontal and vertical figures.
     * Interlaced vertical figures count the lines of a whole frame, as X11 expects.
     */
    static String modeline(CrtModeline m) {
        int v = m.interlaced() ? 2 : 1;
        return String.format(Locale.ROOT, "\"%s\" %.5f %d %d %d %d %d %d %d %d -hsync -vsync%s",
                name(m), m.pixelClockHz() / 1e6, m.hActive(), m.hSyncStart(), m.hSyncEnd(),
                m.hTotal(), m.vActive() * v, m.vSyncStart() * v, m.vSyncEnd() * v,
                m.frameLines(), m.interlaced() ? " Interlace" : "");
    }

    /** The text file: what it is for, a table of the timings, the {@code xrandr} commands. */
    static String modelinesText(List<CrtModeline> modes, int k) {
        StringBuilder s = new StringBuilder();
        s.append("AmiJa - Amiga video modes for a 15 kHz CRT on a second output of the PC\n");
        s.append(String.format(Locale.ROOT, "Super resolution: %s%n%n",
                k == 1 ? "native" : k + "x (native modes included)"));
        s.append(EDID_FILE).append(" holds the same modes as an EDID (analog input): the\n");
        s.append("file to load into an EDID emulator, or to give the Linux kernel as\n");
        s.append("drm.edid_firmware. Both syncs are negative. Interlaced vertical figures\n");
        s.append("count the lines of a whole frame.\n\n");
        s.append(String.format(Locale.ROOT, "%-24s %10s %6s %6s %6s %6s %6s %6s %6s %6s %9s %8s%n",
                "Mode", "Clock MHz", "hAct", "hSyS", "hSyE", "hTot", "vAct", "vSyS", "vSyE",
                "vTot", "Line kHz", "Field Hz"));
        for (CrtModeline m : modes) {
            int v = m.interlaced() ? 2 : 1;
            s.append(String.format(Locale.ROOT,
                    "%-24s %10.5f %6d %6d %6d %6d %6d %6d %6d %6d %9.4f %8.4f%n", name(m),
                    m.pixelClockHz() / 1e6, m.hActive(), m.hSyncStart(), m.hSyncEnd(),
                    m.hTotal(), m.vActive() * v, m.vSyncStart() * v, m.vSyncEnd() * v,
                    m.frameLines(), m.lineRateHz() / 1e3, m.fieldRateHz()));
        }
        s.append("\nLinux, X11 session (replace ").append(XRANDR_OUTPUT)
                .append(" with the CRT's output, as `xrandr` lists it):\n\n");
        for (CrtModeline m : modes) {
            s.append("xrandr --newmode ").append(modeline(m)).append('\n');
        }
        for (CrtModeline m : modes) {
            s.append("xrandr --addmode ").append(XRANDR_OUTPUT).append(' ')
                    .append(name(m)).append('\n');
        }
        s.append("xrandr --output ").append(XRANDR_OUTPUT).append(" --mode ")
                .append(name(modes.get(0))).append('\n');
        return s.toString();
    }

    private static boolean isPal(CrtModeline m) {
        return m.fieldRateHz() < 55;
    }

    private static int frameActive(CrtModeline m) {
        return m.interlaced() ? 2 * m.vActive() : m.vActive();
    }
}
