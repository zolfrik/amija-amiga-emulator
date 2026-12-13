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

package io.github.zolfrik.amija.hardware.common;

/**
 * The 48-bit linear congruential generator specified by {@link java.util.Random}, written
 * out so that a seed gives the same sequence on every Java runtime. {@code java.util.Random}
 * fixes the algorithm of {@code next} but a runtime may implement the bounded
 * {@code nextInt} differently; this class implements both exactly as the specification
 * describes them, so its values are those of {@code new java.util.Random(seed)}.
 */
public final class SeededRandom {
    private static final long MULTIPLIER = 0x5DEECE66DL;
    private static final long ADDEND = 0xBL;
    private static final long MASK = (1L << 48) - 1;

    private long seed;

    public SeededRandom(long seed) {
        this.seed = (seed ^ MULTIPLIER) & MASK;
    }

    /** A generator seeded from the clock, for the boot factors the user does not fix. */
    public static SeededRandom unseeded() {
        return new SeededRandom(System.nanoTime() ^ 0x2545F4914F6CDD1DL * System.identityHashCode(new Object()));
    }

    private int next(int bits) {
        seed = (seed * MULTIPLIER + ADDEND) & MASK;
        return (int) (seed >>> (48 - bits));
    }

    /** A value uniformly distributed in {@code [0, bound)}. */
    public int nextInt(int bound) {
        if (bound <= 0) throw new IllegalArgumentException("bound must be positive");
        int r = next(31);
        int m = bound - 1;
        if ((bound & m) == 0) {
            return (int) ((bound * (long) r) >> 31);
        }
        for (int u = r; u - (r = u % bound) + m < 0; u = next(31)) {
            // rejected: the value fell in the incomplete last block
        }
        return r;
    }
}
