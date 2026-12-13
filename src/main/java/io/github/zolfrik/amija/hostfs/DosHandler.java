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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The filesystem handler of one host volume: it serves the DOS packets the Amiga sends to
 * the volume's handler process.
 *
 * <p>A packet is served synchronously and ends with a {@link Reply}. The memory the handler
 * gives the Amiga -- the volume node and the locks -- comes from a pool the handler process
 * allocates once at its start; a {@link Call} asks the 68k side for a library call whose
 * result goes to the call's continuation, for the rare work that needs the operating system.
 *
 * <p>The handler's state -- its pool, locks and open files -- is written by
 * {@link #writeState} and rebuilt by {@link #readState}: a savestate or a rewind brings it
 * back with the machine. A file is reopened by path when it is next used.
 *
 * <p>Objects are held by path (see {@link FsSource}): a lock is a path, a file handle a path
 * and a position. A lock's {@code fl_Key} is a number of the handler's; {@code ExNext}
 * walks the listing taken by the {@code Examine} of the same lock.
 *
 * <p>A <em>removable</em> volume (a CD drive) may be empty and may change its medium while
 * the machine runs. Its handler installs an interrupt server on the PORTS chain and a
 * signal; the bridge raises its interrupt when the medium changed, the server signals the
 * handler process and the handler runs a media event ({@link #mediaEvent}): the old volume
 * node leaves the DOS list (or stays there, without a task, while locks on it are held), the
 * new one is linked, and input.device receives a disk-removed and a disk-inserted event, as
 * a floppy drive gives them. Locks and files of a previous medium answer
 * {@code ERROR_DEVICE_NOT_MOUNTED}.
 *
 * <p>Work that takes several library calls (the startup of a removable volume, a media
 * event) is a sequence of {@link Call}s; where the sequence stands is a field, saved with the
 * rest of the state, and {@link #resume} goes on from there.
 */
public final class DosHandler {

    /** What the 68k side does next. */
    public sealed interface Step permits Reply, Call, Done { }

    /** Reply the packet with these results. */
    public record Reply(int res1, int res2) implements Step { }

    /**
     * Call a library function (registers d0, d1, a0, a1); its result in d0 goes to
     * {@link #resume}.
     */
    public record Call(int library, int lvo, int d0, int d1, int a0, int a1) implements Step { }

    /** Nothing to reply: the media event is over. */
    public record Done() implements Step { }

    public static final int LIB_EXEC = 0;
    public static final int LIB_DOS = 1;

    private static final int LOCK_SIZE = 20;
    private static final int VOLUME_NODE_SIZE = 44;
    private static final int VOLUME_NAME_MAX = 30;
    /** Size of the pool the handler process allocates (see the bridge ROM). */
    public static final int POOL_SIZE = 16384;

    // The pool's header, then the lock slots. Two volume nodes, so that a new medium can be
    // linked while the node of the previous one stays for the locks still held on it; the
    // rest serves the removable volumes' interrupt and input events.
    private static final int NODE_A = 0;
    private static final int NODE_B = 80;
    private static final int INTERRUPT = 160;   // struct Interrupt, 22 bytes
    private static final int IRQ_DATA = 184;    // the server's is_Data: task, signal mask
    private static final int IO_PORT = 192;     // struct MsgPort, 34 bytes
    private static final int IO_REQUEST = 232;  // struct IOStdReq, 48 bytes
    private static final int INPUT_EVENT = 280; // struct InputEvent, 22 bytes
    private static final int DEVICE_NAME = 304; // "input.device"
    private static final int POOL_HEADER = 512;

    private static final int LVO_ALLOCSIGNAL = -330;
    private static final int LVO_ADDINTSERVER = -168;
    private static final int LVO_OPENDEVICE = -444;
    private static final int LVO_DOIO = -456;
    private static final int INTB_PORTS = 3;
    private static final int NT_INTERRUPT = 2;
    private static final int NT_MESSAGE = 5;
    private static final int NT_MSGPORT = 4;
    private static final int IND_WRITEEVENT = 11;
    private static final int IECLASS_DISKREMOVED = 0x0F;
    private static final int IECLASS_DISKINSERTED = 0x10;
    private static final int PR_MSGPORT = 92;

    // Where a sequence of calls stands (see the class comment).
    private static final int STAGE_NONE = 0;
    private static final int STAGE_START_SIGNAL = 1;
    private static final int STAGE_START_IOSIGNAL = 2;
    private static final int STAGE_START_SERVER = 3;
    private static final int STAGE_EVENT_OPEN = 4;
    private static final int STAGE_EVENT_REMOVED = 5;
    private static final int STAGE_EVENT_INSERTED = 6;
    private static final int SLOTS = (POOL_SIZE - POOL_HEADER) / LOCK_SIZE;
    private static final int BLOCK_SIZE = 512;
    private static final int IO_CHUNK = 64 * 1024;

    private FsSource source;
    private final GuestMemory mem;
    private final int unit;
    private final boolean removable;

    private int port;
    private int volumeNode;
    private int dosBase;
    private int pool;
    private String volumeName;
    private final java.util.BitSet usedSlots = new java.util.BitSet(SLOTS);

    /** The medium the volume node stands for: its path (removable volumes; null = none). */
    private String sourcePath;
    /** Counts the media: a lock or file of an older one is stale. */
    private int generation;
    /** The node of a previous medium still linked for its locks, or 0. */
    private int lingeringNode;
    /** The signal the interrupt server sends (removable volumes), 0 before it is set up. */
    private int changeMask;
    /** True once the interrupt server is on the PORTS chain. */
    private boolean serverInstalled;
    /** True once input.device is open. */
    private boolean inputOpen;
    /** True when the server has signalled a media event the handler has not started. */
    private boolean signalled;
    private int stage = STAGE_NONE;
    /** The medium of the running media event. */
    private transient FsSource eventSource;
    private String eventPath;

    private record Lock(String path, int access, int generation) { }

    private static final class OpenFile {
        int generation;
        final String path;
        /** Null until first used (after a state is restored). */
        FsSource.FsFile file;
        long pos;
        /** The volume takes writes. */
        final boolean writable;
        /** The host file is open for writing. */
        boolean upgraded;
        /** Opened as a new file or from an exclusive lock: nobody else may use the object. */
        boolean exclusive;

        OpenFile(String path, FsSource.FsFile file, boolean writable, boolean exclusive) {
            this.path = path;
            this.file = file;
            this.writable = writable;
            this.exclusive = exclusive;
        }
    }

    private final Map<Integer, Lock> locks = new HashMap<>();
    private final Map<Integer, OpenFile> files = new HashMap<>();
    private final Map<Integer, List<FsEntry>> listings = new HashMap<>();
    private int nextKey = 1;
    private int nextFile = 1;
    private byte[] ioBuffer;

    public DosHandler(FsSource source, GuestMemory mem, int unit) {
        this(source, null, mem, unit, false);
    }

    /**
     * A handler; {@code removable} for a drive whose medium may be absent ({@code source}
     * null) or change, {@code path} naming the medium in that case.
     */
    public DosHandler(FsSource source, String path, GuestMemory mem, int unit, boolean removable) {
        this.source = source;
        this.sourcePath = path;
        this.mem = mem;
        this.unit = unit;
        this.removable = removable;
        this.volumeName = source != null ? source.volumeName() : "";
    }

    /** The medium the Amiga side has mounted, or null. */
    public FsSource source() { return source; }

    /** The path of {@link #source()} on a removable volume. */
    public String sourcePath() { return sourcePath; }

    /** Puts back the medium of a restored state (see {@link #readState}). */
    public void attachSource(FsSource s) {
        this.source = s;
    }

    public boolean removable() { return removable; }

    /** The interrupt server's data (the bridge matches it at the server's call), or 0. */
    public int irqData() {
        return serverInstalled ? pool + IRQ_DATA : 0;
    }

    /** The extra signal the handler process waits for, 0 for none. */
    public int waitMask() {
        return changeMask;
    }

    /** True while the server can take a media change. */
    public boolean acceptsChange() {
        return serverInstalled && !signalled && stage == STAGE_NONE;
    }

    /** The server signalled the process: a media event follows. */
    public void markSignalled() {
        signalled = true;
    }

    public boolean signalled() {
        return signalled;
    }

    /** True while a media event or the startup is in progress. */
    public boolean busy() {
        return stage != STAGE_NONE;
    }

    public int port() { return port; }

    public int volumeNode() { return volumeNode; }

    /** Fails with {@code ERROR_NO_DISK} when the drive is empty. */
    private FsSource src() throws FsException {
        if (source == null) throw new FsException(Dos.ERROR_NO_DISK);
        return source;
    }

    /** Closes every open file (the machine is reset or the volume removed). */
    public void closeAll() {
        for (OpenFile f : files.values()) {
            if (f.file != null) f.file.close();
        }
        files.clear();
        locks.clear();
        listings.clear();
        usedSlots.clear();
    }

    // ------------------------------------------------------------------------------------
    // State
    // ------------------------------------------------------------------------------------

    /** Writes everything the Amiga may hold a reference to. */
    public void writeState(java.io.DataOutputStream out) throws java.io.IOException {
        out.writeInt(port);
        out.writeInt(volumeNode);
        out.writeInt(dosBase);
        out.writeInt(pool);
        out.writeUTF(volumeName);
        out.writeUTF(sourcePath == null ? "\0" : sourcePath);
        out.writeInt(generation);
        out.writeInt(lingeringNode);
        out.writeInt(changeMask);
        out.writeBoolean(serverInstalled);
        out.writeBoolean(inputOpen);
        out.writeBoolean(signalled);
        out.writeInt(stage);
        out.writeBoolean(eventRemoves);
        out.writeUTF(eventPath == null ? "\0" : eventPath);
        out.writeInt(nextKey);
        out.writeInt(nextFile);
        out.writeInt(locks.size());
        for (Map.Entry<Integer, Lock> e : locks.entrySet()) {
            out.writeInt(e.getKey());
            out.writeUTF(e.getValue().path);
            out.writeInt(e.getValue().access);
            out.writeInt(e.getValue().generation);
        }
        out.writeInt(files.size());
        for (Map.Entry<Integer, OpenFile> e : files.entrySet()) {
            out.writeInt(e.getKey());
            out.writeUTF(e.getValue().path);
            out.writeLong(e.getValue().pos);
            out.writeBoolean(e.getValue().upgraded);
            out.writeBoolean(e.getValue().exclusive);
            out.writeInt(e.getValue().generation);
        }
    }

    private static String nullable(String s) {
        return "\0".equals(s) ? null : s;
    }

    /** The medium of the media event in progress in a restored state, or null. */
    public String eventPath() {
        return eventPath;
    }

    /** The medium of the media event in progress, or null. */
    public FsSource eventSource() {
        return eventSource;
    }

    /** Puts back the medium of the media event in progress of a restored state. */
    public void attachEventSource(FsSource s) {
        this.eventSource = s;
    }

    /**
     * Replaces this handler's state with one {@link #writeState} wrote. Open files are
     * closed; they reopen by path when next used, and a file gone from the host gives an
     * error then.
     */
    public void readState(java.io.DataInputStream in) throws java.io.IOException {
        closeAll();
        port = in.readInt();
        volumeNode = in.readInt();
        dosBase = in.readInt();
        pool = in.readInt();
        volumeName = in.readUTF();
        sourcePath = nullable(in.readUTF());
        generation = in.readInt();
        lingeringNode = in.readInt();
        changeMask = in.readInt();
        serverInstalled = in.readBoolean();
        inputOpen = in.readBoolean();
        signalled = in.readBoolean();
        stage = in.readInt();
        eventRemoves = in.readBoolean();
        eventPath = nullable(in.readUTF());
        eventSource = null;
        nextKey = in.readInt();
        nextFile = in.readInt();
        int nl = in.readInt();
        for (int i = 0; i < nl; i++) {
            int addr = in.readInt();
            String path = in.readUTF();
            int access = in.readInt();
            locks.put(addr, new Lock(path, access, in.readInt()));
            int slot = (addr - pool - POOL_HEADER) / LOCK_SIZE;
            if (slot >= 0 && slot < SLOTS) usedSlots.set(slot);
        }
        int nf = in.readInt();
        for (int i = 0; i < nf; i++) {
            int id = in.readInt();
            OpenFile f = new OpenFile(in.readUTF(), null, !removable && !source.readOnly(), false);
            f.pos = in.readLong();
            f.upgraded = in.readBoolean();
            f.exclusive = in.readBoolean();
            f.generation = in.readInt();
            files.put(id, f);
        }
    }

    // ------------------------------------------------------------------------------------
    // Packet dispatch
    // ------------------------------------------------------------------------------------

    private static int arg(GuestMemory m, int packet, int n) {
        return m.readLong(packet + 20 + 4 * (n - 1));
    }

    /**
     * The startup packet: the handler's port is {@code port}, {@code dosBase} the open
     * dos.library, {@code pool} its memory ({@link #POOL_SIZE} bytes, cleared). Fills in the
     * DeviceNode's task and builds and links the volume node.
     */
    public Step startup(int packet, int port, int dosBase, int pool) {
        this.port = port;
        this.dosBase = dosBase;
        this.pool = pool;
        if (pool == 0) return new Reply(Dos.DOSFALSE, Dos.ERROR_NO_FREE_STORE);
        int deviceNode = arg(mem, packet, 3) << 2;
        if (deviceNode != 0) mem.writeLong(deviceNode + 8, port); // dn_Task
        if (source != null) {
            volumeNode = pool + NODE_A;
            buildVolumeNode();
            linkNode(volumeNode);
        }
        if (!removable) return new Reply(Dos.DOSTRUE, 0);
        // A removable volume also needs a signal for the interrupt server, a reply port for
        // its input.device request, and the server on the PORTS chain.
        stage = STAGE_START_SIGNAL;
        return new Call(LIB_EXEC, LVO_ALLOCSIGNAL, -1, 0, 0, 0);
    }

    /** The result of the last {@link Call}: the sequence in progress goes on. */
    public Step resume(int result) {
        int task = port - PR_MSGPORT;
        switch (stage) {
            case STAGE_START_SIGNAL -> {
                if (result < 0) return endStartup();
                changeMask = 1 << result;
                stage = STAGE_START_IOSIGNAL;
                return new Call(LIB_EXEC, LVO_ALLOCSIGNAL, -1, 0, 0, 0);
            }
            case STAGE_START_IOSIGNAL -> {
                if (result < 0) {
                    changeMask = 0;
                    return endStartup();
                }
                int mp = pool + IO_PORT;
                mem.writeByte(mp + 8, NT_MSGPORT);
                mem.writeByte(mp + 14, 0);               // mp_Flags = PA_SIGNAL
                mem.writeByte(mp + 15, result);          // mp_SigBit
                mem.writeLong(mp + 16, task);            // mp_SigTask
                int list = mp + 20;
                mem.writeLong(list, list + 4);           // lh_Head
                mem.writeLong(list + 4, 0);              // lh_Tail
                mem.writeLong(list + 8, list);           // lh_TailPred
                mem.writeByte(list + 12, NT_MESSAGE);
                mem.writeLong(pool + IRQ_DATA, task);
                mem.writeLong(pool + IRQ_DATA + 4, changeMask);
                int is = pool + INTERRUPT;
                mem.writeByte(is + 8, NT_INTERRUPT);
                mem.writeByte(is + 9, 0);                // ln_Pri
                mem.writeLong(is + 10, serverName);      // ln_Name
                mem.writeLong(is + 14, pool + IRQ_DATA); // is_Data
                mem.writeLong(is + 18, serverCode);      // is_Code
                mem.writeCstr(pool + DEVICE_NAME, "input.device");
                stage = STAGE_START_SERVER;
                return new Call(LIB_EXEC, LVO_ADDINTSERVER, INTB_PORTS, 0, 0, is);
            }
            case STAGE_START_SERVER -> {
                serverInstalled = true;
                return endStartup();
            }
            case STAGE_EVENT_OPEN -> {
                inputOpen = result == 0;
                return postRemoved();
            }
            case STAGE_EVENT_REMOVED -> {
                return insertMedium();
            }
            case STAGE_EVENT_INSERTED -> {
                return endEvent();
            }
            default -> {
                return new Done();
            }
        }
    }

    private int serverCode;
    private int serverName;

    /** The interrupt server's code and name in the board ROM, before the startup packet. */
    public void setServer(int code, int name) {
        this.serverCode = code;
        this.serverName = name;
    }

    /** The startup packet, still the one in the handler's context, gets its reply. */
    private Step endStartup() {
        stage = STAGE_NONE;
        return new Reply(Dos.DOSTRUE, 0);
    }


    // ------------------------------------------------------------------------------------
    // Media events (removable volumes)
    // ------------------------------------------------------------------------------------

    /** True when the media event about to run removes a medium (persisted with the stage). */
    private boolean eventRemoves;

    /**
     * Starts the media event the interrupt server signalled: {@code medium} (or null, an
     * empty drive) at {@code path} is what the drive now holds.
     */
    public Step mediaEvent(FsSource medium, String path) {
        signalled = false;
        if (stage != STAGE_NONE || java.util.Objects.equals(path, sourcePath)) return new Done();
        eventSource = medium;
        eventPath = path;
        eventRemoves = source != null;
        retireVolume();
        source = null;
        sourcePath = null;
        volumeName = "";
        generation++;
        if (!inputOpen) {
            int io = pool + IO_REQUEST;
            mem.writeBlock(io, new byte[48], 0, 48);
            mem.writeByte(io + 8, NT_MESSAGE);
            mem.writeLong(io + 14, pool + IO_PORT);  // mn_ReplyPort
            mem.writeWord(io + 18, 48);              // mn_Length
            stage = STAGE_EVENT_OPEN;
            return new Call(LIB_EXEC, LVO_OPENDEVICE, 0, 0, pool + DEVICE_NAME, io);
        }
        return postRemoved();
    }

    /** The node of the medium going away leaves the DOS list, or stays for its locks. */
    private void retireVolume() {
        if (volumeNode == 0) return;
        if (holds(generation)) {
            if (lingeringNode != 0) unlinkNode(lingeringNode);
            mem.writeLong(volumeNode + 8, 0);   // dol_Task: no longer mounted
            lingeringNode = volumeNode;
        } else {
            unlinkNode(volumeNode);
        }
        volumeNode = 0;
    }

    /** True when a lock or a file of the medium {@code gen} is held. */
    private boolean holds(int gen) {
        for (Lock l : locks.values()) if (l.generation == gen) return true;
        for (OpenFile f : files.values()) if (f.generation == gen) return true;
        return false;
    }

    /** The node of a previous medium goes once nothing on it is held any more. */
    private void releaseLingering() {
        if (lingeringNode == 0) return;
        for (Lock l : locks.values()) if (l.generation != generation) return;
        for (OpenFile f : files.values()) if (f.generation != generation) return;
        unlinkNode(lingeringNode);
        lingeringNode = 0;
    }

    private Step postRemoved() {
        if (!inputOpen || !eventRemoves) return insertMedium();
        writeInputEvent(IECLASS_DISKREMOVED);
        stage = STAGE_EVENT_REMOVED;
        return new Call(LIB_EXEC, LVO_DOIO, 0, 0, 0, pool + IO_REQUEST);
    }

    private Step insertMedium() {
        source = eventSource;
        sourcePath = source != null ? eventPath : null;
        eventSource = null;
        eventPath = null;
        if (source == null) return endEvent();
        volumeName = source.volumeName();
        volumeNode = pool + (lingeringNode == pool + NODE_A ? NODE_B : NODE_A);
        buildVolumeNode();
        linkNode(volumeNode);
        if (!inputOpen) return endEvent();
        writeInputEvent(IECLASS_DISKINSERTED);
        stage = STAGE_EVENT_INSERTED;
        return new Call(LIB_EXEC, LVO_DOIO, 0, 0, 0, pool + IO_REQUEST);
    }

    private Step endEvent() {
        stage = STAGE_NONE;
        return new Done();
    }

    private void writeInputEvent(int ieClass) {
        int ev = pool + INPUT_EVENT;
        mem.writeBlock(ev, new byte[22], 0, 22);
        mem.writeByte(ev + 4, ieClass);
        int io = pool + IO_REQUEST;
        mem.writeWord(io + 28, IND_WRITEEVENT);   // io_Command
        mem.writeByte(io + 30, 0);                // io_Flags
        mem.writeLong(io + 36, 22);               // io_Length
        mem.writeLong(io + 40, ev);               // io_Data
    }

    private int slotAddr(int slot) {
        return pool + POOL_HEADER + slot * LOCK_SIZE;
    }

    /** A lock's memory from the pool, or 0 when the pool is full. */
    private int allocLock() {
        int slot = usedSlots.nextClearBit(0);
        if (slot >= SLOTS || pool == 0) return 0;
        usedSlots.set(slot);
        return slotAddr(slot);
    }

    private void releaseLock(int addr) {
        int slot = (addr - pool - POOL_HEADER) / LOCK_SIZE;
        if (slot >= 0 && slot < SLOTS) {
            usedSlots.clear(slot);
            mem.writeBlock(addr, new byte[LOCK_SIZE], 0, LOCK_SIZE);
        }
    }

    private void buildVolumeNode() {
        int v = volumeNode;
        mem.writeLong(v + 4, 2);                 // dol_Type = DLT_VOLUME
        mem.writeLong(v + 8, port);              // dol_Task
        mem.writeLong(v + 12, 0);                // dol_Lock
        FsEntry root = source.stat("");
        int[] ds = Dos.dateStamp(root != null ? root.millis() : 0);
        mem.writeLong(v + 16, ds[0]);
        mem.writeLong(v + 20, ds[1]);
        mem.writeLong(v + 24, ds[2]);
        mem.writeLong(v + 28, 0);                // dol_LockList
        mem.writeLong(v + 32, Dos.ID_DOS_DISK);  // dol_DiskType
        int name = v + VOLUME_NODE_SIZE;
        mem.writeBstr(name, volumeName, VOLUME_NAME_MAX);
        mem.writeLong(v + 40, name >>> 2);       // dol_Name
    }

    /** The address of the DOS list's head pointer, or 0. */
    private int dosListHead() {
        if (dosBase == 0) return 0;
        int rootNode = mem.readLong(dosBase + 34);             // dl_Root
        int dosInfo = mem.readLong(rootNode + 24) << 2;        // rn_Info
        return dosInfo + 4;                                    // di_DevInfo
    }

    /**
     * Links a volume node at the head of the DOS list. The emulated machine does not run
     * while this happens, which is all the exclusion a reader of the list needs.
     */
    private void linkNode(int node) {
        int head = dosListHead();
        if (head == 0) return;
        mem.writeLong(node, mem.readLong(head));
        mem.writeLong(head, node >>> 2);
    }

    /** Takes a volume node out of the DOS list. */
    private void unlinkNode(int node) {
        int link = dosListHead();
        if (link == 0) return;
        for (int guard = 0; guard < 4096; guard++) {
            int cur = mem.readLong(link) << 2;
            if (cur == 0) return;
            if (cur == node) {
                mem.writeLong(link, mem.readLong(cur));
                mem.writeLong(cur, 0);
                return;
            }
            link = cur;
        }
    }

    /** Serves one packet. */
    public Step packet(int packet) {
        int type = mem.readLong(packet + 8);
        try {
            return switch (type) {
                case Dos.ACTION_LOCATE_OBJECT -> locate(packet);
                case Dos.ACTION_FREE_LOCK -> freeLock(arg(mem, packet, 1));
                case Dos.ACTION_COPY_DIR -> copyDir(arg(mem, packet, 1));
                case Dos.ACTION_PARENT -> parent(arg(mem, packet, 1));
                case Dos.ACTION_SAME_LOCK -> sameLock(packet);
                case Dos.ACTION_EXAMINE_OBJECT -> examine(packet);
                case Dos.ACTION_EXAMINE_NEXT -> examineNext(packet);
                case Dos.ACTION_EXAMINE_FH -> examineFh(packet);
                case Dos.ACTION_PARENT_FH -> parentFh(packet);
                case Dos.ACTION_COPY_DIR_FH -> copyDirFh(packet);
                case Dos.ACTION_FINDINPUT, Dos.ACTION_FINDOUTPUT, Dos.ACTION_FINDUPDATE ->
                        open(packet, type);
                case Dos.ACTION_FH_FROM_LOCK -> fhFromLock(packet);
                case Dos.ACTION_READ -> read(packet);
                case Dos.ACTION_WRITE -> write(packet);
                case Dos.ACTION_SEEK -> seek(packet);
                case Dos.ACTION_SET_FILE_SIZE -> setFileSize(packet);
                case Dos.ACTION_END -> end(arg(mem, packet, 1));
                case Dos.ACTION_DELETE_OBJECT -> delete(packet);
                case Dos.ACTION_RENAME_OBJECT -> rename(packet);
                case Dos.ACTION_CREATE_DIR -> createDir(packet);
                case Dos.ACTION_SET_PROTECT -> setProtect(packet);
                case Dos.ACTION_SET_COMMENT -> setComment(packet);
                case Dos.ACTION_SET_DATE -> setDate(packet);
                case Dos.ACTION_DISK_INFO -> info(arg(mem, packet, 1) << 2);
                case Dos.ACTION_INFO -> info(arg(mem, packet, 2) << 2);
                case Dos.ACTION_CURRENT_VOLUME -> new Reply(volumeNode >>> 2, 0);
                case Dos.ACTION_RENAME_DISK -> renameDisk(packet);
                case Dos.ACTION_CHANGE_MODE -> changeMode(packet);
                case Dos.ACTION_IS_FILESYSTEM, Dos.ACTION_FLUSH, Dos.ACTION_INHIBIT ->
                        new Reply(Dos.DOSTRUE, 0);
                case Dos.ACTION_MORE_CACHE -> new Reply(Dos.DOSTRUE, 5);
                default -> new Reply(Dos.DOSFALSE, Dos.ERROR_ACTION_NOT_KNOWN);
            };
        } catch (FsException e) {
            return new Reply(failure(type), e.dosError());
        }
    }

    /** The first result of a failed packet: the ones that return a count or a position use -1. */
    private static int failure(int type) {
        return switch (type) {
            case Dos.ACTION_READ, Dos.ACTION_WRITE, Dos.ACTION_SEEK, Dos.ACTION_SET_FILE_SIZE -> -1;
            default -> Dos.DOSFALSE;
        };
    }

    // ------------------------------------------------------------------------------------
    // Paths and locks
    // ------------------------------------------------------------------------------------

    /** The path a lock (BPTR, 0 = the root) stands for. */
    private String lockPath(int lockBptr) throws FsException {
        if (lockBptr == 0) return "";
        Lock l = locks.get(lockBptr << 2);
        if (l == null) throw new FsException(Dos.ERROR_INVALID_LOCK);
        if (l.generation != generation) throw new FsException(Dos.ERROR_DEVICE_NOT_MOUNTED);
        return l.path;
    }

    /**
     * Resolves {@code name} from the directory {@code base}: a leading colon is the root, a
     * name before a colon is already {@code base}, an empty component is the parent.
     * Returns the path in the source's spelling; the object must exist.
     */
    private String resolve(String base, String name) throws FsException {
        String dir = base;
        int colon = name.indexOf(':');
        if (colon >= 0) {
            // ":x" is the root of this volume. "NAME:x" names a device, volume or assign
            // that dos.library has already turned into the lock: the rest starts there.
            if (colon == 0) dir = "";
            name = name.substring(colon + 1);
        }
        int i = 0;
        while (i < name.length()) {
            if (name.charAt(i) == '/') {
                if (dir.isEmpty()) throw new FsException(Dos.ERROR_OBJECT_NOT_FOUND);
                dir = FsSource.parentOf(dir);
                i++;
                continue;
            }
            int j = name.indexOf('/', i);
            if (j < 0) j = name.length();
            String comp = name.substring(i, j);
            FsEntry here = src().stat(dir);
            if (here == null || !here.directory()) {
                throw new FsException(here == null ? Dos.ERROR_DIR_NOT_FOUND
                        : Dos.ERROR_OBJECT_WRONG_TYPE);
            }
            // A missing component, last or not, is "object not found": dos.library tries
            // the next directory of a multi-directory assign only on that error.
            FsEntry e = src().find(dir, comp);
            if (e == null) throw new FsException(Dos.ERROR_OBJECT_NOT_FOUND);
            dir = e.path();
            i = j + 1;
        }
        return dir;
    }

    /** Splits {@code name} into the directory holding its last component and that name. */
    private String[] resolveParent(String base, String name) throws FsException {
        String n = name;
        int colon = n.indexOf(':');
        String prefix = "";
        if (colon >= 0) {
            prefix = n.substring(0, colon + 1);
            n = n.substring(colon + 1);
        }
        int slash = n.lastIndexOf('/');
        String last = slash < 0 ? n : n.substring(slash + 1);
        String dirPart = slash < 0 ? "" : n.substring(0, slash + 1);
        // dirPart keeps its last separator: "a/" is a, "a//" the parent of a, "/" the parent.
        if (last.isEmpty()) throw new FsException(Dos.ERROR_INVALID_COMPONENT_NAME);
        String dir = resolve(base, prefix + dirPart);
        FsEntry d = src().stat(dir);
        if (d == null || !d.directory()) throw new FsException(Dos.ERROR_DIR_NOT_FOUND);
        return new String[] { dir, last };
    }

    /** A new lock on {@code path}, refused when the drive is empty or the object is in use. */
    private Step newLock(String path, int access) throws FsException {
        src();
        checkFree(path, access == Dos.EXCLUSIVE_LOCK);
        int addr = allocLock();
        if (addr == 0) return new Reply(Dos.DOSFALSE, Dos.ERROR_NO_FREE_STORE);
        mem.writeLong(addr, 0);                 // fl_Link
        mem.writeLong(addr + 4, nextKey++);     // fl_Key
        mem.writeLong(addr + 8, access);        // fl_Access
        mem.writeLong(addr + 12, port);         // fl_Task
        mem.writeLong(addr + 16, volumeNode >>> 2); // fl_Volume
        locks.put(addr, new Lock(path, access, generation));
        return new Reply(addr >>> 2, 0);
    }

    private boolean locked(String path) {
        for (Lock l : locks.values()) {
            if (l.path.equals(path) || l.path.startsWith(path + "/")) return true;
        }
        for (OpenFile f : files.values()) {
            if (f.path.equals(path)) return true;
        }
        return false;
    }

    /**
     * Fails with {@code ERROR_OBJECT_IN_USE} when the object cannot be taken: shared use needs
     * that nobody holds it exclusively, exclusive use that nobody holds it at all.
     */
    private void checkFree(String path, boolean exclusive) throws FsException {
        for (Lock l : locks.values()) {
            if (l.generation == generation && l.path.equals(path)
                    && (exclusive || l.access == Dos.EXCLUSIVE_LOCK)) {
                throw new FsException(Dos.ERROR_OBJECT_IN_USE);
            }
        }
        for (OpenFile f : files.values()) {
            if (f.generation == generation && f.path.equals(path) && (exclusive || f.exclusive)) {
                throw new FsException(Dos.ERROR_OBJECT_IN_USE);
            }
        }
    }

    /** Changes a lock or an open file between shared and exclusive use. */
    private Step changeMode(int packet) throws FsException {
        int type = arg(mem, packet, 1);
        int object = arg(mem, packet, 2) << 2;
        boolean exclusive = arg(mem, packet, 3) == Dos.EXCLUSIVE_LOCK;
        if (object == 0 || (type != Dos.CHANGE_LOCK && type != Dos.CHANGE_FH)) {
            throw new FsException(Dos.ERROR_INVALID_LOCK);
        }
        if (type == Dos.CHANGE_LOCK) {
            String path = lockPath(object >>> 2);
            Lock held = locks.remove(object);
            try {
                checkFree(path, exclusive);
                held = new Lock(path, exclusive ? Dos.EXCLUSIVE_LOCK : Dos.SHARED_LOCK, generation);
            } finally {
                locks.put(object, held);
            }
            mem.writeLong(object + 8, held.access);
        } else {
            int id = mem.readLong(object + 36);
            OpenFile f = file(id);
            files.remove(id);
            try {
                checkFree(f.path, exclusive);
                f.exclusive = exclusive;
            } finally {
                files.put(id, f);
            }
        }
        return new Reply(Dos.DOSTRUE, 0);
    }

    private Step locate(int packet) throws FsException {
        String base = lockPath(arg(mem, packet, 1));
        String name = mem.readBstr(arg(mem, packet, 2) << 2);
        int mode = arg(mem, packet, 3);
        String path = resolve(base, name);
        return newLock(path, mode == Dos.EXCLUSIVE_LOCK ? Dos.EXCLUSIVE_LOCK : Dos.SHARED_LOCK);
    }

    private Step freeLock(int lockBptr) {
        if (lockBptr == 0) return new Reply(Dos.DOSTRUE, 0);
        int addr = lockBptr << 2;
        if (locks.remove(addr) == null) return new Reply(Dos.DOSFALSE, Dos.ERROR_INVALID_LOCK);
        listings.remove(addr);
        releaseLock(addr);
        releaseLingering();
        return new Reply(Dos.DOSTRUE, 0);
    }

    private Step copyDir(int lockBptr) throws FsException {
        return newLock(lockPath(lockBptr), Dos.SHARED_LOCK);
    }

    private Step parent(int lockBptr) throws FsException {
        String path = lockPath(lockBptr);
        if (path.isEmpty()) return new Reply(0, 0);
        return newLock(FsSource.parentOf(path), Dos.SHARED_LOCK);
    }

    private Step sameLock(int packet) throws FsException {
        String a = lockPath(arg(mem, packet, 1));
        String b = lockPath(arg(mem, packet, 2));
        return new Reply(a.equals(b) ? Dos.DOSTRUE : Dos.DOSFALSE, 0);
    }

    // ------------------------------------------------------------------------------------
    // Examine
    // ------------------------------------------------------------------------------------

    private void fillFib(int fib, FsEntry e, int key) {
        boolean isRoot = e.path().isEmpty();
        int type = isRoot ? Dos.ST_ROOT : e.directory() ? Dos.ST_USERDIR : Dos.ST_FILE;
        mem.writeLong(fib, key);                       // fib_DiskKey
        mem.writeLong(fib + 4, type);                  // fib_DirEntryType
        byte[] zero = new byte[108];
        mem.writeBlock(fib + 8, zero, 0, 108);
        mem.writeBstr(fib + 8, isRoot ? volumeName : e.name(), Dos.MAX_NAME);
        mem.writeLong(fib + 116, e.protection());      // fib_Protection
        mem.writeLong(fib + 120, type);                // fib_EntryType
        long size = Math.min(e.size(), 0x7FFFFFFFL);
        mem.writeLong(fib + 124, (int) size);          // fib_Size
        int bs = source != null ? source.blockSize() : BLOCK_SIZE;
        mem.writeLong(fib + 128, (int) ((size + bs - 1) / bs));
        int[] ds = Dos.dateStamp(e.millis());
        mem.writeLong(fib + 132, ds[0]);
        mem.writeLong(fib + 136, ds[1]);
        mem.writeLong(fib + 140, ds[2]);
        byte[] zc = new byte[80];
        mem.writeBlock(fib + 144, zc, 0, 80);
        mem.writeBstr(fib + 144, e.comment(), Dos.MAX_COMMENT);
        mem.writeWord(fib + 224, 0);                   // fib_OwnerUID
        mem.writeWord(fib + 226, 0);                   // fib_OwnerGID
    }

    private Step examine(int packet) throws FsException {
        int lockBptr = arg(mem, packet, 1);
        String path = lockPath(lockBptr);
        FsEntry e = src().stat(path);
        if (e == null) throw new FsException(Dos.ERROR_OBJECT_NOT_FOUND);
        if (lockBptr != 0) listings.remove(lockBptr << 2);
        fillFib(arg(mem, packet, 2) << 2, e, 0);
        return new Reply(Dos.DOSTRUE, 0);
    }

    private Step examineNext(int packet) throws FsException {
        int lockBptr = arg(mem, packet, 1);
        int fib = arg(mem, packet, 2) << 2;
        String path = lockPath(lockBptr);
        int key = lockBptr << 2;
        List<FsEntry> list = listings.get(key);
        int index = mem.readLong(fib);
        if (list == null || index == 0) {
            list = new ArrayList<>(src().list(path));
            listings.put(key, list);
        }
        if (index < 0 || index >= list.size()) {
            listings.remove(key);
            return new Reply(Dos.DOSFALSE, Dos.ERROR_NO_MORE_ENTRIES);
        }
        fillFib(fib, list.get(index), index + 1);
        return new Reply(Dos.DOSTRUE, 0);
    }

    private OpenFile file(int id) throws FsException {
        OpenFile f = files.get(id);
        if (f == null) throw new FsException(Dos.ERROR_OBJECT_NOT_FOUND);
        if (f.generation != generation) throw new FsException(Dos.ERROR_DEVICE_NOT_MOUNTED);
        if (f.file == null) f.file = src().open(f.path, f.upgraded);
        return f;
    }

    private Step examineFh(int packet) throws FsException {
        OpenFile f = file(arg(mem, packet, 1));
        FsEntry e = src().stat(f.path);
        if (e == null) throw new FsException(Dos.ERROR_OBJECT_NOT_FOUND);
        fillFib(arg(mem, packet, 2) << 2, e, 0);
        return new Reply(Dos.DOSTRUE, 0);
    }

    private Step parentFh(int packet) throws FsException {
        OpenFile f = file(arg(mem, packet, 1));
        return newLock(FsSource.parentOf(f.path), Dos.SHARED_LOCK);
    }

    private Step copyDirFh(int packet) throws FsException {
        OpenFile f = file(arg(mem, packet, 1));
        return newLock(f.path, Dos.SHARED_LOCK);
    }

    // ------------------------------------------------------------------------------------
    // Files
    // ------------------------------------------------------------------------------------

    private Step open(int packet, int type) throws FsException {
        int fh = arg(mem, packet, 1) << 2;
        String base = lockPath(arg(mem, packet, 2));
        String name = mem.readBstr(arg(mem, packet, 3) << 2);
        String path;
        boolean writable = !src().readOnly();
        if (type == Dos.ACTION_FINDINPUT) {
            path = resolve(base, name);
        } else {
            String[] dn = resolveParent(base, name);
            FsEntry existing = src().find(dn[0], dn[1]);
            if (existing != null && existing.directory()) {
                throw new FsException(Dos.ERROR_OBJECT_WRONG_TYPE);
            }
            if (existing != null) checkFree(existing.path(), type == Dos.ACTION_FINDOUTPUT);
            if (type == Dos.ACTION_FINDOUTPUT || existing == null) {
                if (existing != null && (existing.protection() & Dos.FIBF_WRITE) != 0) {
                    throw new FsException(Dos.ERROR_WRITE_PROTECTED);
                }
                path = src().createFile(dn[0], dn[1]).path();
            } else {
                path = existing.path();
            }
        }
        FsEntry e = src().stat(path);
        if (e == null) throw new FsException(Dos.ERROR_OBJECT_NOT_FOUND);
        if (e.directory()) throw new FsException(Dos.ERROR_OBJECT_WRONG_TYPE);
        checkFree(path, false);
        FsSource.FsFile ff = src().open(path, false);
        int id = nextFile++;
        files.put(id, newFile(path, ff, writable, type == Dos.ACTION_FINDOUTPUT));
        mem.writeLong(fh + 36, id);   // fh_Arg1
        mem.writeLong(fh + 4, 0);     // fh_Port: not interactive
        return new Reply(Dos.DOSTRUE, 0);
    }

    private Step fhFromLock(int packet) throws FsException {
        int fh = arg(mem, packet, 1) << 2;
        int lockBptr = arg(mem, packet, 2);
        String path = lockPath(lockBptr);
        FsEntry e = src().stat(path);
        if (e == null) throw new FsException(Dos.ERROR_OBJECT_NOT_FOUND);
        if (e.directory()) throw new FsException(Dos.ERROR_OBJECT_WRONG_TYPE);
        FsSource.FsFile ff = src().open(path, false);
        int id = nextFile++;
        // The lock now belongs to the file handle, with its access: free it.
        int addr = lockBptr << 2;
        Lock held = locks.remove(addr);
        if (held != null) releaseLock(addr);
        files.put(id, newFile(path, ff, !src().readOnly(),
                held != null && held.access == Dos.EXCLUSIVE_LOCK));
        mem.writeLong(fh + 36, id);
        mem.writeLong(fh + 4, 0);
        listings.remove(addr);
        return new Reply(Dos.DOSTRUE, 0);
    }

    private OpenFile newFile(String path, FsSource.FsFile ff, boolean writable, boolean exclusive) {
        OpenFile f = new OpenFile(path, ff, writable, exclusive);
        f.generation = generation;
        return f;
    }

    private byte[] buffer() {
        if (ioBuffer == null) ioBuffer = new byte[IO_CHUNK];
        return ioBuffer;
    }

    private Step read(int packet) throws FsException {
        OpenFile f = file(arg(mem, packet, 1));
        int addr = arg(mem, packet, 2);
        int len = arg(mem, packet, 3);
        if (len < 0) return new Reply(-1, Dos.ERROR_SEEK_ERROR);
        byte[] buf = buffer();
        int done = 0;
        while (done < len) {
            int n = f.file.read(f.pos, buf, 0, Math.min(buf.length, len - done));
            if (n <= 0) break;
            mem.writeBlock(addr + done, buf, 0, n);
            f.pos += n;
            done += n;
        }
        return new Reply(done, 0);
    }

    private void makeWritable(OpenFile f) throws FsException {
        if (!f.writable) throw new FsException(Dos.ERROR_DISK_WRITE_PROTECTED);
        FsSource.FsFile w = src().open(f.path, true);
        if (f.file != null) f.file.close();
        f.file = w;
        f.upgraded = true;
    }

    private Step write(int packet) throws FsException {
        OpenFile f = file(arg(mem, packet, 1));
        if (!f.upgraded) makeWritable(f);
        int addr = arg(mem, packet, 2);
        int len = arg(mem, packet, 3);
        if (len < 0) return new Reply(-1, Dos.ERROR_SEEK_ERROR);
        byte[] buf = buffer();
        int done = 0;
        while (done < len) {
            int n = Math.min(buf.length, len - done);
            mem.readBlock(addr + done, buf, 0, n);
            f.file.write(f.pos, buf, 0, n);
            f.pos += n;
            done += n;
        }
        return new Reply(done, 0);
    }

    private Step seek(int packet) throws FsException {
        OpenFile f = file(arg(mem, packet, 1));
        long offset = arg(mem, packet, 2);
        int mode = arg(mem, packet, 3);
        long size = f.file.size();
        long base = switch (mode) {
            case -1 -> 0;            // OFFSET_BEGINNING
            case 0 -> f.pos;         // OFFSET_CURRENT
            case 1 -> size;          // OFFSET_END
            default -> -1;
        };
        long target = base + offset;
        if (base < 0 || target < 0 || target > size) return new Reply(-1, Dos.ERROR_SEEK_ERROR);
        long old = f.pos;
        f.pos = target;
        return new Reply((int) Math.min(old, 0x7FFFFFFFL), 0);
    }

    private Step setFileSize(int packet) throws FsException {
        OpenFile f = file(arg(mem, packet, 1));
        long offset = arg(mem, packet, 2);
        int mode = arg(mem, packet, 3);
        long size = f.file.size();
        long base = switch (mode) {
            case -1 -> 0;
            case 0 -> f.pos;
            case 1 -> size;
            default -> -1;
        };
        long target = base + offset;
        if (base < 0 || target < 0) return new Reply(-1, Dos.ERROR_SEEK_ERROR);
        if (!f.upgraded) makeWritable(f);
        f.file.setSize(target);
        if (f.pos > target) f.pos = target;
        return new Reply((int) Math.min(target, 0x7FFFFFFFL), 0);
    }

    private Step end(int id) {
        OpenFile f = files.remove(id);
        if (f != null && f.file != null) f.file.close();
        releaseLingering();
        return new Reply(Dos.DOSTRUE, 0);
    }

    // ------------------------------------------------------------------------------------
    // Changes
    // ------------------------------------------------------------------------------------

    private Step delete(int packet) throws FsException {
        String base = lockPath(arg(mem, packet, 1));
        String name = mem.readBstr(arg(mem, packet, 2) << 2);
        String path = resolve(base, name);
        if (path.isEmpty()) throw new FsException(Dos.ERROR_OBJECT_WRONG_TYPE);
        if (locked(path)) throw new FsException(Dos.ERROR_OBJECT_IN_USE);
        src().delete(path);
        return new Reply(Dos.DOSTRUE, 0);
    }

    private Step rename(int packet) throws FsException {
        String base1 = lockPath(arg(mem, packet, 1));
        String name1 = mem.readBstr(arg(mem, packet, 2) << 2);
        String base2 = lockPath(arg(mem, packet, 3));
        String name2 = mem.readBstr(arg(mem, packet, 4) << 2);
        String from = resolve(base1, name1);
        if (from.isEmpty()) throw new FsException(Dos.ERROR_OBJECT_WRONG_TYPE);
        String[] to = resolveParent(base2, name2);
        src().rename(from, to[0], to[1]);
        FsEntry moved = src().find(to[0], to[1]);
        String newPath = moved != null ? moved.path() : FsSource.join(to[0], to[1]);
        // Locks and open files follow the object.
        for (Map.Entry<Integer, Lock> le : locks.entrySet()) {
            String p = le.getValue().path;
            if (p.equals(from) || p.startsWith(from + "/")) {
                le.setValue(new Lock(newPath + p.substring(from.length()), le.getValue().access,
                        le.getValue().generation));
            }
        }
        for (Map.Entry<Integer, OpenFile> fe : files.entrySet()) {
            OpenFile f = fe.getValue();
            if (f.path.equals(from) || f.path.startsWith(from + "/")) {
                OpenFile g = new OpenFile(newPath + f.path.substring(from.length()), f.file, f.writable,
                        f.exclusive);
                g.pos = f.pos;
                g.upgraded = f.upgraded;
                g.generation = f.generation;
                fe.setValue(g);
            }
        }
        return new Reply(Dos.DOSTRUE, 0);
    }

    private Step createDir(int packet) throws FsException {
        String base = lockPath(arg(mem, packet, 1));
        String name = mem.readBstr(arg(mem, packet, 2) << 2);
        String[] dn = resolveParent(base, name);
        FsEntry d = src().createDir(dn[0], dn[1]);
        return newLock(d.path(), Dos.SHARED_LOCK);
    }

    private Step setProtect(int packet) throws FsException {
        String base = lockPath(arg(mem, packet, 2));
        String name = mem.readBstr(arg(mem, packet, 3) << 2);
        src().setProtection(resolve(base, name), arg(mem, packet, 4));
        return new Reply(Dos.DOSTRUE, 0);
    }

    private Step setComment(int packet) throws FsException {
        String base = lockPath(arg(mem, packet, 2));
        String name = mem.readBstr(arg(mem, packet, 3) << 2);
        String comment = mem.readBstr(arg(mem, packet, 4) << 2);
        if (comment.length() > Dos.MAX_COMMENT) throw new FsException(Dos.ERROR_OBJECT_TOO_LARGE);
        src().setComment(resolve(base, name), comment);
        return new Reply(Dos.DOSTRUE, 0);
    }

    private Step setDate(int packet) throws FsException {
        String base = lockPath(arg(mem, packet, 2));
        String name = mem.readBstr(arg(mem, packet, 3) << 2);
        int ds = arg(mem, packet, 4);
        long millis = Dos.millis(mem.readLong(ds), mem.readLong(ds + 4), mem.readLong(ds + 8));
        src().setDate(resolve(base, name), millis);
        return new Reply(Dos.DOSTRUE, 0);
    }

    private Step info(int infoData) {
        if (source == null) {
            mem.writeLong(infoData, 0);
            mem.writeLong(infoData + 4, unit);
            mem.writeLong(infoData + 8, Dos.ID_WRITE_PROTECTED);
            mem.writeLong(infoData + 12, 0);
            mem.writeLong(infoData + 16, 0);
            mem.writeLong(infoData + 20, BLOCK_SIZE);
            mem.writeLong(infoData + 24, Dos.ID_NO_DISK_PRESENT);
            mem.writeLong(infoData + 28, 0);
            mem.writeLong(infoData + 32, 0);
            return new Reply(Dos.DOSTRUE, 0);
        }
        long total = source.totalBytes();
        long free = source.freeBytes();
        // A 32-bit InfoData: the byte counts some programs derive from it must fit too.
        long cap = 0x7FFFFFFFL;
        total = Math.min(total, cap);
        free = Math.min(free, total);
        int bs = source.blockSize();
        int blocks = (int) Math.max(1, total / bs);
        int used = (int) Math.min(blocks, Math.max(0, (total - free) / bs));
        if (source.readOnly()) used = blocks;
        mem.writeLong(infoData, 0);                         // id_NumSoftErrors
        mem.writeLong(infoData + 4, unit);                  // id_UnitNumber
        mem.writeLong(infoData + 8, source.readOnly() ? Dos.ID_WRITE_PROTECTED : Dos.ID_VALIDATED);
        mem.writeLong(infoData + 12, blocks);               // id_NumBlocks
        mem.writeLong(infoData + 16, used);                 // id_NumBlocksUsed
        mem.writeLong(infoData + 20, bs);                   // id_BytesPerBlock
        mem.writeLong(infoData + 24, Dos.ID_DOS_DISK);      // id_DiskType
        mem.writeLong(infoData + 28, volumeNode >>> 2);     // id_VolumeNode
        mem.writeLong(infoData + 32, holds(generation) ? Dos.DOSTRUE : 0);
        return new Reply(Dos.DOSTRUE, 0);
    }

    private Step renameDisk(int packet) {
        if (source == null) return new Reply(Dos.DOSFALSE, Dos.ERROR_NO_DISK);
        if (source.readOnly()) return new Reply(Dos.DOSFALSE, Dos.ERROR_DISK_WRITE_PROTECTED);
        String name = mem.readBstr(arg(mem, packet, 1) << 2);
        if (name.isEmpty() || name.indexOf(':') >= 0 || name.indexOf('/') >= 0) {
            return new Reply(Dos.DOSFALSE, Dos.ERROR_INVALID_COMPONENT_NAME);
        }
        volumeName = name.length() > VOLUME_NAME_MAX ? name.substring(0, VOLUME_NAME_MAX) : name;
        if (volumeNode != 0) mem.writeBstr(volumeNode + VOLUME_NODE_SIZE, volumeName, VOLUME_NAME_MAX);
        return new Reply(Dos.DOSTRUE, 0);
    }
}
