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

import io.github.zolfrik.amija.hardware.custom.cd.CddaPlayer;
import io.github.zolfrik.amija.hostfs.GuestMemory;
import io.github.zolfrik.amija.media.CdImage;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * The host side of {@code amijacd.device}, the exec device of the bridge board's CD-ROM
 * drive. The device's functions in the board ROM hand every call to this class through the
 * bridge's ports; a request is served at once, between two bus cycles.
 *
 * <p>It speaks the trackdisk commands (blocks of 2048 bytes, change count and state, change
 * interrupts, geometry, the NSD device query) and {@code HD_SCSICMD} with the commands of an
 * MMC CD-ROM drive: TEST UNIT READY, REQUEST SENSE, INQUIRY, READ CAPACITY, READ(6/10/12),
 * READ TOC, READ SUB-CHANNEL, MODE SENSE/SELECT (block length 2048 or 2352, audio volume),
 * PLAY AUDIO (10, 12, MSF, track/index), PAUSE/RESUME, STOP PLAY, START STOP UNIT and
 * PREVENT ALLOW MEDIUM REMOVAL. A disc change is reported as on a drive: a UNIT ATTENTION to
 * the next SCSI command, the change count, and the change interrupts, raised on the board's
 * PORTS line until the device's interrupt server has caused them.
 *
 * <p>Audio plays in emulated time through a {@link CddaPlayer}, mixed by Paula. The drive
 * ejects nothing on the Amiga's command: changing the disc is the host's job.
 */
public final class CdDevice {

    /** Size of the device base the ROM allocates (see {@link #initBase}). */
    public static final int BASE_SIZE = 108;

    private static final int LIB_OPENCNT = 32;
    private static final int BASE_INTERRUPT = 34;
    private static final int BASE_CAUSE = 56;
    private static final int BASE_COMMANDS = 60;

    // IORequest fields.
    private static final int IO_DEVICE = 20;
    private static final int IO_UNIT = 24;
    private static final int IO_COMMAND = 28;
    private static final int IO_FLAGS = 30;
    private static final int IO_ERROR = 31;
    private static final int IO_ACTUAL = 32;
    private static final int IO_LENGTH = 36;
    private static final int IO_DATA = 40;
    private static final int IO_OFFSET = 44;

    private static final int IOF_QUICK = 1;
    private static final int NT_MESSAGE = 5;

    private static final int IOERR_OPENFAIL = -1;
    private static final int IOERR_ABORTED = -2;
    private static final int IOERR_NOCMD = -3;
    private static final int IOERR_BADLENGTH = -4;
    private static final int IOERR_BADADDRESS = -5;
    private static final int TDERR_WRITEPROT = 28;
    private static final int TDERR_DISKCHANGED = 29;
    private static final int HFERR_BADSTATUS = 45;

    private static final int CMD_RESET = 1;
    private static final int CMD_READ = 2;
    private static final int CMD_WRITE = 3;
    private static final int CMD_UPDATE = 4;
    private static final int CMD_CLEAR = 5;
    private static final int CMD_STOP = 6;
    private static final int CMD_START = 7;
    private static final int CMD_FLUSH = 8;
    private static final int TD_MOTOR = 9;
    private static final int TD_SEEK = 10;
    private static final int TD_FORMAT = 11;
    private static final int TD_REMOVE = 12;
    private static final int TD_CHANGENUM = 13;
    private static final int TD_CHANGESTATE = 14;
    private static final int TD_PROTSTATUS = 15;
    private static final int TD_ADDCHANGEINT = 20;
    private static final int TD_REMCHANGEINT = 21;
    private static final int TD_GETGEOMETRY = 22;
    private static final int TD_EJECT = 23;
    private static final int HD_SCSICMD = 28;
    private static final int NSCMD_DEVICEQUERY = 0x4000;

    private static final int[] COMMANDS = {
        CMD_RESET, CMD_READ, CMD_WRITE, CMD_UPDATE, CMD_CLEAR, CMD_STOP, CMD_START, CMD_FLUSH,
        TD_MOTOR, TD_SEEK, TD_FORMAT, TD_REMOVE, TD_CHANGENUM, TD_CHANGESTATE, TD_PROTSTATUS,
        TD_ADDCHANGEINT, TD_REMCHANGEINT, TD_GETGEOMETRY, TD_EJECT, HD_SCSICMD,
        NSCMD_DEVICEQUERY
    };

