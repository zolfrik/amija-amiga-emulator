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

import io.github.zolfrik.amija.common.ExternalPacer;
import io.github.zolfrik.amija.common.PhaseLock;

/**
 * Keeps the emulation in step with the CRT's own raster ({@code docs/real-crt-native-plan.md}
 * section 6.2): every frame should reach the screen with the CRT's beam at
 * {@link #TARGET_PHASE} of its field, halfway between two of the system's compositions, so
 * that a frame of the emulation is a field of the tube, none shown twice and none skipped.
 *
 * <p>The presenter calls {@link #presented} once per frame, with the beam's line read right
 * after the frame was handed to the system; the phase error feeds the same {@link PhaseLock}
 * the MiSTer output uses. The beam is read where it is, not estimated: a reading costs a
 * system call, a few microseconds of a field of twenty milliseconds.
 *
 * <p>A change of mode takes the output away from the beam for a while (the system blanks the
 * monitor and the first frames after it are slow), so the pacer lets the wall clock pace the
 * emulation until {@link #SETTLE_FRAMES} frames came through the new mode.
 *
 * <p>It also counts, from the beam, how many fields of the tube passed between two frames:
 * one each is the lock; none means a frame was never seen, more than one that the previous
 * picture stayed on the tube.
 *
 * <h2>Interlace</h2>
 * The window weaves each field onto its own rows, and the card scans the rows of one parity
 * in each field: a field locked at field rate always lands on the right rows, but it may land
 * one field late against its sibling, and then every frame shows its two fields in the wrong
 * order, which combs on motion. So, interlaced, the lock holds modulo a frame: each field
 * should be handed over at {@link #TARGET_PHASE} of the field that comes just before the
 * scan of its rows. That needs to know which field the beam draws. When the beam counts the
 * lines of the whole frame (its line goes past a field), the half it is in says so, and
 * {@link #TOP_FIELD_FIRST} which rows that half scans. When it counts per field there is no
 * way to tell: the lock holds at field rate, and {@link #parityKnown()} says so.
 */
public final class CrtPacer implements ExternalPacer {

    /** Where in the field, from the top of the picture, a frame should be handed over. */
    static final double TARGET_PHASE = 0.5;
    /** Frames through a new mode before the lock takes over. */
    static final int SETTLE_FRAMES = 5;
    /**
     * Whether the first half of an interlaced frame, as the beam counts it, scans the
     * picture's even rows, where the even field of the emulation goes.
     */
    static final boolean TOP_FIELD_FIRST = true;
    /** A beam line this far past a field's lines means the beam counts whole frames. */
    private static final double FRAME_COUNT_ABOVE = 1.02;
    /** A frame later than this after the previous one: the lock starts again from coasting. */
    private static final double GAP_FIELDS = 8;

    private final PhaseLock lock = new PhaseLock(PhaseLock.DISPLAY_GAINS);
    private volatile double speed = DETACHED;
    private volatile double phaseErrorFrames;

    // The mode on the tube: field period and lines of the beam per field.
    private double fieldNs;
    private double fieldLines;
    private volatile boolean interlaced;
    /** Interlaced, and the beam was seen counting the lines of the whole frame. */
    private volatile boolean frameCounted;
    private int settle;
    private boolean havePrevious;
    private long previousNs;
    private double previousPhase;

    // Statistics, readable from any thread.
    private volatile long frames;
    private volatile long fields;
    private volatile long skipped;
    private volatile long repeated;
    private volatile long wrongField;

    /**
     * A new mode is on the tube: {@code signal} is what the card sends, {@code mode} the mode
     * built for it. Until {@link #SETTLE_FRAMES} frames came through, the wall clock paces.
     */
    public void modeChanged(CrtDisplays.Signal signal, CrtModeline mode) {
        Field f = field(signal, mode);
        fieldNs = 1e9 / f.rateHz();
        fieldLines = f.lines();
        interlaced = mode.interlaced();
        frameCounted = false;
        settle = SETTLE_FRAMES;
        havePrevious = false;
        speed = DETACHED;
    }

    /** No mode, or no beam: the wall clock paces. */
    public void detach() {
        fieldNs = 0;
        havePrevious = false;
        speed = DETACHED;
    }

