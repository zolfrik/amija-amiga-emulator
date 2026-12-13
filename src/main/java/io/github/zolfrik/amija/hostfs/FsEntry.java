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

package io.github.zolfrik.amija.hostfs;

/**
 * One object of an {@link FsSource}, as AmigaDOS describes it.
 *
 * @param name       the Amiga name (ISO-8859-1, at most 107 characters)
 * @param path       the object's path in its source
 * @param directory  a directory rather than a file
 * @param size       the size in bytes (0 for a directory)
 * @param protection the AmigaDOS protection bits; the low four (RWED) are set to deny
 * @param comment    the file note, empty when there is none
 * @param millis     the modification time, milliseconds since the epoch
 */
public record FsEntry(String name, String path, boolean directory, long size, int protection,
                      String comment, long millis) {
}
