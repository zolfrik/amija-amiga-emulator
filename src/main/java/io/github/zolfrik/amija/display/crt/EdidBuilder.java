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

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Builds the EDID that tells the operating system which modes a CRT accepts.
 *
 * <p>A base block (E-EDID 1.3) holds the first two modes, the first one preferred, a range
 * limits descriptor that covers every mode and the monitor name; the other modes go to one
 * CTA-861 extension block, which holds six. Every mode is a detailed timing descriptor, so
 * the pixel clock is rounded to the 10 kHz the format counts in
 * ({@link #representable(CrtModeline)}).
 *
 * <p>The EDID is recognisable as AmiJa's by its manufacturer code {@value #MANUFACTURER},
 * its product code and its name ({@link Edid#isAmija(byte[])}).
 */
public final class EdidBuilder {

    /** Three-letter PNP manufacturer code; not assigned to any manufacturer. */
    public static final String MANUFACTURER = "AMJ";
    /** Product code of the AmiJa CRT EDID, format 1. */
    public static final int PRODUCT_CODE = 0x0001;
    /** Monitor name descriptor. */
    public static final String MONITOR_NAME = "AmiJa CRT";
    /** Modes a base block and one extension block can hold. */
    public static final int MAX_MODES = 2 + 6;

    /** Unit of the pixel clock in a detailed timing descriptor. */
    public static final long CLOCK_UNIT_HZ = 10_000;

    /** How the monitor says it is connected. */
    public enum Input {
        /** Analog RGB with separate or composite sync: a VGA connector. */
        ANALOG,
        /** Digital input: what an HDMI or DisplayPort sink reports. */
        DIGITAL
    }

    /** Screen size declared for a 4:3 tube, in millimetres. */
    private static final int WIDTH_MM = 480;
    private static final int HEIGHT_MM = 360;

    private static final int BLOCK = 128;
    private static final int DESCRIPTOR = 18;

    private EdidBuilder() {
    }

    /** The mode as an EDID can carry it: pixel clock rounded to {@link #CLOCK_UNIT_HZ}. */
    public static CrtModeline representable(CrtModeline m) {
        long units = Math.round((double) m.pixelClockHz() / CLOCK_UNIT_HZ);
        return m.withPixelClock(units * CLOCK_UNIT_HZ);
    }

    /**
     * The EDID for these modes, the first one preferred.
     *
     * @return one block of 128 bytes, or two when the modes do not fit the base block or the
     *         input is digital (a digital sink is expected to carry a CTA-861 extension)
     * @throws IllegalArgumentException when there are no modes, more than {@link #MAX_MODES},
     *         or a mode a detailed timing descriptor cannot express
     */
    public static byte[] build(List<CrtModeline> modes, Input input) {
        if (modes.isEmpty() || modes.size() > MAX_MODES) {
            throw new IllegalArgumentException("modes: " + modes.size());
        }
        boolean extension = modes.size() > 2 || input == Input.DIGITAL;
        byte[] edid = new byte[extension ? 2 * BLOCK : BLOCK];
        baseBlock(edid, modes, input, extension);
        if (extension) {
            ctaBlock(edid, BLOCK, modes.subList(Math.min(2, modes.size()), modes.size()));
        }
        return edid;
    }

    private static void baseBlock(byte[] e, List<CrtModeline> modes, Input input,
            boolean extension) {
        for (int i = 1; i <= 6; i++) {
            e[i] = (byte) 0xFF;
        }
        int id = ((MANUFACTURER.charAt(0) - '@') << 10) | ((MANUFACTURER.charAt(1) - '@') << 5)
                | (MANUFACTURER.charAt(2) - '@');
        e[8] = (byte) (id >> 8);
        e[9] = (byte) id;
        e[10] = (byte) PRODUCT_CODE;
        e[11] = (byte) (PRODUCT_CODE >> 8);
        // Serial number 0, week unspecified, model year 2026.
        e[17] = (byte) (2026 - 1990);
        e[18] = 1;
        e[19] = 3;
        // Analog: 0.7 V / 0.3 V levels, separate and composite sync accepted. Digital: plain.
        e[20] = (byte) (input == Input.DIGITAL ? 0x80 : 0x0C);
        e[21] = (byte) (WIDTH_MM / 10);
        e[22] = (byte) (HEIGHT_MM / 10);
        e[23] = (byte) 120; // gamma 2.2
        // RGB colour display; the first detailed timing is the preferred mode.
        e[24] = (byte) 0x0A;
        chromaticity(e);
        // No established timings; standard timings unused.
        for (int i = 38; i < 54; i++) {
            e[i] = 1;
        }
        int at = 54;
        for (int i = 0; i < Math.min(2, modes.size()); i++, at += DESCRIPTOR) {
            detailedTiming(e, at, modes.get(i));
        }
        rangeLimits(e, at, modes);
        at += DESCRIPTOR;
        name(e, at);
        at += DESCRIPTOR;
        if (at < 54 + 4 * DESCRIPTOR) {
            dummy(e, at);
        }
        e[126] = (byte) (extension ? 1 : 0);
        checksum(e, 0);
    }

    /** sRGB primaries and D65 white, as ten-bit fractions. */
    private static void chromaticity(byte[] e) {
        int[] v = {fraction(0.640), fraction(0.330), fraction(0.300), fraction(0.600),
                fraction(0.150), fraction(0.060), fraction(0.3127), fraction(0.3290)};
        e[25] = (byte) (((v[0] & 3) << 6) | ((v[1] & 3) << 4) | ((v[2] & 3) << 2) | (v[3] & 3));
        e[26] = (byte) (((v[4] & 3) << 6) | ((v[5] & 3) << 4) | ((v[6] & 3) << 2) | (v[7] & 3));
        for (int i = 0; i < 8; i++) {
            e[27 + i] = (byte) (v[i] >> 2);
        }
    }

    private static int fraction(double x) {
        return (int) Math.round(x * 1024);
    }

    private static void ctaBlock(byte[] e, int base, List<CrtModeline> modes) {
        e[base] = 0x02;
        e[base + 1] = 0x03;
        // No data blocks: the detailed timings start right after the header.
        e[base + 2] = 4;
        e[base + 3] = 0;
        int at = base + 4;
        for (CrtModeline m : modes) {
            detailedTiming(e, at, m);
            at += DESCRIPTOR;
        }
        checksum(e, base);
    }

    /** The 18-byte detailed timing descriptor of one mode. */
    public static byte[] detailedTiming(CrtModeline m) {
        byte[] d = new byte[DESCRIPTOR];
        detailedTiming(d, 0, m);
        return d;
    }

    private static void detailedTiming(byte[] e, int at, CrtModeline m) {
        long units = Math.round((double) m.pixelClockHz() / CLOCK_UNIT_HZ);
        int hBlank = m.hTotal() - m.hActive();
        int hOffset = m.hSyncStart() - m.hActive();
        int hWidth = m.hSyncEnd() - m.hSyncStart();
        int vBlank = m.vTotal() - m.vActive();
        int vOffset = m.vSyncStart() - m.vActive();
        int vWidth = m.vSyncEnd() - m.vSyncStart();
        check(units >= 1 && units <= 0xFFFF, "pixel clock", m);
        check(m.hActive() <= 0xFFF && hBlank <= 0xFFF, "horizontal active/blanking", m);
        check(m.vActive() <= 0xFFF && vBlank <= 0xFFF, "vertical active/blanking", m);
        check(hOffset <= 0x3FF && hWidth <= 0x3FF, "horizontal sync", m);
        check(vOffset <= 0x3F && vWidth <= 0x3F, "vertical sync", m);
        e[at] = (byte) units;
        e[at + 1] = (byte) (units >> 8);
        e[at + 2] = (byte) m.hActive();
        e[at + 3] = (byte) hBlank;
        e[at + 4] = (byte) (((m.hActive() >> 8) << 4) | (hBlank >> 8));
        e[at + 5] = (byte) m.vActive();
        e[at + 6] = (byte) vBlank;
        e[at + 7] = (byte) (((m.vActive() >> 8) << 4) | (vBlank >> 8));
        e[at + 8] = (byte) hOffset;
        e[at + 9] = (byte) hWidth;
        e[at + 10] = (byte) (((vOffset & 0xF) << 4) | (vWidth & 0xF));
        e[at + 11] = (byte) (((hOffset >> 8) << 6) | ((hWidth >> 8) << 4)
                | ((vOffset >> 4) << 2) | (vWidth >> 4));
        e[at + 12] = (byte) WIDTH_MM;
        e[at + 13] = (byte) HEIGHT_MM;
        e[at + 14] = (byte) (((WIDTH_MM >> 8) << 4) | (HEIGHT_MM >> 8));
        // Digital separate sync, both negative; bit 7 interlaced.
        e[at + 17] = (byte) (0x18 | (m.interlaced() ? 0x80 : 0));
    }

    private static void check(boolean ok, String what, CrtModeline m) {
        if (!ok) {
            throw new IllegalArgumentException(what + " out of EDID range: " + m);
        }
    }

    /** Range limits that hold every mode, rounded outwards to whole Hz, kHz and 10 MHz. */
    private static void rangeLimits(byte[] e, int at, List<CrtModeline> modes) {
        double vMin = Double.MAX_VALUE;
        double vMax = 0;
        double hMin = Double.MAX_VALUE;
        double hMax = 0;
        long clockMax = 0;
        for (CrtModeline m : modes) {
            CrtModeline r = representable(m);
            vMin = Math.min(vMin, r.fieldRateHz());
            vMax = Math.max(vMax, r.fieldRateHz());
            hMin = Math.min(hMin, r.lineRateHz());
            hMax = Math.max(hMax, r.lineRateHz());
            clockMax = Math.max(clockMax, r.pixelClockHz());
        }
        e[at + 3] = (byte) 0xFD;
        e[at + 5] = (byte) Math.floor(vMin);
        e[at + 6] = (byte) Math.ceil(vMax);
        e[at + 7] = (byte) Math.floor(hMin / 1000);
        e[at + 8] = (byte) Math.ceil(hMax / 1000);
        e[at + 9] = (byte) ((clockMax + 9_999_999) / 10_000_000);
        // No secondary timing formula; the rest is padding.
        e[at + 10] = 0;
        e[at + 11] = 0x0A;
        for (int i = at + 12; i < at + DESCRIPTOR; i++) {
            e[i] = 0x20;
        }
    }

    private static void name(byte[] e, int at) {
        e[at + 3] = (byte) 0xFC;
        byte[] n = MONITOR_NAME.getBytes(StandardCharsets.US_ASCII);
        int i = 0;
        for (; i < n.length; i++) {
            e[at + 5 + i] = n[i];
        }
        if (i < 13) {
            e[at + 5 + i++] = 0x0A;
        }
        for (; i < 13; i++) {
            e[at + 5 + i] = 0x20;
        }
    }

    private static void dummy(byte[] e, int at) {
        e[at + 3] = 0x10;
    }

    private static void checksum(byte[] e, int base) {
        int sum = 0;
        for (int i = base; i < base + BLOCK - 1; i++) {
            sum += e[i] & 0xFF;
        }
        e[base + BLOCK - 1] = (byte) (-sum);
    }
}