    // SCSICmd fields.
    private static final int SCSI_DATA = 0;
    private static final int SCSI_LENGTH = 4;
    private static final int SCSI_ACTUAL = 8;
    private static final int SCSI_COMMAND = 12;
    private static final int SCSI_CMDLENGTH = 16;
    private static final int SCSI_CMDACTUAL = 18;
    private static final int SCSI_FLAGS = 20;
    private static final int SCSI_STATUS = 21;
    private static final int SCSI_SENSEDATA = 22;
    private static final int SCSI_SENSELENGTH = 26;
    private static final int SCSI_SENSEACTUAL = 28;
    private static final int SCSIF_AUTOSENSE = 2;

    private static final int STATUS_GOOD = 0;
    private static final int STATUS_CHECK = 2;

    private static final int SENSE_NONE = 0;
    private static final int SENSE_NOT_READY = 2;
    private static final int SENSE_MEDIUM_ERROR = 3;
    private static final int SENSE_ILLEGAL = 5;
    private static final int SENSE_UNIT_ATTENTION = 6;

    /** Most change interrupts held at once. */
    private static final int MAX_CHANGE_INTS = 16;

    private static final byte[] NO_BYTES = new byte[0];

    /** Opens the disc at a path. */
    public interface DiscOpener {
        CdImage open(String path) throws IOException;
    }

    private transient GuestMemory mem;
    private transient DiscOpener opener;
    private transient LongSupplier clock = () -> 0L;
    private transient boolean ntsc;
    private transient CdImage disc;
    private transient CddaPlayer player;
    private transient volatile long lastActivity;
    private transient final byte[] sector = new byte[2352];

    // State, written with the bridge's (see writeState).
    private String discPath;
    private int base;
    private int changeCount;
    private boolean motor;
    private boolean unitAttention;
    private int senseKey;
    private int senseAsc;
    private int senseAscq;
    private int blockLength = 2048;
    private int volumeLeft = 255;
    private int volumeRight = 255;
    private int removeInt;
    private final int[] changeInts = new int[MAX_CHANGE_INTS];
    private int changeIntCount;
    private final int[] causes = new int[MAX_CHANGE_INTS + 1];
    private int causeCount;

    void setMemory(GuestMemory mem) {
        this.mem = mem;
    }

    public void setOpener(DiscOpener opener) {
        this.opener = opener;
    }

    /** The clock of the audio (units of 1/512 colour clock) and the video standard. */
    void setClock(LongSupplier unitsClock, boolean ntsc) {
        this.clock = unitsClock;
        if (this.ntsc != ntsc) {
            this.ntsc = ntsc;
            newPlayer();
        }
    }

    /** The disc the drive holds at power-on ({@code null}: empty). */
    public void insertAtPowerOn(String path) {
        openDisc(path);
    }

    public String discPath() {
        return discPath;
    }

    public CddaPlayer player() {
        return player;
    }

    /**
     * The host changes the disc ({@code path} null empties the drive). A disc taken out and
     * one put in are two changes, each counted and each raising the change interrupts.
     */
    public void changeDisc(String path) {
        if (java.util.Objects.equals(path, discPath)) return;
        if (discPath != null) {
            openDisc(null);
            changed();
        }
        if (path != null) {
            openDisc(path);
            if (disc != null) changed();
        }
    }

    private void changed() {
        changeCount++;
        unitAttention = disc != null;
        if (removeInt != 0) queueCause(removeInt);
        for (int i = 0; i < changeIntCount; i++) queueCause(mem.readLong(changeInts[i] + IO_DATA));
    }

    private void queueCause(int interrupt) {
        if (interrupt == 0) return;
        for (int i = 0; i < causeCount; i++) if (causes[i] == interrupt) return;
        if (causeCount < causes.length) causes[causeCount++] = interrupt;
    }

    private void openDisc(String path) {
        if (player != null) player.stop();
        if (disc != null) {
            try {
                disc.close();
            } catch (IOException e) {
                // Nothing to do: the image is no longer used.
            }
        }
        disc = null;
        discPath = null;
        if (path != null && opener != null) {
            try {
                disc = opener.open(path);
                discPath = path;
            } catch (IOException e) {
                System.err.println("[CDROM] Cannot open " + path + ": " + e.getMessage());
            }
        }
        newPlayer();
    }

    private void newPlayer() {
        if (player != null) player.stop();
        player = disc == null ? null : new CddaPlayer(disc, new CddaPlayer.Listener() {
            @Override public void status(int status) { }
            @Override public void subcode(byte[] interleaved) { }
        }, ntsc);
    }

