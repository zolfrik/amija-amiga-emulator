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

import java.io.Closeable;
import java.io.IOException;
import java.util.List;

/**
 * The content behind a host volume: a folder of the host, or the file system of a CD image.
 *
 * <p>Objects are named by their <i>path</i>: the Amiga names of the components from the
 * volume's root, joined by {@code '/'}, exactly as {@link #list} and {@link #find} return
 * them; the root is the empty string. Name matching is the Amiga's: without regard to case.
 * Failures are {@link FsException}s carrying the AmigaDOS error code.
 */
public interface FsSource extends Closeable {

    /** The volume name the source proposes (the folder's name, the disc's label). */
    String volumeName();

    boolean readOnly();

    /** The object at {@code path}, or {@code null} if there is none. */
    FsEntry stat(String path);

    /** The child of the directory {@code dirPath} named {@code name} (any case), or null. */
    FsEntry find(String dirPath, String name);

    /** The children of the directory {@code dirPath}, in a stable order. */
    List<FsEntry> list(String dirPath) throws FsException;

    /** Opens the file at {@code path}; {@code write} asks for write access too. */
    FsFile open(String path, boolean write) throws FsException;

    /** Creates (or truncates) the file {@code name} in {@code dirPath}. */
    FsEntry createFile(String dirPath, String name) throws FsException;

    FsEntry createDir(String dirPath, String name) throws FsException;

    void delete(String path) throws FsException;

    /** Moves {@code path} into {@code toDir} under {@code toName}. */
    void rename(String path, String toDir, String toName) throws FsException;

    void setProtection(String path, int protection) throws FsException;

    void setComment(String path, String comment) throws FsException;

    void setDate(String path, long millis) throws FsException;

    long totalBytes();

    long freeBytes();

    /** The size of the volume's blocks: what file and volume sizes are counted in. */
    default int blockSize() { return 512; }

    @Override
    default void close() throws IOException { }

    /** An open file. Positions are absolute; the handler keeps the current position. */
    interface FsFile extends Closeable {
        /** Reads up to {@code len} bytes at {@code pos}; fewer at the end of the file. */
        int read(long pos, byte[] b, int off, int len) throws FsException;

        void write(long pos, byte[] b, int off, int len) throws FsException;

        long size() throws FsException;

        void setSize(long size) throws FsException;

        @Override
        void close();
    }

    /** The parent path of {@code path} ("" for a top-level object). */
    static String parentOf(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    /** The last component of {@code path}. */
    static String nameOf(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    static String join(String dir, String name) {
        return dir.isEmpty() ? name : dir + "/" + name;
    }
}
