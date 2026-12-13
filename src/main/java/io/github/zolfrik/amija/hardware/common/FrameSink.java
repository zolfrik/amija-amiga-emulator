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

import io.github.zolfrik.amija.display.FrameInfo;

/**
 * A consumer of the frames {@link VirtualCRT} completes: the window, a network host, an
 * external display. It is the only way a frame leaves the machine, so the machine itself
 * depends on no windowing toolkit.
 */
public interface FrameSink {

    /**
     * Receives a completed frame on the output stage. {@code raw} is the whole raster,
     * {@code rawWidth} pixels per row; it is reused for the next frame once this returns.
     */
    void submitFrame(int[] raw, int rawWidth, FrameInfo info, boolean ntsc);

    /**
     * Called once per frame on the emulation thread, at the frame boundary, for a sink that
     * also carries input towards the machine. Does nothing by default.
     */
    default void applyPendingInput() {
    }

    /**
     * Receives a frame of the graphics board in place of the chipset's: {@code rgb} holds
     * {@code w x h} pixels, $RRGGBB, reused once this returns. Ignored by default.
     */
    default void submitRtgFrame(int[] rgb, int w, int h) {
    }
}