    // =========================================================================
    // The PORTS line and the audio output
    // =========================================================================

    /** True while change interrupts wait to be caused. */
    public boolean interruptPending() {
        return causeCount > 0;
    }

    public boolean ledLit() {
        return (player != null && player.playing())
                || System.nanoTime() - lastActivity < 150_000_000L;
    }

    /** Plays the drive's audio up to the present instant. */
    public void syncAudio() {
        if (player != null) player.advanceTo(clock.getAsLong());
    }

    public short audioLeft() {
        return player == null ? 0 : (short) (player.left() * volumeLeft / 255);
    }

    public short audioRight() {
        return player == null ? 0 : (short) (player.right() * volumeRight / 255);
    }

    // =========================================================================
    // The device's functions
    // =========================================================================

    /**
     * The ROM made the device base: names, version, the interrupt server and the list of
     * commands for the NSD query.
     */
    void initBase(int base, int name, int idString, int server) {
        this.base = base;
        mem.writeByte(base + 8, 3);                       // ln_Type = NT_DEVICE
        mem.writeLong(base + 10, name);                   // ln_Name
        mem.writeByte(base + 14, 6);                      // LIBF_CHANGED | LIBF_SUMUSED
        mem.writeWord(base + 20, 1);                      // lib_Version
        mem.writeWord(base + 22, 0);                      // lib_Revision
        mem.writeLong(base + 24, idString);               // lib_IdString
        int is = base + BASE_INTERRUPT;
        mem.writeByte(is + 8, 2);                         // NT_INTERRUPT
        mem.writeByte(is + 9, 0);
        mem.writeLong(is + 10, name);
        mem.writeLong(is + 14, base);                     // is_Data
        mem.writeLong(is + 18, server);                   // is_Code
        for (int i = 0; i < COMMANDS.length; i++) mem.writeWord(base + BASE_COMMANDS + 2 * i, COMMANDS[i]);
        mem.writeWord(base + BASE_COMMANDS + 2 * COMMANDS.length, 0);
    }

    void open(int io, int unit) {
        if (unit != 0) {
            mem.writeByte(io + IO_ERROR, IOERR_OPENFAIL);
            return;
        }
        mem.writeLong(io + IO_UNIT, base + BASE_INTERRUPT);
        mem.writeByte(io + IO_ERROR, 0);
        mem.writeWord(base + LIB_OPENCNT, mem.readWord(base + LIB_OPENCNT) + 1);
    }

    void close(int io) {
        dropChangeInt(io);
        mem.writeLong(io + IO_DEVICE, -1);
        mem.writeLong(io + IO_UNIT, -1);
        mem.writeWord(base + LIB_OPENCNT, Math.max(0, mem.readWord(base + LIB_OPENCNT) - 1));
    }

    /** The next interrupt to cause, written to the device base; false when none is left. */
    boolean nextCause() {
        if (causeCount == 0) return false;
        mem.writeLong(base + BASE_CAUSE, causes[0]);
        System.arraycopy(causes, 1, causes, 0, --causeCount);
        return true;
    }

    /** AbortIO: true when the request was held and is now to be replied, aborted. */
    boolean abort(int io) {
        if (!dropChangeInt(io)) return false;
        mem.writeByte(io + IO_ERROR, IOERR_ABORTED);
        return true;
    }

    private boolean dropChangeInt(int io) {
        for (int i = 0; i < changeIntCount; i++) {
            if (changeInts[i] == io) {
                System.arraycopy(changeInts, i + 1, changeInts, i, --changeIntCount - i);
                return true;
            }
        }
        return false;
    }

