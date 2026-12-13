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

package io.github.zolfrik.amija.net.mister;

import io.github.zolfrik.amija.display.crt.AmigaRaster;
import io.github.zolfrik.amija.display.crt.CrtModeline;

/**
 * A video mode for the MiSTer, in modeline terms.
 *
 * <p>{@code hBegin}/{@code hEnd} are the start and end of horizontal sync, likewise
 * {@code vBegin}/{@code vEnd}. {@code interlace} is 0 for progressive, 1 for interlaced
 * (each blit carries one field of {@code vActive / 2} lines), 2 for a progressive
 * framebuffer shown on an interlaced modeline.
 *
 * <p>The Amiga presets are the emulated raster itself, {@link AmigaRaster}, written in the
 * MiSTer's terms: interlaced figures count whole frames.
 */
public record GroovyModeline(double pclockMHz, int hActive, int hBegin, int hEnd, int hTotal,
        int vActive, int vBegin, int vEnd, int vTotal, int interlace) {

    public static final double PAL_PCLOCK_MHZ = AmigaRaster.PAL_PIXEL_CLOCK_HZ / 1e6;
    public static final double NTSC_PCLOCK_MHZ = AmigaRaster.NTSC_PIXEL_CLOCK_HZ / 1e6;

    /** Visible width sent to the MiSTer, in hires pixels. */
    public static final int AMIGA_WIDTH = AmigaRaster.WIDTH;
    /** First raw raster column sent. */
    public static final int AMIGA_FIRST_COLUMN = AmigaRaster.FIRST_COLUMN;
    /** First raster line after vertical blanking: PAL. */
    public static final int AMIGA_FIRST_ROW_PAL = AmigaRaster.FIRST_ROW_PAL;
    /** First raster line after vertical blanking: NTSC. */
    public static final int AMIGA_FIRST_ROW_NTSC = AmigaRaster.FIRST_ROW_NTSC;

    /**
     * User adjustment of the picture on the tube.
     *
     * @param hShift pixels to move the picture right (negative: left), in hires pixels
     * @param vShift lines to move the picture down (negative: up)
     */
    public record Geometry(int hShift, int vShift) {

        public static final int H_SHIFT_MAX = 64;
        public static final int V_SHIFT_MAX = 20;
        public static final Geometry NEUTRAL = new Geometry(0, 0);

        public Geometry {
            if (Math.abs(hShift) > H_SHIFT_MAX) {
                throw new IllegalArgumentException("hshift outside +-" + H_SHIFT_MAX + ": "
                        + hShift);
            }
            if (Math.abs(vShift) > V_SHIFT_MAX) {
                throw new IllegalArgumentException("vshift outside +-" + V_SHIFT_MAX + ": "
                        + vShift);
            }
        }
    }

    public static final GroovyModeline PAL = amiga(false, false);
    public static final GroovyModeline PAL_LACE = amiga(false, true);
    public static final GroovyModeline NTSC = amiga(true, false);
    public static final GroovyModeline NTSC_LACE = amiga(true, true);

    public GroovyModeline {
        if (!(pclockMHz > 0) || pclockMHz > 200) {
            throw new IllegalArgumentException("pclock " + pclockMHz);
        }
        if (hActive <= 0 || hActive > hBegin || hBegin >= hEnd || hEnd >= hTotal
                || hTotal > 0xFFFF) {
            throw new IllegalArgumentException("horizontal timing " + hActive + "/" + hBegin
                    + "/" + hEnd + "/" + hTotal);
        }
        if (vActive <= 0 || vActive > vBegin || vBegin >= vEnd || vEnd >= vTotal
                || vTotal > 0xFFFF) {
            throw new IllegalArgumentException("vertical timing " + vActive + "/" + vBegin
                    + "/" + vEnd + "/" + vTotal);
        }
        if (interlace < 0 || interlace > 2) {
            throw new IllegalArgumentException("interlace " + interlace);
        }
        if (interlace == 1 && (vActive & 1) != 0) {
            throw new IllegalArgumentException("interlaced vActive must be even: " + vActive);
        }
    }

    /** The modeline that reproduces the Amiga raster, {@link AmigaRaster#timing}. */
    public static GroovyModeline amiga(boolean ntsc, boolean interlaced) {
        return amiga(ntsc, interlaced, Geometry.NEUTRAL);
    }

    /**
     * {@link #amiga(boolean, boolean)} adjusted by the user: the syncs move, the window does
     * not ({@link AmigaRaster#timing(boolean, boolean, int, int)}).
     */
    public static GroovyModeline amiga(boolean ntsc, boolean interlaced, Geometry g) {
        return of(AmigaRaster.timing(ntsc, interlaced, g.hShift(), g.vShift()));
    }

    /** A CRT timing in the MiSTer's terms: an interlaced one counts whole frames. */
    public static GroovyModeline of(CrtModeline m) {
        double pclock = m.pixelClockHz() / 1e6;
        if (m.interlaced()) {
            return new GroovyModeline(pclock, m.hActive(), m.hSyncStart(), m.hSyncEnd(),
                    m.hTotal(), m.vActive() * 2, m.vSyncStart() * 2, m.vSyncEnd() * 2,
                    m.frameLines(), 1);
        }
        return new GroovyModeline(pclock, m.hActive(), m.hSyncStart(), m.hSyncEnd(),
                m.hTotal(), m.vActive(), m.vSyncStart(), m.vSyncEnd(), m.vTotal(), 0);
    }

    /** First raw raster row of the window for this standard. */
    public static int amigaFirstRow(boolean ntsc) {
        return AmigaRaster.firstRow(ntsc);
    }

    public boolean interlaced() {
        return interlace != 0;
    }

    /** Lines carried by one blit. */
    public int linesPerBlit() {
        return interlace == 1 ? vActive / 2 : vActive;
    }

    /** Bytes of one uncompressed blit in the given pixel layout. */
    public int blitBytes(GroovyProtocol.RgbMode rgb) {
        return hActive * linesPerBlit() * rgb.bytesPerPixel;
    }

    public double lineRateHz() {
        return pclockMHz * 1e6 / hTotal;
    }

    /** Rate at which the MiSTer consumes blits: fields per second when interlaced. */
    public double blitRateHz() {
        double frame = lineRateHz() / vTotal;
        return interlaced() ? frame * 2 : frame;
    }

    /** Nanoseconds per blit, the period the emulation has to match. */
    public double blitPeriodNs() {
        return 1e9 / blitRateHz();
    }
}