    /**
     * A frame was handed to the system at {@code nowNs}, with the beam on {@code beamLine}
     * ({@code -1} when it could not be read). {@code evenField}: the frame is the field of the
     * even rows; it counts only in an interlaced mode.
     */
    public void presented(long nowNs, int beamLine, boolean evenField) {
        if (fieldNs <= 0) {
            return;
        }
        if (beamLine < 0) {
            detach();
            return;
        }
        double pos = beamLine / fieldLines;
        if (interlaced && pos >= FRAME_COUNT_ABOVE) {
            frameCounted = true;
        }
        double phase = pos - Math.floor(pos);
        if (havePrevious) {
            double elapsed = (nowNs - previousNs) / fieldNs;
            long crossed = Math.round(elapsed - (phase - previousPhase));
            frames++;
            fields += crossed;
            if (crossed == 0) {
                skipped++;
            } else if (crossed > 1) {
                repeated += crossed - 1;
            }
            if (elapsed > GAP_FIELDS) {
                settle = Math.max(settle, 1);
            }
        }
        havePrevious = true;
        previousNs = nowNs;
        previousPhase = phase;
        if (settle > 0) {
            settle--;
            speed = settle == 0 ? lock.coast() : DETACHED;
            return;
        }
        double e;
        if (interlaced && frameCounted) {
            // Position in the frame, in fields: 0 to 2, the first half scanning the top rows
            // when TOP_FIELD_FIRST. A field goes in during the field before its own scan.
            double x = pos - 2 * Math.floor(pos / 2);
            boolean top = evenField == TOP_FIELD_FIRST;
            e = wrapFrame(x - (top ? 1 : 0) - TARGET_PHASE);
            if (Math.abs(e) >= 0.5) {
                wrongField++;
            }
        } else {
            e = wrap(phase - TARGET_PHASE);
        }
        phaseErrorFrames = e;
        speed = lock.update(e);
    }

    /** An error in fields folded into [-1/2, 1/2): the lock holds modulo a field. */
    static double wrap(double e) {
        return e - Math.floor(e + 0.5);
    }

    /** An error in fields folded into [-1, 1): the lock holds modulo a frame of two fields. */
    static double wrapFrame(double e) {
        return e - 2 * Math.floor((e + 1) / 2);
    }

    /** Field rate and lines of the beam per field, as the emulation's frames see them. */
    record Field(double rateHz, double lines) {
    }

    /**
     * The field of the tube from what the system reports. Each frame of the emulation is a
     * field; an interlaced signal may be reported per frame, at half the field rate and with
     * the lines of both fields, and is then halved back to a field.
     */
    static Field field(CrtDisplays.Signal signal, CrtModeline mode) {
        double rate = signal == null || signal.fieldRateHz() <= 0 ? mode.fieldRateHz()
                : signal.fieldRateHz();
        double lines = signal == null || signal.totalHeight() <= 0 ? mode.vTotal()
                : signal.totalHeight();
        if (mode.interlaced()) {
            if (Math.abs(rate * 2 - mode.fieldRateHz()) < Math.abs(rate - mode.fieldRateHz())) {
                rate *= 2;
            }
            if (lines > mode.vTotal() + 1) {
                lines /= 2;
            }
        }
        return new Field(rate, lines);
    }

    @Override
    public double speed() {
        return speed;
    }

    /** Last phase error, in fields: positive when the frame reached the screen late. */
    public double phaseErrorFrames() {
        return phaseErrorFrames;
    }

    /** Frames counted against the tube. */
    public long frames() {
        return frames;
    }

    /** Fields of the tube that passed while those frames came. */
    public long fields() {
        return fields;
    }

    /** Frames handed over in the same field as the previous one: never seen. */
    public long skipped() {
        return skipped;
    }

    /** Fields that showed the previous picture again. */
    public long repeated() {
        return repeated;
    }

    /**
     * Interlaced: whether the beam says which field it draws, so that fields are locked in
     * their order. False while progressive.
     */
    public boolean parityKnown() {
        return interlaced && frameCounted;
    }

    /** Whether the mode on the tube is interlaced. */
    public boolean interlaced() {
        return interlaced;
    }

    /** Interlaced fields handed over for the scan of the other field's rows. */
    public long wrongField() {
        return wrongField;
    }
}