    /**
     * BeginIO: serves the request. True when the ROM is to reply it (it was not quick); a
     * request the device holds (a change interrupt) is left without its quick flag.
     */
    boolean beginIo(int io) {
        int cmd = mem.readWord(io + IO_COMMAND);
        int error = 0;
        int actual = 0;
        int length = mem.readLong(io + IO_LENGTH);
        int data = mem.readLong(io + IO_DATA);
        switch (cmd) {
            case CMD_READ -> {
                if (disc == null) {
                    error = TDERR_DISKCHANGED;
                } else {
                    int r = readBytes(mem.readLong(io + IO_OFFSET) & 0xFFFFFFFFL, length, data);
                    if (r < 0) error = IOERR_BADADDRESS;
                    else actual = r;
                }
            }
            case CMD_WRITE, TD_FORMAT -> error = disc == null ? TDERR_DISKCHANGED : TDERR_WRITEPROT;
            case CMD_RESET, CMD_UPDATE, CMD_CLEAR, CMD_STOP, CMD_START, CMD_FLUSH, TD_SEEK -> { }
            case TD_MOTOR -> {
                actual = motor ? 1 : 0;
                motor = length != 0;
            }
            case TD_REMOVE -> removeInt = data;
            case TD_CHANGENUM -> actual = changeCount;
            case TD_CHANGESTATE -> actual = disc == null ? 1 : 0;
            case TD_PROTSTATUS -> {
                if (disc == null) error = TDERR_DISKCHANGED;
                else actual = 1;
            }
            case TD_ADDCHANGEINT -> {
                if (changeIntCount == MAX_CHANGE_INTS) {
                    error = IOERR_NOCMD;
                } else {
                    changeInts[changeIntCount++] = io;
                    mem.writeByte(io + IO_FLAGS, mem.readByte(io + IO_FLAGS) & ~IOF_QUICK);
                    mem.writeByte(io + 8, NT_MESSAGE);
                    mem.writeByte(io + IO_ERROR, 0);
                    return false;
                }
            }
            case TD_REMCHANGEINT -> {
                for (int i = 0; i < changeIntCount; i++) {
                    if (mem.readLong(changeInts[i] + IO_DATA) == data) {
                        System.arraycopy(changeInts, i + 1, changeInts, i, --changeIntCount - i);
                        break;
                    }
                }
            }
            case TD_GETGEOMETRY -> {
                if (disc == null) {
                    error = TDERR_DISKCHANGED;
                } else if (length < 32) {
                    error = IOERR_BADLENGTH;
                } else {
                    int blocks = disc.leadOut();
                    mem.writeLong(data, 2048);                 // dg_SectorSize
                    mem.writeLong(data + 4, blocks);           // dg_TotalSectors
                    mem.writeLong(data + 8, blocks);           // dg_Cylinders
                    mem.writeLong(data + 12, 1);               // dg_CylSectors
                    mem.writeLong(data + 16, 1);               // dg_Heads
                    mem.writeLong(data + 20, 1);               // dg_TrackSectors
                    mem.writeLong(data + 24, 1);               // dg_BufMemType = MEMF_PUBLIC
                    mem.writeByte(data + 28, 5);               // DG_CDROM
                    mem.writeByte(data + 29, 1);               // DGF_REMOVABLE
                    mem.writeWord(data + 30, 0);
                    actual = 32;
                }
            }
            case TD_EJECT -> { }
            case HD_SCSICMD -> error = scsi(data);
            case NSCMD_DEVICEQUERY -> {
                if (length < 16) {
                    error = IOERR_BADLENGTH;
                } else {
                    mem.writeLong(data, 0);                    // DevQueryFormat
                    mem.writeLong(data + 4, 16);               // SizeAvailable
                    mem.writeWord(data + 8, 5);                // NSDEVTYPE_TRACKDISK
                    mem.writeWord(data + 10, 0);
                    mem.writeLong(data + 12, base + BASE_COMMANDS);
                    actual = 16;
                }
            }
            default -> error = IOERR_NOCMD;
        }
        mem.writeByte(io + IO_ERROR, error);
        mem.writeLong(io + IO_ACTUAL, actual);
        return (mem.readByte(io + IO_FLAGS) & IOF_QUICK) == 0;
    }

    /** Reads {@code length} bytes from byte {@code offset} of the data blocks; -1 past the disc. */
    private int readBytes(long offset, int length, int to) {
        lastActivity = System.nanoTime();
        int done = 0;
        while (done < length) {
            long at = offset + done;
            int lsn = (int) (at / 2048);
            int in = (int) (at % 2048);
            if (!userData(lsn)) return -1;
            int n = Math.min(2048 - in, length - done);
            mem.writeBlock(to + done, sector, in, n);
            done += n;
        }
        return done;
    }

    private boolean userData(int lsn) {
        try {
            return lsn >= 0 && lsn < disc.leadOut() && disc.readUserData(lsn, sector, 0);
        } catch (IOException e) {
            return false;
        }
    }

    // =========================================================================
    // SCSI
    // =========================================================================

