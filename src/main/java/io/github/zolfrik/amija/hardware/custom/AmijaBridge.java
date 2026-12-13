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

import io.github.zolfrik.amija.hostfs.DosHandler;
import io.github.zolfrik.amija.hostfs.FsSource;
import io.github.zolfrik.amija.hostfs.GuestMemory;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The AmiJa bridge: a virtual Zorro II board (64 KB, AutoConfig) through which the Amiga
 * reaches services of the host. Its boot ROM ({@code /bridge/bridge.rom}) mounts the host
 * volumes as AmigaDOS devices and runs their filesystem handler, which hands every DOS
 * packet to this class.
 *
 * <p>Board layout: the ROM at {@link #ROM_OFFSET}, four ports below it. The 68k writes a
 * pointer to {@code PTR} ($100), an argument to {@code ARG} ($104) and a command to
 * {@code CMD} ($108); the command is served at once, inside that write, and its result is
 * read from {@code RESULT} ($10A). Commands:
 * <ul>
 *   <li>1 DIAG: {@code PTR} is the RAM copy of the diag area, {@code ARG} the ConfigDev;
 *       the resident tag in the copy gets its pointers.</li>
 *   <li>2 MOUNT: {@code PTR} is a block that receives the next volume's MakeDosNode
 *       parameter packet ({@code ARG} = expansion.library); {@code RESULT} 0 when none is
 *       left.</li>
 *   <li>3 NODE: {@code ARG} is the DeviceNode just made; it gets the handler, and the block
 *       the AddBootNode arguments.</li>
 *   <li>4 PACKET / 5 RESUME: {@code PTR} is a handler's context: a packet to serve (0 for a
 *       media event), or the result of a library call the handler asked for.</li>
 *   <li>6 IRQ: {@code PTR} is the data of a removable volume's interrupt server;
 *       {@code RESULT} 1 when the board raised its interrupt for that volume.</li>
 *   <li>7 DEVICE: {@code RESULT} 1 when the board has a CD-ROM drive, for which the ROM
 *       makes {@code amijacd.device}; 8 DEVINIT: {@code PTR} is its device base.</li>
 *   <li>9 DEVOPEN, 10 DEVCLOSE, 11 BEGINIO, 12 ABORTIO: {@code PTR} is an IORequest
 *       ({@code ARG} the unit, for DEVOPEN); {@code RESULT} 1 when the ROM is to reply
 *       it. 13 DEVIRQ: {@code PTR} is the device base; {@code RESULT} 1 when an interrupt
 *       is to be caused (see {@link CdDevice}).</li>
 * </ul>
 * Nothing here takes emulated time: a command is served between two bus cycles.
 *
 * <p>A removable volume (the CD drive) holds a medium that the host may change while the
 * machine runs ({@link #changeMedia}). The board then raises the PORTS interrupt until the
 * volume's server has taken the change; the handler process carries it out (see
 * {@link DosHandler}).
 *
 * <p>The state of the mounted volumes (which handler serves which port, their locks and open
 * files) lives in Java objects; after every command it is also written to
 * {@link #persisted}, a byte array the savestate and the rewind capture with the rest of the
 * machine. When a command finds that array changed under it (a state was loaded) it rebuilds
 * the objects from it.
 */
public final class AmijaBridge implements AutoConfigDevice {

    /** Offset of the ROM in the board (er_InitDiagVec). */
    public static final int ROM_OFFSET = 0x1000;

    private static final int PORT_PTR = 0x100;
    private static final int PORT_ARG = 0x104;
    private static final int PORT_CMD = 0x108;
    private static final int PORT_RESULT = 0x10A;

    private static final int CMD_DIAG = 1;
    private static final int CMD_MOUNT = 2;
    private static final int CMD_NODE = 3;
    private static final int CMD_PACKET = 4;
    private static final int CMD_RESUME = 5;
    private static final int CMD_IRQ = 6;
    private static final int CMD_DEVICE = 7;
    private static final int CMD_DEVINIT = 8;
    private static final int CMD_DEVOPEN = 9;
    private static final int CMD_DEVCLOSE = 10;
    private static final int CMD_BEGINIO = 11;
    private static final int CMD_ABORTIO = 12;
    private static final int CMD_DEVIRQ = 13;

    private static final int OP_NONE = 0;
    private static final int OP_REPLY = 1;
    private static final int OP_CALL = 2;

    private static final long LED_NANOS = 150_000_000L;
    private static final int SYMBOLS = 9;

    private static final int ERT_ZORROII = 0xC0;
    private static final int ERTF_DIAGVALID = 0x10;
    private static final int MANUFACTURER = 0x0539;
    private static final int PRODUCT = 0x8A;

    private static final int LVO_ADDBOOTNODE = -36;
    private static final int LVO_ADDDOSNODE = -150;
    private static final int ADNF_STARTPROC = 1;

    private static final byte[] ROM = loadRom();

    /**
     * A volume the bridge mounts. A removable one may have no medium ({@code source} null);
     * {@code mediaPath} names its medium, for a restored state to open it again.
     */
    public record Volume(FsSource source, String deviceName, int bootPriority,
                         boolean removable, String mediaPath) {
        /** A fixed volume. */
        public Volume(FsSource source, String deviceName, int bootPriority) {
            this(source, deviceName, bootPriority, false, null);
        }
    }

    /** Opens the medium at a path (a removable volume of a restored state). */
    public interface MediaOpener {
        FsSource open(String path) throws IOException;
    }

    private enum State { UNCONFIGURED, CONFIGURED, SHUTUP }

    private final List<Volume> volumes;
    private GuestMemory mem;
    /** What each drive holds now (for a fixed volume, its source). */
    private transient final FsSource[] media;
    /** The path of each removable volume's medium, or null. */
    private transient String[] mediaPaths;
    private transient MediaOpener opener;
    /** The board holds the PORTS interrupt line low. */
    private transient boolean irqLine;
    private transient volatile long lastCdActivity;
    /** When each volume last served a packet (System.nanoTime), for its LED. */
    private transient final long[] volumeActivity;
    /** The CD-ROM drive's exec device, or null without a drive. */
    private transient final CdDevice cd;

    private State state;
    private int baseAddr;
    private int portPtr;
    private int portArg;
    private int result;

    /** The volumes' state, rewritten after every command (see the class comment). */
    private byte[] persisted = new byte[0];
    /** Identifies the content of {@link #persisted}; a new value at every rewrite. */
    private long stamp;
    private transient long loadedStamp;
    private transient final java.util.Random stamps = new java.util.Random();

    private transient int configDev;
    private transient int expansionBase;
    private transient int nextMount;
    private transient final Map<Integer, Integer> nodeToVolume = new HashMap<>();
    private transient final Map<Integer, DosHandler> handlersByPort = new HashMap<>();
    private transient final Map<Integer, DosHandler> handlersByVolume = new HashMap<>();

    public AmijaBridge(List<Volume> volumes) {
        this.volumes = new ArrayList<>(volumes);
        this.media = new FsSource[volumes.size()];
        this.mediaPaths = new String[volumes.size()];
        this.volumeActivity = new long[volumes.size()];
        java.util.Arrays.fill(volumeActivity, Long.MIN_VALUE);
        for (int i = 0; i < volumes.size(); i++) {
            media[i] = volumes.get(i).source;
            mediaPaths[i] = volumes.get(i).removable && media[i] != null ? volumes.get(i).mediaPath : null;
        }
        this.state = pluggedIn() ? State.UNCONFIGURED : State.SHUTUP;
        this.cd = removableIndex() >= 0 ? new CdDevice() : null;
    }

    /**
     * How the CD-ROM drive's device opens a disc; the disc named by the drive's volume goes
     * in now (it may be one the volume cannot mount, an audio CD).
     */
    public void setDiscOpener(CdDevice.DiscOpener opener) {
        if (cd == null) return;
        cd.setOpener(opener);
        cd.insertAtPowerOn(volumes.get(removableIndex()).mediaPath);
    }

    /** The CD-ROM drive's exec device, or null. */
    public CdDevice cdDevice() {
        return cd;
    }

    /** The audio clock (units of 1/512 colour clock) and the video standard, from Agnus. */
    public void setClock(java.util.function.LongSupplier unitsClock, boolean ntsc) {
        if (cd != null) cd.setClock(unitsClock, ntsc);
    }

    /** Plays the CD audio up to the present instant (Paula, before taking a sample). */
    public void syncCdAudio() {
        if (stamp != loadedStamp && mem != null) restoreState();
        cd.syncAudio();
    }

    /** How a restored state opens a medium that is not the one in the drive. */
    public void setMediaOpener(MediaOpener opener) {
        this.opener = opener;
    }

    /** True while the board requests the PORTS interrupt. */
    public boolean interruptAsserted() {
        return irqLine || (cd != null && cd.interruptPending());
    }

    /** True for a short while after a removable volume served a read (the CD LED). */
    public boolean cdLedLit() {
        return System.nanoTime() - lastCdActivity < LED_NANOS || (cd != null && cd.ledLit());
    }

    /** True for a short while after volume {@code index} served a packet (its HD LED). */
    public boolean volumeLedLit(int index) {
        long t = volumeActivity[index];
        return t != Long.MIN_VALUE && System.nanoTime() - t < LED_NANOS;
    }

    /** The index of the first removable volume, or -1. */
    public int removableIndex() {
        for (int i = 0; i < volumes.size(); i++) {
            if (volumes.get(i).removable) return i;
        }
        return -1;
    }

    /**
     * Puts {@code medium} (null: none) at {@code path} in the removable volume
     * {@code index}. Called with the machine stopped. A volume whose handler is running
     * learns of it through the interrupt; one not started yet simply starts with it.
     */
    public void changeMedia(int index, String path, FsSource medium) {
        if (mem != null && stamp != loadedStamp) restoreState();
        media[index] = medium;
        mediaPaths[index] = medium != null ? path : null;
        if (cd != null && index == removableIndex()) cd.changeDisc(path);
        closeUnused();
        updateIrq();
        if (mem != null) saveState();
    }

    /** Access to the Amiga RAM, supplied by Agnus. */
    public void setBus(HdController.Bus bus) {
        this.mem = new GuestMemory() {
            @Override public int readByte(int addr) { return bus.readByte(addr); }
            @Override public void writeByte(int addr, int value) { bus.writeByte(addr, value); }
            @Override public void writeBlock(int addr, byte[] src, int off, int len) {
                bus.writeBlock(addr, src, off, len);
            }
            @Override public void readBlock(int addr, byte[] dst, int off, int len) {
                bus.readBlock(addr, dst, off, len);
            }
        };
        if (cd != null) cd.setMemory(mem);
    }

    /** True when the board has something to offer: at least one volume. */
    public boolean pluggedIn() {
        return !volumes.isEmpty() && ROM.length > 0;
    }

    private void updateIrq() {
        boolean line = false;
        for (Map.Entry<Integer, DosHandler> e : handlersByVolume.entrySet()) {
            DosHandler h = e.getValue();
            if (h.removable() && h.acceptsChange()
                    && !java.util.Objects.equals(mediaPaths[e.getKey()], h.sourcePath())) {
                line = true;
            }
        }
        irqLine = line;
    }

    /** Closes the media nothing refers to any more. */
    private void closeUnused() {
        java.util.Set<FsSource> used = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (FsSource m : media) if (m != null) used.add(m);
        for (DosHandler h : handlersByVolume.values()) {
            if (h.source() != null) used.add(h.source());
            if (h.eventSource() != null) used.add(h.eventSource());
        }
        for (java.util.Iterator<FsSource> it = opened.iterator(); it.hasNext(); ) {
            FsSource s = it.next();
            if (!used.contains(s)) {
                it.remove();
                closeQuietly(s);
            }
        }
        opened.addAll(used);
    }

    /** Every medium the bridge holds open. */
    private transient final java.util.Set<FsSource> opened =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    private static void closeQuietly(FsSource s) {
        try {
            s.close();
        } catch (IOException e) {
            // nothing to recover
        }
    }

    public List<Volume> volumes() {
        return volumes;
    }

    /** True when a mounted volume takes writes (a host folder not mounted read-only). */
    public boolean hasWritableVolume() {
        for (Volume v : volumes) {
            if (!v.removable && v.source != null && !v.source.readOnly()) return true;
        }
        return false;
    }

    // =========================================================================
    // AutoConfigDevice
    // =========================================================================

    @Override public boolean autoconfiguring() { return state == State.UNCONFIGURED; }

    @Override public int configuredBaseAddr() { return baseAddr; }

    @Override
    public void reset() {
        state = pluggedIn() ? State.UNCONFIGURED : State.SHUTUP;
        baseAddr = 0;
        portPtr = 0;
        portArg = 0;
        result = 0;
        clearHandlers();
        irqLine = false;
        persisted = new byte[0];
        stamp = 0;
        loadedStamp = 0;
        if (cd != null) cd.reset();
    }

    /** Closes the volumes' host resources (the machine is being dismantled). */
    public void close() {
        reset();
        java.util.Set<FsSource> all = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        all.addAll(opened);
        for (FsSource m : media) if (m != null) all.add(m);
        for (Volume v : volumes) if (v.source != null) all.add(v.source);
        for (FsSource s : all) closeQuietly(s);
        opened.clear();
        if (cd != null) cd.changeDisc(null);
    }

    private int descriptorByte(int idx) {
        int serial = 0x414D4A41; // "AMJA"
        return switch (idx) {
            case 0x0 -> ERT_ZORROII | ERTF_DIAGVALID | 0b001;   // 64 KB
            case 0x1 -> PRODUCT;
            case 0x2 -> 0x00;
            case 0x4 -> (MANUFACTURER >> 8) & 0xFF;
            case 0x5 -> MANUFACTURER & 0xFF;
            case 0x6 -> (serial >>> 24) & 0xFF;
            case 0x7 -> (serial >>> 16) & 0xFF;
            case 0x8 -> (serial >>> 8) & 0xFF;
            case 0x9 -> serial & 0xFF;
            case 0xA -> (ROM_OFFSET >> 8) & 0xFF;
            case 0xB -> ROM_OFFSET & 0xFF;
            default -> 0x00;
        };
    }

    @Override
    public int peekConfigByte(int addr) {
        if (state != State.UNCONFIGURED) return 0xFF;
        int offset = addr & 0xFF;
        int r = 0xFF;
        if ((offset & 1) == 0 && offset < 0x40) {
            int b = descriptorByte(offset >> 2);
            int nibble = ((offset & 2) != 0) ? (b & 0x0F) : ((b >> 4) & 0x0F);
            r = (offset < 4) ? (nibble << 4) : (~(nibble << 4) & 0xFF);
        } else if (offset == 0x40 || offset == 0x42) {
            r = 0x00;
        }
        return r & 0xFF;
    }

    @Override
    public boolean pokeConfigByte(int addr, int value) {
        if (state != State.UNCONFIGURED) return false;
        switch (addr & 0xFF) {
            case 0x4A -> {
                baseAddr |= (value & 0xF0) << 12;
                return false;
            }
            case 0x48 -> {
                baseAddr |= (value & 0xF0) << 16;
                state = State.CONFIGURED;
                return true;
            }
            case 0x4C -> {
                state = State.SHUTUP;
                return false;
            }
            default -> {
                return false;
            }
        }
    }

    // =========================================================================
    // The board page
    // =========================================================================

    /** Word read by the CPU at the page offset. */
    public int peekWord(int off) {
        if (off == PORT_RESULT) return result & 0xFFFF;
        int r = off - ROM_OFFSET;
        if (r >= 0 && r + 1 < ROM.length) return ((ROM[r] & 0xFF) << 8) | (ROM[r + 1] & 0xFF);
        if (r >= 0 && r < ROM.length) return (ROM[r] & 0xFF) << 8;
        return 0;
    }

    /** Word written by the CPU at the page offset. */
    public void pokeWord(int off, int value) {
        value &= 0xFFFF;
        switch (off) {
            case PORT_PTR -> portPtr = (portPtr & 0xFFFF) | (value << 16);
            case PORT_PTR + 2 -> portPtr = (portPtr & 0xFFFF0000) | value;
            case PORT_ARG -> portArg = (portArg & 0xFFFF) | (value << 16);
            case PORT_ARG + 2 -> portArg = (portArg & 0xFFFF0000) | value;
            case PORT_CMD -> command(value);
            default -> { }
        }
    }

    private void command(int cmd) {
        if (mem == null) return;
        if (stamp != loadedStamp) restoreState();
        switch (cmd) {
            case CMD_DIAG -> diag(portPtr, portArg);
            case CMD_MOUNT -> result = mount(portPtr, portArg) ? 1 : 0;
            case CMD_NODE -> result = node(portPtr, portArg) ? 1 : 0;
            case CMD_PACKET -> packet(portPtr);
            case CMD_RESUME -> resume(portPtr);
            case CMD_IRQ -> {
                // Every PORTS interrupt calls the server: only a change taken is state.
                result = irq(portPtr) ? 1 : 0;
                if (result == 0) return;
            }
            case CMD_DEVICE -> result = cd != null ? 1 : 0;
            case CMD_DEVINIT -> cd.initBase(portPtr, romAddr(romSymbol(8)), romAddr(romSymbol(4)),
                    romAddr(romSymbol(7)));
            case CMD_DEVOPEN -> cd.open(portPtr, portArg);
            case CMD_DEVCLOSE -> cd.close(portPtr);
            case CMD_BEGINIO -> result = cd.beginIo(portPtr) ? 1 : 0;
            case CMD_ABORTIO -> result = cd.abort(portPtr) ? 1 : 0;
            case CMD_DEVIRQ -> {
                result = cd.nextCause() ? 1 : 0;
                if (result == 0) return;
            }
            default -> {
                return;
            }
        }
        closeUnused();
        updateIrq();
        saveState();
    }

    // =========================================================================
    // State
    // =========================================================================

    private void saveState() {
        try {
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream(256);
            java.io.DataOutputStream out = new java.io.DataOutputStream(bytes);
            out.writeInt(configDev);
            out.writeInt(expansionBase);
            out.writeInt(nextMount);
            for (String m : mediaPaths) out.writeUTF(m == null ? "\0" : m);
            out.writeInt(nodeToVolume.size());
            for (Map.Entry<Integer, Integer> e : nodeToVolume.entrySet()) {
                out.writeInt(e.getKey());
                out.writeInt(e.getValue());
            }
            out.writeInt(handlersByVolume.size());
            for (Map.Entry<Integer, DosHandler> e : handlersByVolume.entrySet()) {
                out.writeInt(e.getKey());
                e.getValue().writeState(out);
            }
            if (cd != null) cd.writeState(out);
            out.flush();
            persisted = bytes.toByteArray();
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        stamp = stamps.nextLong();
        loadedStamp = stamp;
    }

    private void restoreState() {
        clearHandlers();
        loadedStamp = stamp;
        if (persisted == null || persisted.length == 0) {
            if (cd != null) cd.reset();
            return;
        }
        try {
            java.io.DataInputStream in = new java.io.DataInputStream(
                    new java.io.ByteArrayInputStream(persisted));
            configDev = in.readInt();
            expansionBase = in.readInt();
            nextMount = in.readInt();
            for (int i = 0; i < mediaPaths.length; i++) {
                String path = in.readUTF();
                if ("\0".equals(path)) path = null;
                if (!volumes.get(i).removable || java.util.Objects.equals(path, mediaPaths[i])) continue;
                media[i] = medium(path);
                mediaPaths[i] = media[i] != null ? path : null;
            }
            int n = in.readInt();
            for (int i = 0; i < n; i++) nodeToVolume.put(in.readInt(), in.readInt());
            int h = in.readInt();
            for (int i = 0; i < h; i++) {
                int index = in.readInt();
                DosHandler handler = newHandler(index);
                handler.readState(in);
                if (handler.removable()) {
                    handler.attachSource(mediumAt(index, handler.sourcePath()));
                    handler.attachEventSource(mediumAt(index, handler.eventPath()));
                }
                handlersByVolume.put(index, handler);
                handlersByPort.put(handler.port(), handler);
            }
            if (cd != null) cd.readState(in);
        } catch (IOException | RuntimeException e) {
            System.err.println("[BRIDGE] Volume state not restored: " + e.getMessage());
            clearHandlers();
        }
        closeUnused();
        updateIrq();
    }

    /** The medium at {@code path}: the one in drive {@code index} or opened anew. */
    private FsSource mediumAt(int index, String path) {
        if (path == null) return null;
        if (path.equals(mediaPaths[index])) return media[index];
        return medium(path);
    }

    private FsSource medium(String path) {
        if (path == null || opener == null) return null;
        try {
            FsSource s = opener.open(path);
            opened.add(s);
            return s;
        } catch (IOException e) {
            System.err.println("[BRIDGE] Cannot open " + path + ": " + e.getMessage());
            return null;
        }
    }

    private DosHandler newHandler(int index) {
        Volume v = volumes.get(index);
        DosHandler h = v.removable
                ? new DosHandler(media[index], mediaPaths[index], mem, index, true)
                : new DosHandler(v.source, mem, index);
        h.setServer(romAddr(romSymbol(6)), romAddr(romSymbol(3)));
        return h;
    }

    private void clearHandlers() {
        configDev = 0;
        expansionBase = 0;
        nextMount = 0;
        nodeToVolume.clear();
        for (DosHandler h : handlersByVolume.values()) h.closeAll();
        handlersByPort.clear();
        handlersByVolume.clear();
    }

    // =========================================================================
    // Boot: diag area and mounting
    // =========================================================================

    private int romSymbol(int index) {
        int at = ROM.length - 4 - 4 * SYMBOLS + 4 * index;
        return ((ROM[at] & 0xFF) << 24) | ((ROM[at + 1] & 0xFF) << 16)
                | ((ROM[at + 2] & 0xFF) << 8) | (ROM[at + 3] & 0xFF);
    }

    private int romAddr(int symbol) {
        return baseAddr + ROM_OFFSET + symbol;
    }

    private void diag(int copy, int cd) {
        configDev = cd;
        int romTag = romSymbol(0);
        int romInit = romSymbol(1);
        int romName = romSymbol(3);
        int idString = romSymbol(4);
        int diagEnd = romSymbol(5);
        int tag = copy + romTag;
        mem.writeLong(tag + 2, tag);                 // rt_MatchTag
        mem.writeLong(tag + 6, copy + diagEnd);      // rt_EndSkip
        mem.writeLong(tag + 14, romAddr(romName));   // rt_Name
        mem.writeLong(tag + 18, romAddr(idString));  // rt_IdString
        mem.writeLong(tag + 22, romAddr(romInit));   // rt_Init
    }

    private boolean mount(int block, int expBase) {
        expansionBase = expBase;
        if (nextMount >= volumes.size()) return false;
        Volume v = volumes.get(nextMount);
        int dosName = block + 0x80;
        int execName = block + 0xA0;
        mem.writeCstr(dosName, v.deviceName);
        mem.writeCstr(execName, "amijabridge");
        mem.writeLong(block, dosName);
        mem.writeLong(block + 4, execName);
        mem.writeLong(block + 8, nextMount);           // unit
        mem.writeLong(block + 12, 0);                  // flags
        int env = block + 16;
        int[] envec = {
            16,      // de_TableSize
            128,     // de_SizeBlock (longs)
            0,       // de_SecOrg
            1,       // de_Surfaces
            1,       // de_SectorPerBlock
            1,       // de_BlocksPerTrack
            0,       // de_Reserved
            0,       // de_PreAlloc
            0,       // de_Interleave
            0,       // de_LowCyl
            0,       // de_HighCyl
            0,       // de_NumBuffers
            1,       // de_BufMemType
            0x7FFFFFFF, // de_MaxTransfer
            0xFFFFFFFE, // de_Mask
            v.bootPriority, // de_BootPri
            0x444F5300,     // de_DosType
        };
        for (int i = 0; i < envec.length; i++) mem.writeLong(env + 4 * i, envec[i]);
        return true;
    }

    private boolean node(int block, int deviceNode) {
        int index = nextMount++;
        if (deviceNode == 0) return false;
        Volume v = volumes.get(index);
        int segNext = romAddr(romSymbol(2));
        mem.writeLong(deviceNode + 16, 0);              // dn_Handler
        mem.writeLong(deviceNode + 20, 4096);           // dn_StackSize
        mem.writeLong(deviceNode + 24, 10);             // dn_Priority
        mem.writeLong(deviceNode + 32, segNext >>> 2);  // dn_SegList
        mem.writeLong(deviceNode + 36, -1);             // dn_GlobalVec: none
        nodeToVolume.put(deviceNode, index);
        int expVersion = expansionBase != 0 ? mem.readWord(expansionBase + 20) : 0;
        mem.writeLong(block, v.bootPriority);
        mem.writeLong(block + 4, ADNF_STARTPROC);
        mem.writeLong(block + 8, deviceNode);
        mem.writeLong(block + 12, configDev);
        mem.writeLong(block + 16, expVersion >= 36 ? LVO_ADDBOOTNODE : LVO_ADDDOSNODE);
        return true;
    }

    // =========================================================================
    // Handler packets
    // =========================================================================

    private void packet(int ctx) {
        int packet = mem.readLong(ctx);
        int port = mem.readLong(ctx + 4);
        DosHandler h = handlersByPort.get(port);
        DosHandler.Step step;
        if (h == null) {
            int deviceNode = mem.readLong(packet + 20 + 8) << 2;   // dp_Arg3
            Integer index = nodeToVolume.get(deviceNode);
            if (index == null) {
                apply(ctx, packet, port, null, new DosHandler.Reply(0, 218)); // device not mounted
                return;
            }
            h = newHandler(index);
            handlersByPort.put(port, h);
            handlersByVolume.put(index, h);
            step = h.startup(packet, port, mem.readLong(ctx + 52), mem.readLong(ctx + 56));
        } else if (packet == 0) {
            int index = volumeOf(h);
            step = h.mediaEvent(media[index], mediaPaths[index]);
        } else {
            long now = System.nanoTime();
            if (h.removable()) {
                lastCdActivity = now;
            } else {
                int index = volumeOf(h);
                if (index >= 0) volumeActivity[index] = now;
            }
            step = h.packet(packet);
        }
        apply(ctx, packet, port, h, step);
    }

    private int volumeOf(DosHandler h) {
        for (Map.Entry<Integer, DosHandler> e : handlersByVolume.entrySet()) {
            if (e.getValue() == h) return e.getKey();
        }
        return -1;
    }

    private void resume(int ctx) {
        int packet = mem.readLong(ctx);
        int port = mem.readLong(ctx + 4);
        DosHandler h = handlersByPort.get(port);
        DosHandler.Step step = h != null ? h.resume(mem.readLong(ctx + 48))
                : new DosHandler.Done();
        apply(ctx, packet, port, h, step);
    }

    /** The interrupt server with data {@code data} asks whether the interrupt is its own. */
    private boolean irq(int data) {
        if (data == 0) return false;
        for (Map.Entry<Integer, DosHandler> e : handlersByVolume.entrySet()) {
            DosHandler h = e.getValue();
            if (h.irqData() == data && h.acceptsChange()
                    && !java.util.Objects.equals(mediaPaths[e.getKey()], h.sourcePath())) {
                h.markSignalled();
                return true;
            }
        }
        return false;
    }

    private void apply(int ctx, int packet, int port, DosHandler h, DosHandler.Step step) {
        if (h != null) mem.writeLong(ctx + 60, h.waitMask());
        if (packet == 0 && step instanceof DosHandler.Reply) step = new DosHandler.Done();
        switch (step) {
            case DosHandler.Done d -> mem.writeLong(ctx + 8, OP_NONE);
            case DosHandler.Reply r -> {
                mem.writeLong(packet + 12, r.res1());       // dp_Res1
                mem.writeLong(packet + 16, r.res2());       // dp_Res2
                int replyPort = mem.readLong(packet + 4);   // dp_Port
                mem.writeLong(packet + 4, port);
                mem.writeLong(ctx + 8, OP_REPLY);
                mem.writeLong(ctx + 12, replyPort);
                mem.writeLong(ctx + 16, mem.readLong(packet)); // dp_Link: the message
            }
            case DosHandler.Call c -> {
                int lib = c.library() == DosHandler.LIB_EXEC ? mem.readLong(4)
                        : mem.readLong(ctx + 52);
                mem.writeLong(ctx + 8, OP_CALL);
                mem.writeLong(ctx + 12, lib);
                mem.writeLong(ctx + 16, c.lvo());
                mem.writeLong(ctx + 20, c.d0());
                mem.writeLong(ctx + 24, c.d1());
                mem.writeLong(ctx + 28, 0);
                mem.writeLong(ctx + 32, 0);
                mem.writeLong(ctx + 36, c.a0());
                mem.writeLong(ctx + 40, c.a1());
                mem.writeLong(ctx + 44, 0);
            }
        }
    }

    // =========================================================================
    // ROM
    // =========================================================================

    private static byte[] loadRom() {
        try (InputStream in = AmijaBridge.class.getResourceAsStream("/bridge/bridge.rom")) {
            if (in == null) {
                System.err.println("[BRIDGE] Resource /bridge/bridge.rom not found: bridge disabled");
                return new byte[0];
            }
            byte[] rom = in.readAllBytes();
            int n = rom.length;
            if (n < 4 + 4 * SYMBOLS || rom[n - 4] != 'A' || rom[n - 3] != 'J' || rom[n - 2] != 'B'
                    || rom[n - 1] != 'R') {
                System.err.println("[BRIDGE] /bridge/bridge.rom has no symbol table: bridge disabled");
                return new byte[0];
            }
            return rom;
        } catch (IOException e) {
            System.err.println("[BRIDGE] Reading /bridge/bridge.rom failed: " + e.getMessage());
            return new byte[0];
        }
    }
}
