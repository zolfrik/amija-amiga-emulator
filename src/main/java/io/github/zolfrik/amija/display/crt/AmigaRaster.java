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

import java.util.ArrayList;
import java.util.List;

/**
 * The emulated Amiga raster as a CRT video timing.
 *
 * <p>The raw frame the emulation produces is already the Amiga's signal: four samples per
 * colour clock (the hires pixel rate), every line from horizontal sync, borders and blanking
 * included. The timing built here is that raster: the hires pixel clock, one line per
 * emulated line, both syncs where Agnus puts them, and a fixed window of the raw frame as
 * the active area. Lores and hires share it, so the mode changes only with the video
 * standard or interlace.
 */
public final class AmigaRaster {

    /** Hires pixel clock, twice the PAL master clock. */
    public static final long PAL_PIXEL_CLOCK_HZ = 14_187_580L;
    /** Hires pixel clock, twice the NTSC master clock. */
    public static final long NTSC_PIXEL_CLOCK_HZ = 14_318_180L;

    /** Active width, in hires pixels: 180 colour clocks. */
    public static final int WIDTH = 720;
    /**
     * First raw raster column of the active area. The raw line starts at horizontal sync
     * (colour clock 18) with four pixels per colour clock, so this is colour clock 49.
     */
    public static final int FIRST_COLUMN = 124;
    /** Horizontal sync lasts from colour clock 18 to 35: 17 colour clocks. */
    public static final int HSYNC_PIXELS = 17 * 4;
    /** First raster line after vertical blanking: PAL. */
    public static final int FIRST_ROW_PAL = 26;
    /** First raster line after vertical blanking: NTSC. */
    public static final int FIRST_ROW_NTSC = 21;

    /**
     * Active width of the modes for a CRT on the PC's own output, in hires pixels: wider than
     * {@link #WIDTH}, so the active area covers all a tube shows of the line and the picture
     * can be moved inside it ({@link #crtTiming}).
     */
    public static final int CRT_WIDTH = 768;
    /** First raw raster column of {@link #CRT_WIDTH}: 44 pixels of back porch after sync. */
    public static final int CRT_FIRST_COLUMN = 112;

    /** Super resolution factors offered: every Amiga pixel width stays a whole count. */
    public static final List<Integer> SUPER_RESOLUTION_FACTORS = List.of(1, 2, 4);
    /**
     * Default super resolution factor: the native raster. Higher factors are a user option,
     * for outputs with a minimum pixel clock above the native one.
     */
    public static final int DEFAULT_SUPER_RESOLUTION = 1;

    private AmigaRaster() {
    }

    /**
     * The modes a CRT needs to show every Amiga standard, at super resolution {@code k}: both
     * progressive modes, the preferred standard first, then, if wanted, both interlaced ones
     * in the same order.
     */
    public static List<CrtModeline> crtModes(boolean ntscPreferred, int k, boolean interlace) {
        if (!SUPER_RESOLUTION_FACTORS.contains(k)) {
            throw new IllegalArgumentException("super resolution factor " + k);
        }
        List<CrtModeline> modes = new ArrayList<>();
        for (boolean lace : interlace ? new boolean[]{false, true} : new boolean[]{false}) {
            modes.add(crtTiming(ntscPreferred, lace).superResolution(k));
            modes.add(crtTiming(!ntscPreferred, lace).superResolution(k));
        }
        return modes;
    }

    /**
     * The modes installed for super resolution {@code k}: the native ones always, those at
     * {@code k} as well, each standard progressive and interlaced. At most eight, what one
     * EDID holds.
     */
    public static List<CrtModeline> installedModes(int k) {
        List<CrtModeline> m = new ArrayList<>(crtModes(false, 1, true));
        if (k != 1) {
            m.addAll(crtModes(false, k, true));
        }
        return m;
    }

    /**
     * The Amiga raster as a mode for a CRT on the PC's own output: the lines, syncs and
     * frequencies of {@link #timing(boolean, boolean)}, with the active area widened to
     * {@link #CRT_WIDTH} from {@link #CRT_FIRST_COLUMN}. The installed mode cannot move its
     * syncs at run time, so the picture is positioned by moving the window of the raster
     * instead; the wider active area keeps the moved picture from uncovering the blanking.
     */
    public static CrtModeline crtTiming(boolean ntsc, boolean interlaced) {
        CrtModeline m = timing(ntsc, interlaced);
        int hSyncStart = m.hTotal() - CRT_FIRST_COLUMN;
        return new CrtModeline(m.pixelClockHz(), CRT_WIDTH, hSyncStart,
                hSyncStart + HSYNC_PIXELS, m.hTotal(), m.vActive(), m.vSyncStart(),
                m.vSyncEnd(), m.vTotal(), interlaced);
    }

    /** First raw raster row of the active area for this standard. */
    public static int firstRow(boolean ntsc) {
        return ntsc ? FIRST_ROW_NTSC : FIRST_ROW_PAL;
    }

    /** The Amiga raster for this standard, with the picture where a real machine puts it. */
    public static CrtModeline timing(boolean ntsc, boolean interlaced) {
        return timing(ntsc, interlaced, 0, 0);
    }

    /**
     * The Amiga raster with its syncs moved.
     *
     * <p>Horizontally: a PAL line is 227 colour clocks, 908 hires pixels; an NTSC line
     * alternates 227 and 228, so its line is the average, 910. Sync starts where the next raw
     * line starts. Vertically: the active area starts at the first line after vertical
     * blanking and runs to the last line of the field; vertical sync covers lines 3-5 (PAL)
     * or 3-6 (NTSC) of the next field.
     *
     * <p>Shifting moves the syncs, not the window: the same raster is sent and lands
     * elsewhere on the tube. Where the shift leaves less room than the window needs, the
     * window loses its right columns or bottom lines, which lie outside the tube anyway.
     *
     * @param hShift hires pixels to move the picture right (negative: left)
     * @param vShift lines to move the picture down (negative: up)
     */
    public static CrtModeline timing(boolean ntsc, boolean interlaced, int hShift, int vShift) {
        int hTotal = ntsc ? 910 : 908;
        long pclock = ntsc ? NTSC_PIXEL_CLOCK_HZ : PAL_PIXEL_CLOCK_HZ;
        // Pixels from the start of hsync to the first pixel of the window.
        int startPx = Math.max(FIRST_COLUMN + hShift, HSYNC_PIXELS + 8);
        int hSyncStart = hTotal - startPx;
        int hActive = Math.min(WIDTH, hSyncStart);

        int vTotal = ntsc ? 262 : 312;
        int firstRow = firstRow(ntsc);
        int vsyncStart = 3;
        int vsyncEnd = ntsc ? 6 : 5;
        // Upwards the picture can move only until vertical sync reaches the end of the field.
        int vSyncStart = Math.min(vTotal + vsyncStart - firstRow - vShift,
                vTotal - (vsyncEnd - vsyncStart) - 1);
        int vSyncEnd = vSyncStart + vsyncEnd - vsyncStart;
        int vActive = Math.min(vTotal - firstRow, vSyncStart);
        return new CrtModeline(pclock, hActive, hSyncStart, hSyncStart + HSYNC_PIXELS, hTotal,
                vActive, vSyncStart, vSyncEnd, vTotal, interlaced);
    }
}