    private int scsi(int cmd) {
        int cdbAddr = mem.readLong(cmd + SCSI_COMMAND);
        int cdbLength = Math.min(16, mem.readWord(cmd + SCSI_CMDLENGTH));
        byte[] cdb = new byte[16];
        mem.readBlock(cdbAddr, cdb, 0, cdbLength);
        int dataAddr = mem.readLong(cmd + SCSI_DATA);
        int dataLength = mem.readLong(cmd + SCSI_LENGTH);
        mem.writeWord(cmd + SCSI_CMDACTUAL, cdbLength);
        mem.writeLong(cmd + SCSI_ACTUAL, 0);
        mem.writeWord(cmd + SCSI_SENSEACTUAL, 0);

        byte[] out = execute(cdb, dataAddr, dataLength);
        if (out == null) {
            mem.writeByte(cmd + SCSI_STATUS, STATUS_CHECK);
            if ((mem.readByte(cmd + SCSI_FLAGS) & SCSIF_AUTOSENSE) != 0) {
                byte[] sense = takeSense();
                int n = Math.min(sense.length, mem.readWord(cmd + SCSI_SENSELENGTH));
                mem.writeBlock(mem.readLong(cmd + SCSI_SENSEDATA), sense, 0, n);
                mem.writeWord(cmd + SCSI_SENSEACTUAL, n);
            }
            return HFERR_BADSTATUS;
        }
        int n = Math.min(out.length, dataLength);
        if (n > 0) mem.writeBlock(dataAddr, out, 0, n);
        if (out != NO_BYTES || n > 0) mem.writeLong(cmd + SCSI_ACTUAL, n);
        mem.writeByte(cmd + SCSI_STATUS, STATUS_GOOD);
        return 0;
    }

    /** Fails the command: CHECK CONDITION with this sense; returns null. */
    private byte[] check(int key, int asc, int ascq) {
        senseKey = key;
        senseAsc = asc;
        senseAscq = ascq;
        return null;
    }

    private byte[] takeSense() {
        byte[] s = new byte[18];
        s[0] = (byte) 0x70;
        s[2] = (byte) senseKey;
        s[7] = 10;
        s[12] = (byte) senseAsc;
        s[13] = (byte) senseAscq;
        senseKey = SENSE_NONE;
        senseAsc = 0;
        senseAscq = 0;
        return s;
    }

    /** Runs a command: the data it returns (possibly none), or null for CHECK CONDITION. */
    private byte[] execute(byte[] cdb, int dataAddr, int dataLength) {
        int op = cdb[0] & 0xFF;
        if (op == 0x03) return takeSense();                                 // REQUEST SENSE
        if (op == 0x12) return inquiry(cdb);
        if (unitAttention) {
            unitAttention = false;
            return check(SENSE_UNIT_ATTENTION, 0x28, 0);
        }
        senseKey = SENSE_NONE;
        senseAsc = 0;
        senseAscq = 0;
        switch (op) {
            case 0x00:                                                      // TEST UNIT READY
                return disc == null ? noMedium() : NO_BYTES;
            case 0x1B:                                                      // START STOP UNIT
            case 0x1E:                                                      // PREVENT ALLOW
            case 0x2B:                                                      // SEEK(10)
                return NO_BYTES;
            case 0x15:                                                      // MODE SELECT(6)
                return modeSelect(dataAddr, dataLength, 4, dataLength >= 4 ? mem.readByte(dataAddr + 3) : 0);
            case 0x55:                                                      // MODE SELECT(10)
                return modeSelect(dataAddr, dataLength, 8,
                        dataLength >= 8 ? mem.readWord(dataAddr + 6) : 0);
            case 0x1A:                                                      // MODE SENSE(6)
                return modeSense(cdb[2] & 0x3F, (cdb[1] & 8) != 0, false, cdb[4] & 0xFF);
            case 0x5A:                                                      // MODE SENSE(10)
                return modeSense(cdb[2] & 0x3F, (cdb[1] & 8) != 0, true, be16(cdb, 7));
            default:
                break;
        }
        if (disc == null) return noMedium();
        switch (op) {
            case 0x25:                                                      // READ CAPACITY
                return readCapacity();
            case 0x08:                                                      // READ(6)
                return read(((cdb[1] & 0x1F) << 16) | be16(cdb, 2),
                        (cdb[4] & 0xFF) == 0 ? 256 : cdb[4] & 0xFF);
            case 0x28:                                                      // READ(10)
                return read(be32(cdb, 2), be16(cdb, 7));
            case 0xA8:                                                      // READ(12)
                return read(be32(cdb, 2), be32(cdb, 6));
            case 0x43:                                                      // READ TOC
                return readToc(cdb);
            case 0x42:                                                      // READ SUB-CHANNEL
                return readSubChannel(cdb);
            case 0x45:                                                      // PLAY AUDIO(10)
                return playLength(be32(cdb, 2), be16(cdb, 7));
            case 0xA5:                                                      // PLAY AUDIO(12)
                return playLength(be32(cdb, 2), be32(cdb, 6));
            case 0x47:                                                      // PLAY AUDIO MSF
                return play(msf(cdb, 3), msf(cdb, 6));
            case 0x48:                                                      // PLAY TRACK INDEX
                return playTracks(cdb[4] & 0xFF, cdb[7] & 0xFF);
            case 0x4B:                                                      // PAUSE/RESUME
                return pauseResume((cdb[8] & 1) != 0);
            case 0x4E:                                                      // STOP PLAY/SCAN
                player.stop();
                return NO_BYTES;
            default:
                return check(SENSE_ILLEGAL, 0x20, 0);
        }
    }

