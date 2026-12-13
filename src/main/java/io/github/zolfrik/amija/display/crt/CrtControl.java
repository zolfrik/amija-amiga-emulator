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
 * What the F12 popup can do to the CRT output ({@code docs/real-crt-native-plan.md}).
 *
 * <p>Like the MiSTer output, it lives outside the popup and survives its closing; start and
 * stop act at once. It starts only from here, never by itself.
 */
public interface CrtControl {

    /** True while the picture goes to the CRT. */
    boolean isCrtRunning();

    /**
     * Starts the output with the {@code crt.*} values of the configuration.
     *
     * @return {@code null} if it started, otherwise the message to show the user
     */
    String startCrt();

    /** Stops the output; the CRT goes back to its desktop mode. */
    void stopCrt();

    /** Moves the picture on the tube of a running output; ignored otherwise. */
    void setCrtGeometry(int hShift, int vShift);

    /** A readable status line: off, the mode on the tube, or why not. */
    String crtStatus();
}
