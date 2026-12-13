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
 * Big-endian access to the Amiga's RAM for the host-side filesystem: every structure the
 * handler reads or fills (packets, locks, file info blocks, the DOS list) goes through it.
 */
public interface GuestMemory {

    int readByte(int addr);

    void writeByte(int addr, int value);

    /** Copies {@code len} bytes from {@code src[off..]} to the Amiga RAM at {@code addr}. */
    default void writeBlock(int addr, byte[] src, int off, int len) {
        for (int i = 0; i < len; i++) writeByte(addr + i, src[off + i] & 0xFF);
    }

    /** Copies {@code len} bytes from the Amiga RAM at {@code addr} to {@code dst[off..]}. */
    default void readBlock(int addr, byte[] dst, int off, int len) {
        for (int i = 0; i < len; i++) dst[off + i] = (byte) readByte(addr + i);
    }

    default int readWord(int addr) {
        return (readByte(addr) << 8) | readByte(addr + 1);
    }

    default int readLong(int addr) {
        return (readByte(addr) << 24) | (readByte(addr + 1) << 16)
                | (readByte(addr + 2) << 8) | readByte(addr + 3);
    }

    default void writeWord(int addr, int v) {
        writeByte(addr, (v >>> 8) & 0xFF);
        writeByte(addr + 1, v & 0xFF);
    }

    default void writeLong(int addr, int v) {
        writeByte(addr, (v >>> 24) & 0xFF);
        writeByte(addr + 1, (v >>> 16) & 0xFF);
        writeByte(addr + 2, (v >>> 8) & 0xFF);
        writeByte(addr + 3, v & 0xFF);
    }

    /** A BCPL string (length byte, then the characters) at {@code addr}, ISO-8859-1. */
    default String readBstr(int addr) {
        if (addr == 0) return "";
        int len = readByte(addr);
        byte[] b = new byte[len];
        readBlock(addr + 1, b, 0, len);
        return new String(b, java.nio.charset.StandardCharsets.ISO_8859_1);
    }

    /** A zero-terminated string at {@code addr}, at most {@code max} characters. */
    default String readCstr(int addr, int max) {
        if (addr == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < max; i++) {
            int c = readByte(addr + i);
            if (c == 0) break;
            sb.append((char) c);
        }
        return sb.toString();
    }

    /** Writes a BCPL string of at most {@code max} characters (plus the length byte). */
    default void writeBstr(int addr, String s, int max) {
        byte[] b = s.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        int len = Math.min(b.length, max);
        writeByte(addr, len);
        writeBlock(addr + 1, b, 0, len);
    }

    /** Writes a zero-terminated string. */
    default void writeCstr(int addr, String s) {
        byte[] b = s.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        writeBlock(addr, b, 0, b.length);
        writeByte(addr + b.length, 0);
    }
}