    private byte[] noMedium() {
        return check(SENSE_NOT_READY, 0x3A, 0);
    }

    private static byte[] inquiry(byte[] cdb) {
        byte[] r = new byte[36];
        r[0] = 5;                       // CD-ROM
        r[1] = (byte) 0x80;             // removable
        r[2] = 2;
        r[3] = 2;
        r[4] = 31;
        put(r, 8, "AmiJa   ");
        put(r, 16, "CD-ROM          ");
        put(r, 32, "1.0 ");
        return r;
    }

    private static void put(byte[] b, int at, String s) {
        for (int i = 0; i < s.length(); i++) b[at + i] = (byte) s.charAt(i);
    }

    private byte[] readCapacity() {
        byte[] r = new byte[8];
        putBe32(r, 0, disc.leadOut() - 1);
        putBe32(r, 4, blockLength);
        return r;
    }

    private byte[] read(int lba, int blocks) {
        lastActivity = System.nanoTime();
        if (lba < 0 || blocks < 0 || (long) lba + blocks > disc.leadOut()) {
            return check(SENSE_ILLEGAL, 0x21, 0);
        }
        byte[] out = new byte[blocks * blockLength];
        for (int i = 0; i < blocks; i++) {
            if (blockLength == 2352) {
                try {
                    if (!disc.readRaw(lba + i, sector)) return check(SENSE_MEDIUM_ERROR, 0x11, 0);
                } catch (IOException e) {
                    return check(SENSE_MEDIUM_ERROR, 0x11, 0);
                }
                System.arraycopy(sector, 0, out, i * 2352, 2352);
            } else {
                CdImage.Track t = disc.trackAt(lba + i);
                if (t == null || !t.isData()) return check(SENSE_ILLEGAL, 0x64, 0);
                if (!userData(lba + i)) return check(SENSE_MEDIUM_ERROR, 0x11, 0);
                System.arraycopy(sector, 0, out, i * 2048, 2048);
            }
        }
        return out;
    }

    private byte[] readToc(byte[] cdb) {
        boolean msf = (cdb[1] & 2) != 0;
        int format = cdb[2] & 0x0F;
        if (format == 0) format = (cdb[9] & 0xC0) >> 6;
        int alloc = be16(cdb, 7);
        List<CdImage.Track> tracks = disc.tracks();
        int first = tracks.get(0).number;
        int last = tracks.get(tracks.size() - 1).number;
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        b.write(0);
        b.write(0);
        if (format == 1) {                              // session information
            b.write(1);
            b.write(1);
            descriptor(b, tracks.get(0).adr, tracks.get(0).ctrl, first, tracks.get(0).address, msf);
        } else if (format == 0) {
            int start = cdb[6] & 0xFF;
            b.write(first);
            b.write(last);
            if (start != 0xAA) {
                for (CdImage.Track t : tracks) {
                    if (t.number >= start) descriptor(b, t.adr, t.ctrl, t.number, t.address, msf);
                }
            }
            CdImage.Track lt = tracks.get(tracks.size() - 1);
            descriptor(b, 1, lt.ctrl, 0xAA, disc.leadOut(), msf);
        } else {
            return check(SENSE_ILLEGAL, 0x24, 0);
        }
        byte[] r = b.toByteArray();
        r[0] = (byte) ((r.length - 2) >> 8);
        r[1] = (byte) (r.length - 2);
        return alloc < r.length ? java.util.Arrays.copyOf(r, alloc) : r;
    }

