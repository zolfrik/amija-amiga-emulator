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

/**
 * A video timing for a CRT, in modeline terms.
 *
 * <p>The vertical figures describe one <em>field</em>: a progressive mode is one field per
 * frame, an interlaced one two fields of {@code vTotal + 1/2} lines each, so a frame is
 * {@code 2 * vTotal + 1} lines. {@code hSyncStart}/{@code hSyncEnd} and
 * {@code vSyncStart}/{@code vSyncEnd} are counted from the start of the active area, as in a
 * modeline. Both syncs are negative, as the Amiga's are.
 *
 * @param pixelClockHz pixel clock in Hz
 * @param interlaced   whether the mode is interlaced
 */
public record CrtModeline(long pixelClockHz, int hActive, int hSyncStart, int hSyncEnd,
        int hTotal, int vActive, int vSyncStart, int vSyncEnd, int vTotal,
        boolean interlaced) {

    public CrtModeline {
        if (pixelClockHz <= 0) {
            throw new IllegalArgumentException("pixel clock " + pixelClockHz);
        }
        if (hActive <= 0 || hActive > hSyncStart || hSyncStart >= hSyncEnd
                || hSyncEnd >= hTotal) {
            throw new IllegalArgumentException("horizontal timing " + hActive + "/"
                    + hSyncStart + "/" + hSyncEnd + "/" + hTotal);
        }
        if (vActive <= 0 || vActive > vSyncStart || vSyncStart >= vSyncEnd
                || vSyncEnd >= vTotal) {
            throw new IllegalArgumentException("vertical timing " + vActive + "/"
                    + vSyncStart + "/" + vSyncEnd + "/" + vTotal);
        }
    }

    /** Line rate in Hz. */
    public double lineRateHz() {
        return (double) pixelClockHz / hTotal;
    }

    /** Field rate in Hz: the frame rate of a progressive mode, twice it when interlaced. */
    public double fieldRateHz() {
        return interlaced ? 2 * lineRateHz() / (2 * vTotal + 1) : lineRateHz() / vTotal;
    }

    /** Lines of a whole frame: {@code 2 * vTotal + 1} when interlaced. */
    public int frameLines() {
        return interlaced ? 2 * vTotal + 1 : vTotal;
    }

    /**
     * The same signal sampled {@code k} times as finely along the line: pixel clock and every
     * horizontal figure multiplied by {@code k}, the vertical ones untouched. Line and field
     * rates do not change.
     */
    public CrtModeline superResolution(int k) {
        if (k < 1) {
            throw new IllegalArgumentException("super resolution factor " + k);
        }
        return new CrtModeline(pixelClockHz * k, hActive * k, hSyncStart * k, hSyncEnd * k,
                hTotal * k, vActive, vSyncStart, vSyncEnd, vTotal, interlaced);
    }

    /** The same mode with the pixel clock replaced, every count unchanged. */
    public CrtModeline withPixelClock(long hz) {
        return new CrtModeline(hz, hActive, hSyncStart, hSyncEnd, hTotal, vActive, vSyncStart,
                vSyncEnd, vTotal, interlaced);
    }

    @Override
    public String toString() {
        return String.format(java.util.Locale.ROOT,
                "%.6f MHz  %d %d %d %d  %d %d %d %d%s  (%.3f kHz, %.4f Hz)",
                pixelClockHz / 1e6, hActive, hSyncStart, hSyncEnd, hTotal, vActive,
                vSyncStart, vSyncEnd, vTotal, interlaced ? " interlace" : "",
                lineRateHz() / 1e3, fieldRateHz());
    }
}
