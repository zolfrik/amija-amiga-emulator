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
 * Reads what an EDID says: who made it, its name, its detailed timings.
 *
 * <p>Only what AmiJa needs to recognise its own EDID and the modes it installed; every
 * method takes the raw bytes, a base block of 128 bytes optionally followed by extension
 * blocks, and fails on nothing: a malformed EDID simply yields no name or fewer timings.
 */
public final class Edid {

    private static final int BLOCK = 128;
    private static final int DESCRIPTOR = 18;
    private static final byte[] HEADER = {0, -1, -1, -1, -1, -1, -1, 0};

    private Edid() {
    }

    /** Whether the base block has the EDID header and every whole block sums to zero. */
    public static boolean isValid(byte[] e) {
        if (e == null || e.length < BLOCK || e.length % BLOCK != 0) {
            return false;
        }
        for (int i = 0; i < HEADER.length; i++) {
            if (e[i] != HEADER[i]) {
                return false;
            }
        }
        for (int b = 0; b < e.length; b += BLOCK) {
            int sum = 0;
            for (int i = b; i < b + BLOCK; i++) {
                sum += e[i] & 0xFF;
            }
            if ((sum & 0xFF) != 0) {
                return false;
            }
        }
        return true;
    }

    /** The three-letter manufacturer code. */
    public static String manufacturer(byte[] e) {
        int id = ((e[8] & 0xFF) << 8) | (e[9] & 0xFF);
        return new String(new char[]{(char) ('@' + ((id >> 10) & 31)),
                (char) ('@' + ((id >> 5) & 31)), (char) ('@' + (id & 31))});
    }

    public static int productCode(byte[] e) {
        return (e[10] & 0xFF) | ((e[11] & 0xFF) << 8);
    }

    /** The monitor name descriptor of the base block, or {@code null}. */
    public static String monitorName(byte[] e) {
        for (int at = 54; at < 54 + 4 * DESCRIPTOR; at += DESCRIPTOR) {
            if (e[at] == 0 && e[at + 1] == 0 && (e[at + 3] & 0xFF) == 0xFC) {
                StringBuilder s = new StringBuilder();
                for (int i = at + 5; i < at + DESCRIPTOR && e[i] != 0x0A; i++) {
                    s.append((char) (e[i] & 0xFF));
                }
                return s.toString().strip();
            }
        }
        return null;
    }

    /** Whether this is an EDID AmiJa wrote ({@link EdidBuilder}). */
    public static boolean isAmija(byte[] e) {
        return isValid(e) && EdidBuilder.MANUFACTURER.equals(manufacturer(e))
                && productCode(e) == EdidBuilder.PRODUCT_CODE
                && EdidBuilder.MONITOR_NAME.equals(monitorName(e));
    }

    /**
     * Every detailed timing, base block first, then each CTA-861 extension block. Both syncs
     * are reported as the counts they are; polarity and image size are not kept.
     */
    public static List<CrtModeline> detailedTimings(byte[] e) {
        List<CrtModeline> out = new ArrayList<>();
        for (int at = 54; at < 54 + 4 * DESCRIPTOR; at += DESCRIPTOR) {
            addTiming(out, e, at);
        }
        for (int b = BLOCK; b + BLOCK <= e.length; b += BLOCK) {
            if (e[b] != 0x02) {
                continue;
            }
            int d = e[b + 2] & 0xFF;
            if (d < 4) {
                continue;
            }
            for (int at = b + d; at + DESCRIPTOR <= b + BLOCK - 1; at += DESCRIPTOR) {
                if (e[at] == 0 && e[at + 1] == 0) {
                    break;
                }
                addTiming(out, e, at);
            }
        }
        return out;
    }

    private static void addTiming(List<CrtModeline> out, byte[] e, int at) {
        int units = (e[at] & 0xFF) | ((e[at + 1] & 0xFF) << 8);
        if (units == 0) {
            return;
        }
        int hActive = (e[at + 2] & 0xFF) | ((e[at + 4] & 0xF0) << 4);
        int hBlank = (e[at + 3] & 0xFF) | ((e[at + 4] & 0x0F) << 8);
        int vActive = (e[at + 5] & 0xFF) | ((e[at + 7] & 0xF0) << 4);
        int vBlank = (e[at + 6] & 0xFF) | ((e[at + 7] & 0x0F) << 8);
        int hOffset = (e[at + 8] & 0xFF) | ((e[at + 11] & 0xC0) << 2);
        int hWidth = (e[at + 9] & 0xFF) | ((e[at + 11] & 0x30) << 4);
        int vOffset = ((e[at + 10] & 0xF0) >> 4) | ((e[at + 11] & 0x0C) << 2);
        int vWidth = (e[at + 10] & 0x0F) | ((e[at + 11] & 0x03) << 4);
        boolean interlaced = (e[at + 17] & 0x80) != 0;
        try {
            out.add(new CrtModeline(units * EdidBuilder.CLOCK_UNIT_HZ, hActive,
                    hActive + hOffset, hActive + hOffset + hWidth, hActive + hBlank, vActive,
                    vActive + vOffset, vActive + vOffset + vWidth, vActive + vBlank,
                    interlaced));
        } catch (IllegalArgumentException malformed) {
            // A timing that is not a valid mode is skipped.
        }
    }
}