    private static void descriptor(java.io.ByteArrayOutputStream b, int adr, int ctrl, int track,
                                   int lsn, boolean msf) {
        b.write(0);
        b.write((adr << 4) | ctrl);
        b.write(track);
        b.write(0);
        byte[] a = new byte[4];
        address(a, 0, lsn, msf);
        b.write(a, 0, 4);
    }

    private static void address(byte[] b, int at, int lsn, boolean msf) {
        if (msf) {
            int f = lsn + 150;
            b[at] = 0;
            b[at + 1] = (byte) (f / (60 * 75));
            b[at + 2] = (byte) (f / 75 % 60);
            b[at + 3] = (byte) (f % 75);
        } else {
            putBe32(b, at, lsn);
        }
    }

    private byte[] readSubChannel(byte[] cdb) {
        boolean msf = (cdb[1] & 2) != 0;
        boolean subQ = (cdb[2] & 0x40) != 0;
        int format = cdb[3] & 0xFF;
        int alloc = be16(cdb, 7);
        syncAudio();
        int status = player.takeQStatus();
        byte[] r;
        if (!subQ) {
            r = new byte[4];
        } else if (format == 1) {
            r = new byte[16];
            int pos = Math.max(0, player.playedPosition());
            CdImage.Track t = disc.trackAt(pos);
            r[4] = 1;
            address(r, 8, pos, msf);
            if (t != null) {
                int rel = pos - t.address;
                r[5] = (byte) ((1 << 4) | t.ctrl);
                r[6] = (byte) t.number;
                r[7] = (byte) (rel < 0 ? 0 : 1);
                if (msf) {
                    int d = Math.abs(rel);
                    r[13] = (byte) (d / (60 * 75));
                    r[14] = (byte) (d / 75 % 60);
                    r[15] = (byte) (d % 75);
                } else {
                    putBe32(r, 12, rel);
                }
            }
        } else if (format == 2 || format == 3) {
            r = new byte[24];
            r[4] = (byte) format;
        } else {
            return check(SENSE_ILLEGAL, 0x24, 0);
        }
        r[1] = (byte) status;
        r[2] = (byte) ((r.length - 4) >> 8);
        r[3] = (byte) (r.length - 4);
        return alloc < r.length ? java.util.Arrays.copyOf(r, alloc) : r;
    }

    private byte[] playLength(int lba, int length) {
        if (length == 0) return NO_BYTES;
        return play(lba, lba + length);
    }

    private byte[] playTracks(int firstTrack, int lastTrack) {
        List<CdImage.Track> tracks = disc.tracks();
        int start = -1;
        int end = disc.leadOut();
        for (int i = 0; i < tracks.size(); i++) {
            CdImage.Track t = tracks.get(i);
            if (start < 0 && t.number >= firstTrack) start = t.address;
            if (t.number > lastTrack) {
                end = t.address;
                break;
            }
        }
        if (start < 0) return check(SENSE_ILLEGAL, 0x24, 0);
        return play(start, end);
    }

    private byte[] play(int start, int end) {
        if (start < 0 || end > disc.leadOut() || start >= end) return check(SENSE_ILLEGAL, 0x21, 0);
        syncAudio();
        if (!player.play(start, end, clock.getAsLong())) return check(SENSE_ILLEGAL, 0x64, 0);
        return NO_BYTES;
    }

    private byte[] pauseResume(boolean resume) {
        syncAudio();
        player.hold(!resume, clock.getAsLong());
        return NO_BYTES;
    }

    /** The audio control page (0x0E) and the block descriptor. */
    private byte[] modeSense(int page, boolean noBlockDescriptor, boolean ten, int alloc) {
        byte[] p = new byte[16];
        p[0] = 0x0E;
        p[1] = 14;
        p[2] = 4;                                   // immediate
        p[8] = 1;
        p[9] = (byte) volumeLeft;
        p[10] = 2;
        p[11] = (byte) volumeRight;
        boolean wantAudio = page == 0x0E || page == 0x3F;
        if (!wantAudio && page != 0) return check(SENSE_ILLEGAL, 0x24, 0);
        int header = ten ? 8 : 4;
        int descriptor = noBlockDescriptor ? 0 : 8;
        int pages = wantAudio ? p.length : 0;
        byte[] r = new byte[header + descriptor + pages];
        int length = r.length - (ten ? 2 : 1);
        if (ten) {
            r[0] = (byte) (length >> 8);
            r[1] = (byte) length;
            r[7] = (byte) descriptor;
        } else {
            r[0] = (byte) length;
            r[2] = (byte) 0x80;                     // write protected
            r[3] = (byte) descriptor;
        }
        if (ten) r[3] = (byte) 0x80;
        if (descriptor > 0) {
            putBe32(r, header, disc == null ? 0 : disc.leadOut());
            r[header] = 0;                          // density code
            putBe32(r, header + 4, blockLength);
            r[header + 4] = 0;
        }
        if (wantAudio) System.arraycopy(p, 0, r, header + descriptor, p.length);
        return alloc < r.length ? java.util.Arrays.copyOf(r, alloc) : r;
    }

