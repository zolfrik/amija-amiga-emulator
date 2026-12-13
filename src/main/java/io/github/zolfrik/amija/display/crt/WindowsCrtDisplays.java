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

import java.util.List;

/**
 * The CRT output on Windows: outputs, modes and switches through {@link WindowsDisplays},
 * signal and beam through {@link WindowsSignal}. The Amiga modes are installed once for the
 * monitor ({@link WindowsCrtInstall}) and read by the driver when it starts.
 */
final class WindowsCrtDisplays implements CrtDisplays {

    @Override
    public boolean available() {
        return WindowsDisplays.available();
    }

    @Override
    public boolean installsModes() {
        return true;
    }

    @Override
    public List<Output> outputs() {
        return WindowsDisplays.outputs();
    }

    @Override
    public Output outputOf(String instance) {
        return WindowsDisplays.outputOf(instance);
    }

    @Override
    public List<Mode> modes(String deviceName) {
        return WindowsDisplays.modes(deviceName);
    }

    @Override
    public int setMode(String deviceName, Mode mode) {
        return WindowsDisplays.setMode(deviceName, mode);
    }

    @Override
    public int restore(String deviceName) {
        return WindowsDisplays.restore(deviceName);
    }

    @Override
    public Signal signal(String deviceName) {
        return WindowsSignal.signal(deviceName);
    }

    @Override
    public Beam openBeam(String deviceName) {
        return WindowsSignal.openBeam(deviceName);
    }
}
