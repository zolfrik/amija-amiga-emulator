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

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * A folder of the host as an AmigaDOS volume.
 *
 * <p><b>Names.</b> An Amiga name is ISO-8859-1; the characters a host may refuse in a file
 * name ({@code \ * ? " < > |}, control characters, and a trailing dot or space) are stored as
 * {@code %XX}. A host name whose decoded form is not ISO-8859-1 is shown with {@code '?'} in
 * place of the characters that are not.
 *
 * <p><b>Metadata.</b> What a host file cannot carry -- protection bits other than the
 * default {@code ----rwed}, and the file note -- lives in a text file next to it, named after
 * it plus {@code .uaem}: {@code hsparwed YYYY-MM-DD HH:MM:SS.cc note}. The file exists only
 * while there is something to record; listings never show it. A host file the host refuses
 * to write shows as protected against writing and deleting.
 */
public final class HostFolderSource implements FsSource {

    private static final String META_SUFFIX = ".uaem";
    private static final DateTimeFormatter META_DATE =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final Path root;
    private final boolean readOnly;
    private final String volumeName;

    public HostFolderSource(Path root, boolean readOnly, String volumeName) {
        this.root = root.toAbsolutePath().normalize();
        this.readOnly = readOnly;
        String name = volumeName;
        if (name == null || name.isBlank()) {
            Path fn = this.root.getFileName();
            name = fn != null ? fn.toString() : "Host";
        }
        this.volumeName = name;
    }

    public Path root() {
        return root;
    }

    @Override public String volumeName() { return volumeName; }

    @Override public boolean readOnly() { return readOnly; }

    // ------------------------------------------------------------------------------------
    // Names
    // ------------------------------------------------------------------------------------

    private static boolean mustEscape(char c, boolean last) {
        if (c < 32 || c == 127) return true;
        if ("\\*?\"<>|:".indexOf(c) >= 0) return true;
        return last && (c == '.' || c == ' ');
    }

    /**
     * The names Windows keeps for its devices, whatever the case and the extension: a file
     * so called would open the device instead.
     */
    private static final java.util.regex.Pattern DEVICE_NAME = java.util.regex.Pattern.compile(
            "(CON|PRN|AUX|NUL|CONIN\\$|CONOUT\\$|(COM|LPT)[0-9\u00B9\u00B2\u00B3]) *([.:].*)?",
            java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.DOTALL);

    private static boolean isDeviceName(String name) {
        return DEVICE_NAME.matcher(name).matches();
    }

    /** The host file name for an Amiga name; a device name has its first letter escaped. */
    static String toHost(String amiga) {
        StringBuilder sb = new StringBuilder(amiga.length() + 4);
        boolean device = isDeviceName(amiga);
        for (int i = 0; i < amiga.length(); i++) {
            char c = amiga.charAt(i);
            if ((device && i == 0) || mustEscape(c, i == amiga.length() - 1)) {
                sb.append('%').append(String.format("%02X", (int) c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** The Amiga name for a host file name. */
    static String toAmiga(String host) {
        if (host.length() > 3 && host.charAt(0) == '%') {
            int v = hex(host.charAt(1), host.charAt(2));
            if (v > 0) {
                String name = (char) v + unescape(host.substring(3));
                if (isDeviceName(name)) return name;
            }
        }
        return unescape(host);
    }

    private static String unescape(String host) {
        StringBuilder sb = new StringBuilder(host.length());
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c == '%' && i + 2 < host.length()) {
                int v = hex(host.charAt(i + 1), host.charAt(i + 2));
                if (v >= 0 && mustEscape((char) v, i + 3 == host.length())) {
                    sb.append((char) v);
                    i += 2;
                    continue;
                }
            }
            sb.append(c <= 0xFF ? c : '?');
        }
        return sb.toString();
    }

    private static int hex(char a, char b) {
        int h = Character.digit(a, 16);
        int l = Character.digit(b, 16);
        return h < 0 || l < 0 ? -1 : h * 16 + l;
    }

    private static boolean isMeta(String hostName) {
        return hostName.length() > META_SUFFIX.length()
                && hostName.regionMatches(true, hostName.length() - META_SUFFIX.length(),
                        META_SUFFIX, 0, META_SUFFIX.length());
    }

    /** The host path of {@code path}, or {@code null} if some component does not exist. */
    private Path resolve(String path) {
        Path p = root;
        if (path.isEmpty()) return p;
        for (String comp : path.split("/")) {
            Path next = child(p, comp);
            if (next == null) return null;
            p = next;
        }
        return p;
    }

    /** The host entry of {@code dir} whose Amiga name matches {@code name}, any case. */
    private Path child(Path dir, String name) {
        String host = toHost(name);
        if (host.isEmpty() || host.equals(".") || host.equals("..")) return null;
        Path direct = dir.resolve(host);
        if (Files.exists(direct, LinkOption.NOFOLLOW_LINKS)) {
            if (isMeta(host)) return null;
            try {
                // On a host that ignores case this yields the stored spelling.
                Path real = direct.toRealPath(LinkOption.NOFOLLOW_LINKS);
                if (real.getParent() != null
                        && real.getParent().equals(dir.toRealPath(LinkOption.NOFOLLOW_LINKS))) {
                    return dir.resolve(real.getFileName().toString());
                }
            } catch (IOException e) {
                // fall through to the scan
            }
            return direct;
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) {
                String hn = p.getFileName().toString();
                if (!isMeta(hn) && Dos.sameName(toAmiga(hn), name)) return p;
            }
        } catch (IOException e) {
            return null;
        }
        return null;
    }

    private String pathOf(Path host) {
        Path rel = root.relativize(host);
        if (rel.toString().isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Path comp : rel) {
            if (sb.length() > 0) sb.append('/');
            sb.append(toAmiga(comp.toString()));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------------------------
    // Metadata
    // ------------------------------------------------------------------------------------

    private record Meta(int protection, String comment) { }

    private static Path metaFile(Path host) {
        return host.resolveSibling(host.getFileName().toString() + META_SUFFIX);
    }

    private static Meta readMeta(Path host) {
        Path mf = metaFile(host);
        if (!Files.isRegularFile(mf)) return null;
        try {
            String line = new String(Files.readAllBytes(mf), StandardCharsets.ISO_8859_1);
            int nl = line.indexOf('\n');
            if (nl >= 0) line = line.substring(0, nl);
            line = line.replace("\r", "");
            if (line.length() < 8) return null;
            int prot = 0;
            String bits = line.substring(0, 8);
            for (int i = 0; i < 8; i++) {
                int bit = 7 - i;
                boolean letter = bits.charAt(i) != '-';
                if (bit >= 4 ? letter : !letter) prot |= 1 << bit;
            }
            String comment = "";
            // "hsparwed YYYY-MM-DD HH:MM:SS.cc comment"
            if (line.length() > 32) comment = line.substring(32);
            return new Meta(prot, comment);
        } catch (IOException e) {
            return null;
        }
    }

    private void writeMeta(Path host, int protection, String comment, long millis)
            throws FsException {
        Path mf = metaFile(host);
        try {
            if ((protection & 0xFF) == 0 && comment.isEmpty()) {
                Files.deleteIfExists(mf);
                return;
            }
            StringBuilder sb = new StringBuilder();
            String letters = "hsparwed";
            for (int i = 0; i < 8; i++) {
                int bit = 7 - i;
                boolean set = (protection & (1 << bit)) != 0;
                sb.append((bit >= 4 ? set : !set) ? letters.charAt(i) : '-');
            }
            LocalDateTime t = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(millis),
                    ZoneId.systemDefault());
            sb.append(' ').append(t.format(META_DATE))
              .append(String.format(".%02d", t.getNano() / 10_000_000))
              .append(' ').append(comment).append('\n');
            Files.write(mf, sb.toString().getBytes(StandardCharsets.ISO_8859_1));
        } catch (IOException e) {
            throw new FsException(Dos.ERROR_WRITE_PROTECTED);
        }
    }

    // ------------------------------------------------------------------------------------
    // Queries
    // ------------------------------------------------------------------------------------

    private FsEntry entry(Path host, String path) {
        try {
            BasicFileAttributes a = Files.readAttributes(host, BasicFileAttributes.class);
            boolean dir = a.isDirectory();
            Meta m = path.isEmpty() ? null : readMeta(host);
            int prot = m != null ? m.protection : 0;
            if (!dir && !Files.isWritable(host)) prot |= Dos.FIBF_WRITE | Dos.FIBF_DELETE;
            String name = path.isEmpty() ? volumeName : FsSource.nameOf(path);
            return new FsEntry(name, path, dir, dir ? 0 : a.size(), prot,
                    m != null ? m.comment : "", a.lastModifiedTime().toMillis());
        } catch (IOException e) {
            return null;
        }
    }

    @Override
    public FsEntry stat(String path) {
        Path host = resolve(path);
        return host == null ? null : entry(host, path.isEmpty() ? "" : pathOf(host));
    }

    @Override
    public FsEntry find(String dirPath, String name) {
        Path dir = resolve(dirPath);
        if (dir == null) return null;
        Path host = child(dir, name);
        return host == null ? null : entry(host, FsSource.join(dirPath, toAmiga(host.getFileName().toString())));
    }

    @Override
    public List<FsEntry> list(String dirPath) throws FsException {
        Path dir = resolve(dirPath);
        if (dir == null) throw new FsException(Dos.ERROR_OBJECT_NOT_FOUND);
        if (!Files.isDirectory(dir)) throw new FsException(Dos.ERROR_OBJECT_WRONG_TYPE);
        List<Path> hosts = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) {
                if (!isMeta(p.getFileName().toString())) hosts.add(p);
            }
        } catch (IOException e) {
            throw new FsException(Dos.ERROR_OBJECT_NOT_FOUND);
        }
        hosts.sort(Comparator.comparing(p -> p.getFileName().toString()));
        List<FsEntry> out = new ArrayList<>(hosts.size());
        for (Path p : hosts) {
            FsEntry e = entry(p, FsSource.join(dirPath, toAmiga(p.getFileName().toString())));
            if (e != null) out.add(e);
        }
        return out;
    }

    // ------------------------------------------------------------------------------------
    // Changes
    // ------------------------------------------------------------------------------------

    private void checkWritable() throws FsException {
        if (readOnly) throw new FsException(Dos.ERROR_DISK_WRITE_PROTECTED);
    }

    private Path existing(String path) throws FsException {
        Path host = resolve(path);
        if (host == null) throw new FsException(Dos.ERROR_OBJECT_NOT_FOUND);
        return host;
    }

    @Override
    public FsFile open(String path, boolean write) throws FsException {
        Path host = existing(path);
        if (Files.isDirectory(host)) throw new FsException(Dos.ERROR_OBJECT_WRONG_TYPE);
        if (write) checkWritable();
        try {
            FileChannel ch = write
                    ? FileChannel.open(host, StandardOpenOption.READ, StandardOpenOption.WRITE)
                    : FileChannel.open(host, StandardOpenOption.READ);
            return new ChannelFile(ch);
        } catch (IOException e) {
            throw new FsException(write ? Dos.ERROR_WRITE_PROTECTED : Dos.ERROR_READ_PROTECTED);
        }
    }

    @Override
    public FsEntry createFile(String dirPath, String name) throws FsException {
        checkWritable();
        Path dir = existing(dirPath);
        Path host = child(dir, name);
        if (host != null && Files.isDirectory(host)) throw new FsException(Dos.ERROR_OBJECT_WRONG_TYPE);
        if (host == null) host = dir.resolve(toHost(name));
        try {
            Files.newByteChannel(host, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING).close();
        } catch (IOException e) {
            throw new FsException(Dos.ERROR_WRITE_PROTECTED);
        }
        return entry(host, FsSource.join(dirPath, toAmiga(host.getFileName().toString())));
    }

    @Override
    public FsEntry createDir(String dirPath, String name) throws FsException {
        checkWritable();
        Path dir = existing(dirPath);
        if (child(dir, name) != null) throw new FsException(Dos.ERROR_OBJECT_EXISTS);
        Path host = dir.resolve(toHost(name));
        try {
            Files.createDirectory(host);
        } catch (IOException e) {
            throw new FsException(Dos.ERROR_WRITE_PROTECTED);
        }
        return entry(host, FsSource.join(dirPath, name));
    }

    @Override
    public void delete(String path) throws FsException {
        checkWritable();
        if (path.isEmpty()) throw new FsException(Dos.ERROR_OBJECT_WRONG_TYPE);
        Path host = existing(path);
        Meta m = readMeta(host);
        if (m != null && (m.protection & Dos.FIBF_DELETE) != 0) {
            throw new FsException(Dos.ERROR_DELETE_PROTECTED);
        }
        try {
            if (Files.isDirectory(host)) {
                try (DirectoryStream<Path> ds = Files.newDirectoryStream(host)) {
                    List<Path> metas = new ArrayList<>();
                    for (Path p : ds) {
                        if (!isMeta(p.getFileName().toString())) {
                            throw new FsException(Dos.ERROR_DIRECTORY_NOT_EMPTY);
                        }
                        metas.add(p);
                    }
                    for (Path p : metas) Files.deleteIfExists(p);
                }
            }
            Files.delete(host);
            Files.deleteIfExists(metaFile(host));
        } catch (NoSuchFileException e) {
            throw new FsException(Dos.ERROR_OBJECT_NOT_FOUND);
        } catch (IOException e) {
            throw new FsException(Dos.ERROR_OBJECT_IN_USE);
        }
    }

    @Override
    public void rename(String path, String toDir, String toName) throws FsException {
        checkWritable();
        if (path.isEmpty()) throw new FsException(Dos.ERROR_OBJECT_WRONG_TYPE);
        Path host = existing(path);
        Path dir = existing(toDir);
        if (!Files.isDirectory(dir)) throw new FsException(Dos.ERROR_OBJECT_WRONG_TYPE);
        Path clash = child(dir, toName);
        Path target = dir.resolve(toHost(toName));
        boolean sameObject = clash != null && sameFile(clash, host);
        if (clash != null && !sameObject) throw new FsException(Dos.ERROR_OBJECT_EXISTS);
        // A directory cannot move into itself.
        if (Files.isDirectory(host) && dir.toAbsolutePath().startsWith(host.toAbsolutePath())) {
            throw new FsException(Dos.ERROR_OBJECT_IN_USE);
        }
        try {
            Path meta = metaFile(host);
            if (sameObject && !clash.getFileName().toString().equals(target.getFileName().toString())) {
                // Only the case changes: go through a temporary name, which every host takes.
                Path tmp = dir.resolve(target.getFileName().toString() + ".amija-rename");
                Files.move(host, tmp);
                Files.move(tmp, target);
            } else if (!sameObject) {
                Files.move(host, target);
            }
            if (Files.exists(meta)) Files.move(meta, metaFile(target));
        } catch (IOException e) {
            throw new FsException(Dos.ERROR_OBJECT_IN_USE);
        }
    }

    private static boolean sameFile(Path a, Path b) {
        try {
            return Files.isSameFile(a, b);
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public void setProtection(String path, int protection) throws FsException {
        checkWritable();
        if (path.isEmpty()) return;
        Path host = existing(path);
        Meta m = readMeta(host);
        writeMeta(host, protection, m != null ? m.comment : "", mtime(host));
    }

    @Override
    public void setComment(String path, String comment) throws FsException {
        checkWritable();
        if (path.isEmpty()) return;
        Path host = existing(path);
        Meta m = readMeta(host);
        writeMeta(host, m != null ? m.protection : 0, comment, mtime(host));
    }

    @Override
    public void setDate(String path, long millis) throws FsException {
        checkWritable();
        Path host = existing(path);
        try {
            Files.setLastModifiedTime(host, FileTime.fromMillis(millis));
        } catch (IOException e) {
            throw new FsException(Dos.ERROR_WRITE_PROTECTED);
        }
        Meta m = readMeta(host);
        if (m != null) writeMeta(host, m.protection, m.comment, millis);
    }

    private static long mtime(Path host) {
        try {
            return Files.getLastModifiedTime(host).toMillis();
        } catch (IOException e) {
            return System.currentTimeMillis();
        }
    }

    @Override
    public long totalBytes() {
        try {
            FileStore fs = Files.getFileStore(root);
            return fs.getTotalSpace();
        } catch (IOException e) {
            return 0;
        }
    }

    @Override
    public long freeBytes() {
        if (readOnly) return 0;
        try {
            FileStore fs = Files.getFileStore(root);
            return fs.getUsableSpace();
        } catch (IOException e) {
            return 0;
        }
    }

    /** A host file opened through a channel. */
    private static final class ChannelFile implements FsFile {
        private final FileChannel ch;

        ChannelFile(FileChannel ch) {
            this.ch = ch;
        }

        @Override
        public int read(long pos, byte[] b, int off, int len) throws FsException {
            try {
                int total = 0;
                ByteBuffer buf = ByteBuffer.wrap(b, off, len);
                while (buf.hasRemaining()) {
                    int n = ch.read(buf, pos + total);
                    if (n < 0) break;
                    total += n;
                }
                return total;
            } catch (IOException e) {
                throw new FsException(Dos.ERROR_READ_PROTECTED);
            }
        }

        @Override
        public void write(long pos, byte[] b, int off, int len) throws FsException {
            try {
                ByteBuffer buf = ByteBuffer.wrap(b, off, len);
                long p = pos;
                while (buf.hasRemaining()) p += ch.write(buf, p);
            } catch (IOException e) {
                throw new FsException(Dos.ERROR_DISK_FULL);
            }
        }

        @Override
        public long size() throws FsException {
            try {
                return ch.size();
            } catch (IOException e) {
                throw new FsException(Dos.ERROR_SEEK_ERROR);
            }
        }

        @Override
        public void setSize(long size) throws FsException {
            try {
                long cur = ch.size();
                if (size < cur) {
                    ch.truncate(size);
                } else if (size > cur) {
                    ch.write(ByteBuffer.wrap(new byte[1]), size - 1);
                }
            } catch (IOException e) {
                throw new FsException(Dos.ERROR_DISK_FULL);
            }
        }

        @Override
        public void close() {
            try {
                ch.close();
            } catch (IOException e) {
                // nothing to recover
            }
        }
    }
}