    private byte[] modeSelect(int data, int length, int header, int descriptorLength) {
        int at = header;
        if (descriptorLength >= 8 && length >= header + 8) {
            int block = mem.readLong(data + header + 4) & 0xFFFFFF;
            if (block != 2048 && block != 2352) return check(SENSE_ILLEGAL, 0x26, 0);
            blockLength = block;
        }
        at += descriptorLength;
        while (at + 2 <= length) {
            int page = mem.readByte(data + at) & 0x3F;
            int pageLength = mem.readByte(data + at + 1);
            if (page == 0x0E && pageLength >= 10) {
                volumeLeft = mem.readByte(data + at + 9);
                volumeRight = mem.readByte(data + at + 11);
            }
            at += 2 + pageLength;
        }
        return NO_BYTES;
    }

    private static int msf(byte[] b, int at) {
        return ((b[at] & 0xFF) * 60 + (b[at + 1] & 0xFF)) * 75 + (b[at + 2] & 0xFF) - 150;
    }

    private static int be16(byte[] b, int at) {
        return ((b[at] & 0xFF) << 8) | (b[at + 1] & 0xFF);
    }

    private static int be32(byte[] b, int at) {
        return ((b[at] & 0xFF) << 24) | ((b[at + 1] & 0xFF) << 16)
                | ((b[at + 2] & 0xFF) << 8) | (b[at + 3] & 0xFF);
    }

    private static void putBe32(byte[] b, int at, int v) {
        b[at] = (byte) (v >>> 24);
        b[at + 1] = (byte) (v >>> 16);
        b[at + 2] = (byte) (v >>> 8);
        b[at + 3] = (byte) v;
    }

    // =========================================================================
    // State
    // =========================================================================

    void writeState(DataOutputStream out) throws IOException {
        out.writeUTF(discPath == null ? "\0" : discPath);
        out.writeInt(base);
        out.writeInt(changeCount);
        out.writeBoolean(motor);
        out.writeBoolean(unitAttention);
        out.writeInt(senseKey);
        out.writeInt(senseAsc);
        out.writeInt(senseAscq);
        out.writeInt(blockLength);
        out.writeInt(volumeLeft);
        out.writeInt(volumeRight);
        out.writeInt(removeInt);
        out.writeInt(changeIntCount);
        for (int i = 0; i < changeIntCount; i++) out.writeInt(changeInts[i]);
        out.writeInt(causeCount);
        for (int i = 0; i < causeCount; i++) out.writeInt(causes[i]);
    }

    /**
     * Restores the state; a disc other than the one in the drive is opened again. The player
     * starts afresh, since the instants it kept belong to the clock of the machine left behind
     * (a play that was running does not resume).
     */
    void readState(DataInputStream in) throws IOException {
        String path = in.readUTF();
        if ("\0".equals(path)) path = null;
        if (!java.util.Objects.equals(path, discPath)) openDisc(path);
        else if (player != null) player.reset();
        base = in.readInt();
        changeCount = in.readInt();
        motor = in.readBoolean();
        unitAttention = in.readBoolean();
        senseKey = in.readInt();
        senseAsc = in.readInt();
        senseAscq = in.readInt();
        blockLength = in.readInt();
        volumeLeft = in.readInt();
        volumeRight = in.readInt();
        removeInt = in.readInt();
        changeIntCount = in.readInt();
        for (int i = 0; i < changeIntCount; i++) changeInts[i] = in.readInt();
        causeCount = in.readInt();
        for (int i = 0; i < causeCount; i++) causes[i] = in.readInt();
    }

    /** Back to power-on: the disc stays, nothing else does. */
    void reset() {
        if (player != null) player.reset();
        base = 0;
        motor = false;
        unitAttention = false;
        senseKey = SENSE_NONE;
        senseAsc = 0;
        senseAscq = 0;
        blockLength = 2048;
        volumeLeft = 255;
        volumeRight = 255;
        removeInt = 0;
        changeIntCount = 0;
        causeCount = 0;
    }
}
