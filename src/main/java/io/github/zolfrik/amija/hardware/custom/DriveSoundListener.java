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

package io.github.zolfrik.amija.hardware.custom;

/**
 * Hears the mechanical events of a floppy drive, for a host that plays their sound. The
 * drive calls it on the emulation thread; with none attached it calls nobody.
 */
public interface DriveSoundListener {

    /** The spindle motor turned on or off; {@code hasDisk} tells whether a disk is in. */
    void onMotor(boolean running, boolean hasDisk);

    /** The head moved by one cylinder. */
    void onStep();

    /** A disk was inserted ({@code true}) or ejected ({@code false}). */
    void onDiskChange(boolean inserted);
}
