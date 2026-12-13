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

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

/** AmigaDOS constants (packet types, error codes, protection bits) and date conversion. */
public final class Dos {

    private Dos() { }

    public static final int DOSTRUE = -1;
    public static final int DOSFALSE = 0;

    // Packet types
    public static final int ACTION_STARTUP = 0;
    public static final int ACTION_DIE = 5;
    public static final int ACTION_CURRENT_VOLUME = 7;
    public static final int ACTION_LOCATE_OBJECT = 8;
    public static final int ACTION_RENAME_DISK = 9;
    public static final int ACTION_FREE_LOCK = 15;
    public static final int ACTION_DELETE_OBJECT = 16;
    public static final int ACTION_RENAME_OBJECT = 17;
    public static final int ACTION_MORE_CACHE = 18;
    public static final int ACTION_COPY_DIR = 19;
    public static final int ACTION_SET_PROTECT = 21;
    public static final int ACTION_CREATE_DIR = 22;
    public static final int ACTION_EXAMINE_OBJECT = 23;
    public static final int ACTION_EXAMINE_NEXT = 24;
    public static final int ACTION_DISK_INFO = 25;
    public static final int ACTION_INFO = 26;
    public static final int ACTION_FLUSH = 27;
    public static final int ACTION_SET_COMMENT = 28;
    public static final int ACTION_PARENT = 29;
    public static final int ACTION_INHIBIT = 31;
    public static final int ACTION_SET_DATE = 34;
    public static final int ACTION_SAME_LOCK = 40;
    public static final int ACTION_READ = 'R';
    public static final int ACTION_WRITE = 'W';
    public static final int ACTION_FINDUPDATE = 1004;
    public static final int ACTION_FINDINPUT = 1005;
    public static final int ACTION_FINDOUTPUT = 1006;
    public static final int ACTION_END = 1007;
    public static final int ACTION_SEEK = 1008;
    public static final int ACTION_SET_FILE_SIZE = 1022;
    public static final int ACTION_WRITE_PROTECT = 1023;
    public static final int ACTION_FH_FROM_LOCK = 1026;
    public static final int ACTION_IS_FILESYSTEM = 1027;
    public static final int ACTION_CHANGE_MODE = 1028;
    public static final int ACTION_COPY_DIR_FH = 1030;
    public static final int ACTION_PARENT_FH = 1031;
    public static final int ACTION_EXAMINE_ALL = 1033;
    public static final int ACTION_EXAMINE_FH = 1034;
    public static final int ACTION_EXAMINE_ALL_END = 1035;

    // Error codes
    public static final int ERROR_NO_FREE_STORE = 103;
    public static final int ERROR_OBJECT_IN_USE = 202;
    public static final int ERROR_OBJECT_EXISTS = 203;
    public static final int ERROR_DIR_NOT_FOUND = 204;
    public static final int ERROR_OBJECT_NOT_FOUND = 205;
    public static final int ERROR_OBJECT_TOO_LARGE = 207;
    public static final int ERROR_ACTION_NOT_KNOWN = 209;
    public static final int ERROR_INVALID_COMPONENT_NAME = 210;
    public static final int ERROR_INVALID_LOCK = 211;
    public static final int ERROR_OBJECT_WRONG_TYPE = 212;
    public static final int ERROR_DISK_WRITE_PROTECTED = 214;
    public static final int ERROR_RENAME_ACROSS_DEVICES = 215;
    public static final int ERROR_DIRECTORY_NOT_EMPTY = 216;
    public static final int ERROR_DEVICE_NOT_MOUNTED = 218;
    public static final int ERROR_SEEK_ERROR = 219;
    public static final int ERROR_DISK_FULL = 221;
    public static final int ERROR_DELETE_PROTECTED = 222;
    public static final int ERROR_WRITE_PROTECTED = 223;
    public static final int ERROR_READ_PROTECTED = 224;
    public static final int ERROR_NO_DISK = 226;
    public static final int ERROR_NO_MORE_ENTRIES = 232;

    // Protection bits (RWED are set to deny)
    public static final int FIBF_DELETE = 1;
    public static final int FIBF_EXECUTE = 2;
    public static final int FIBF_WRITE = 4;
    public static final int FIBF_READ = 8;
    public static final int FIBF_ARCHIVE = 16;

    // Entry types
    public static final int ST_ROOT = 1;
    public static final int ST_USERDIR = 2;
    public static final int ST_FILE = -3;

    public static final int SHARED_LOCK = -2;
    public static final int EXCLUSIVE_LOCK = -1;
    /** ACTION_CHANGE_MODE: what the object is, a lock or a file handle. */
    public static final int CHANGE_LOCK = 0;
    public static final int CHANGE_FH = 1;

    public static final int ID_WRITE_PROTECTED = 80;
    public static final int ID_NO_DISK_PRESENT = -1;
    public static final int ID_VALIDATED = 82;
    public static final int ID_DOS_DISK = 0x444F5300;

    /** Longest name a FileInfoBlock holds. */
    public static final int MAX_NAME = 107;
    /** Longest file note a FileInfoBlock holds. */
    public static final int MAX_COMMENT = 79;

    private static final LocalDate EPOCH = LocalDate.of(1978, 1, 1);

    /** A host time as an AmigaDOS DateStamp (days, minutes, ticks), in the host's zone. */
    public static int[] dateStamp(long millis) {
        LocalDateTime t = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(millis),
                ZoneId.systemDefault());
        long days = ChronoUnit.DAYS.between(EPOCH, t.toLocalDate());
        if (days < 0) return new int[] { 0, 0, 0 };
        int minutes = t.getHour() * 60 + t.getMinute();
        int ticks = t.getSecond() * 50 + t.getNano() / 20_000_000;
        return new int[] { (int) days, minutes, ticks };
    }

    /** An AmigaDOS DateStamp as a host time, in the host's zone. */
    public static long millis(int days, int minutes, int ticks) {
        LocalDateTime t = EPOCH.atStartOfDay().plusDays(days).plusMinutes(minutes)
                .plusNanos(ticks * 20_000_000L);
        return t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    /** Upper case as AmigaDOS compares names: ASCII and the Latin-1 letters. */
    public static char upper(char c) {
        if (c >= 'a' && c <= 'z') return (char) (c - 32);
        if (c >= 0xE0 && c <= 0xFE && c != 0xF7) return (char) (c - 32);
        return c;
    }

    public static boolean sameName(String a, String b) {
        if (a.length() != b.length()) return false;
        for (int i = 0; i < a.length(); i++) {
            if (upper(a.charAt(i)) != upper(b.charAt(i))) return false;
        }
        return true;
    }
}
