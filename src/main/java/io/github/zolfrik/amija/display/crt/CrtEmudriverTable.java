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
 * The mode table of CRT Emudriver, the modified legacy ATI driver for CRTs, in the format its
 * registry key holds.
 *
 * <p>That driver lists the modes of an analogue output from its own table, not only from the
 * monitor's EDID, and it drops the low progressive modes an EDID offers. Each mode is two
 * entries in the adapter's driver key:
 * <ul>
 *   <li>a timing value named {@code DALDTMCRTBCD<w>X<h>X0X<refresh>}: seventeen big-endian
 *       words, the first holding the flags, the next nine the timing written in decimal
 *       digits (BCD), the last a checksum;</li>
 *   <li>an eight-byte entry in the list of non-standard modes
 *       ({@code DALNonStandardModesBCD1}): width, height, zero and refresh, in BCD.</li>
 * </ul>
 * The driver reads both at start-up only. Interlaced modes are left to the EDID, which this
 * driver takes.
 */
public final class CrtEmudriverTable {

    /** Prefix of a timing value's name. */
    public static final String TIMING_PREFIX = "DALDTMCRTBCD";
    /** The list value the added modes go to. */
    public static final String LIST_VALUE = "DALNonStandardModesBCD1";
    /** The value whose presence marks a driver that has the table. */
    public static final String MARKER_VALUE = "DALNonStandardModesBCD";

    /** Bytes of a timing value. */
    public static final int TIMING_BYTES = 68;
    /** Bytes of a list entry. */
    public static final int LIST_ENTRY_BYTES = 8;

    private static final int HSYNC_NEGATIVE = 0x4;
    private static final int VSYNC_NEGATIVE = 0x8;

    private CrtEmudriverTable() {
    }

    /** The refresh the driver names a progressive mode by: its field rate, rounded. */
    public static int refreshLabel(CrtModeline m) {
        return (int) Math.round(m.fieldRateHz());
    }

    /** Name of the timing value of {@code m}. */
    public static String timingName(CrtModeline m) {
        requireProgressive(m);
        return TIMING_PREFIX + m.hActive() + "X" + m.vActive() + "X0X" + refreshLabel(m);
    }

    /** The timing value of {@code m}; both syncs negative, as the Amiga's. */
    public static byte[] timing(CrtModeline m) {
        requireProgressive(m);
        long units = Math.round((double) m.pixelClockHz() / EdidBuilder.CLOCK_UNIT_HZ);
        int flags = HSYNC_NEGATIVE | VSYNC_NEGATIVE;
        byte[] v = new byte[TIMING_BYTES];
        word(v, 0, flags);
        bcd(v, 4, m.hTotal());
        bcd(v, 8, m.hActive());
        bcd(v, 12, m.hSyncStart());
        bcd(v, 16, m.hSyncEnd() - m.hSyncStart());
        bcd(v, 20, m.vTotal());
        bcd(v, 24, m.vActive());
        bcd(v, 28, m.vSyncStart());
        bcd(v, 32, m.vSyncEnd() - m.vSyncStart());
        bcd(v, 36, (int) units);
        long checksum = 65535 - flags - m.hTotal() - m.hActive() - m.hSyncEnd() - m.vTotal()
                - m.vActive() - m.vSyncEnd() - units;
        word(v, 64, (int) checksum);
        return v;
    }

    /** The list entry of {@code m}. */
    public static byte[] listEntry(CrtModeline m) {
        requireProgressive(m);
        byte[] e = new byte[LIST_ENTRY_BYTES];
        bcd16(e, 0, m.hActive());
        bcd16(e, 2, m.vActive());
        bcd16(e, 6, refreshLabel(m));
        return e;
    }

    private static void requireProgressive(CrtModeline m) {
        if (m.interlaced()) {
            throw new IllegalArgumentException("interlaced modes come from the EDID: " + m);
        }
    }

    private static void word(byte[] v, int at, int value) {
        v[at] = (byte) (value >>> 24);
        v[at + 1] = (byte) (value >>> 16);
        v[at + 2] = (byte) (value >>> 8);
        v[at + 3] = (byte) value;
    }

    /** Eight decimal digits, two per byte. */
    private static void bcd(byte[] v, int at, int value) {
        if (value < 0 || value > 99_999_999) {
            throw new IllegalArgumentException("not expressible in BCD: " + value);
        }
        bcd16(v, at, value / 10_000);
        bcd16(v, at + 2, value % 10_000);
    }

    /** Four decimal digits, two per byte. */
    private static void bcd16(byte[] v, int at, int value) {
        if (value < 0 || value > 9_999) {
            throw new IllegalArgumentException("not expressible in BCD: " + value);
        }
        v[at] = (byte) (((value / 1000) << 4) | ((value / 100) % 10));
        v[at + 1] = (byte) ((((value / 10) % 10) << 4) | (value % 10));
    }
}
