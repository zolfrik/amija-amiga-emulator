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

package io.github.zolfrik.amija.common;

/**
 * The phase lock that keeps the emulation in step with a display running on its own clock:
 * a proportional-integral controller from a phase error, in frames, to an emulation speed
 * for an {@link ExternalPacer}.
 *
 * <p>A positive error means the frame came late against the display, and the emulation
 * speeds up. The integral learns the steady ratio between the two clocks; it is fed only near
 * the lock, so a transient (a start, a stall) does not wind it up. Not thread-safe: one
 * thread feeds it, and publishes the speed it returns.
 */
public final class PhaseLock {

    /**
     * The controller's constants.
     *
     * @param kp             speed change per frame of error
     * @param ki             integral gain, per frame and frame of error
     * @param speedMin       lowest speed returned
     * @param speedMax       highest speed returned
     * @param integralMax    largest share of the speed the integral may hold, either way
     * @param integrateBelow errors at least this large, in frames, do not feed the integral
     */
    public record Gains(double kp, double ki, double speedMin, double speedMax,
                        double integralMax, double integrateBelow) {
    }

    /**
     * The gains that lock the emulation to a display at its frame rate: a tenth of a frame of
     * error moves the speed by half a percent, and the learnt ratio may reach three percent.
     * Validated on a 15 kHz television through the MiSTer.
     */
    public static final Gains DISPLAY_GAINS = new Gains(0.05, 0.002, 0.95, 1.05, 0.03, 0.3);

    private final Gains gains;
    private double integral;

    public PhaseLock(Gains gains) {
        this.gains = gains;
    }

    /** Takes in one phase error, in frames, and returns the speed to run at. */
    public double update(double errorFrames) {
        if (Math.abs(errorFrames) < gains.integrateBelow()) {
            integral = clamp(integral + gains.ki() * errorFrames, -gains.integralMax(),
                    gains.integralMax());
        }
        return clamp(1 + integral + gains.kp() * errorFrames, gains.speedMin(),
                gains.speedMax());
    }

    /** The speed with no error to correct: the learnt ratio of the clocks alone. */
    public double coast() {
        return clamp(1 + integral, gains.speedMin(), gains.speedMax());
    }

    /** Forgets the learnt ratio. */
    public void reset() {
        integral = 0;
    }

    /** The learnt ratio of the clocks, less one. */
    public double integral() {
        return integral;
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
