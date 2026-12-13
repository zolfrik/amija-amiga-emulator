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

package io.github.zolfrik.amija.memory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Puts the monitor file of the AmiJa graphics board in {@code DEVS:Monitors} of every
 * volume that has Picasso96 installed and lacks it: {@code Devs/Monitors/AmiJa}, a copy of
 * the Picasso96 monitor program found on the same volume, and {@code AmiJa.info}, an icon
 * of AmiJa's own carrying {@code BOARDTYPE=AmiJa}. The startup sequence then runs it like
 * any monitor and Picasso96 finds the board. Nothing is written on a volume that already has
 * an {@code AmiJa} monitor, has no Picasso96 or no monitor program to copy.
 *
 * <p>Runs with the Amiga stopped or just reset, when no filesystem of the Amiga holds the
 * volume.
 */
public final class RtgMonitorInstaller {

    static final String RTG_LIBRARY = "Libs/Picasso96/rtg.library";
    static final String MONITORS = "Devs/Monitors";
    static final String NAME = "AmiJa";
    static final String TOOL_TYPE = "BOARDTYPE=AmiJa";
    /** Directories searched for a Picasso96 monitor program, in order. */
    static final String[] TEMPLATE_DIRS = {"Devs/Monitors", "Storage/Monitors"};
    private static final byte[] SIGNATURE = "$VER: Picasso96 ".getBytes(StandardCharsets.ISO_8859_1);

    private RtgMonitorInstaller() {
    }

    /** Every OFS/FFS partition of a writable hard file. */
    public static void install(HardFile hf) {
        if (hf.readOnly()) return;
        boolean wrote = false;
        for (int i = 0; i < hf.numPartitions(); i++) {
            HardFile.Partition p = hf.partition(i);
            AmigaDosVolume v;
            try {
                v = AmigaDosVolume.open(hf, p);
            } catch (IOException | RuntimeException e) {
                continue;   // not a filesystem this class edits
            }
            try {
                wrote |= install(v, hf.path() + " " + p.name);
            } catch (IOException | RuntimeException e) {
                System.err.println("[RTG] " + hf.path() + " " + p.name + ": monitor not installed ("
                        + e.getMessage() + ")");
            }
        }
        if (wrote) hf.flush();
    }

    /** One volume; true when the files were written. */
    static boolean install(AmigaDosVolume v, String where) throws IOException {
        if (v.find(RTG_LIBRARY) < 0) return false;
        int monitors = v.find(MONITORS);
        if (monitors < 0 || !v.isDirectory(monitors)) return false;
        if (v.find(MONITORS + "/" + NAME) >= 0) return false;
        byte[] program = null;
        for (String dir : TEMPLATE_DIRS) {
            int d = v.find(dir);
            if (d < 0 || !v.isDirectory(d)) continue;
            for (String name : v.list(d)) {
                if (name.toLowerCase().endsWith(".info")) continue;
                int f = v.find(dir + "/" + name);
                if (f < 0 || !v.isFile(f)) continue;
                byte[] data = v.readFile(f);
                if (isMonitorProgram(data)) {
                    program = data;
                    break;
                }
            }
            if (program != null) break;
        }
        if (program == null) {
            System.out.println("[RTG] " + where + ": Picasso96 installed but no monitor program to copy");
            return false;
        }
        if (!v.bitmapValid()) {
            System.out.println("[RTG] " + where + ": volume not validated, monitor not installed yet");
            return false;
        }
        v.addFile(monitors, NAME, program);
        if (v.find(MONITORS + "/" + NAME + ".info") < 0) {
            v.addFile(monitors, NAME + ".info", icon());
        }
        System.out.println("[RTG] " + where + ": installed " + MONITORS + "/" + NAME);
        return true;
    }

    /** A writable host folder. */
    public static void install(Path root) {
        try {
            Path lib = resolve(root, RTG_LIBRARY);
            Path monitors = resolve(root, MONITORS);
            if (lib == null || !Files.isRegularFile(lib) || monitors == null || !Files.isDirectory(monitors)) {
                return;
            }
            if (resolve(monitors, NAME) != null) return;
            byte[] program = null;
            for (String dir : TEMPLATE_DIRS) {
                Path d = resolve(root, dir);
                if (d == null || !Files.isDirectory(d)) continue;
                for (Path f : sorted(d)) {
                    if (f.getFileName().toString().toLowerCase().endsWith(".info")) continue;
                    if (!Files.isRegularFile(f) || Files.size(f) > 1 << 20) continue;
                    byte[] data = Files.readAllBytes(f);
                    if (isMonitorProgram(data)) {
                        program = data;
                        break;
                    }
                }
                if (program != null) break;
            }
            if (program == null) {
                System.out.println("[RTG] " + root + ": Picasso96 installed but no monitor program to copy");
                return;
            }
            Files.write(monitors.resolve(NAME), program);
            if (resolve(monitors, NAME + ".info") == null) {
                Files.write(monitors.resolve(NAME + ".info"), icon());
            }
            System.out.println("[RTG] " + root + ": installed " + MONITORS + "/" + NAME);
        } catch (IOException | RuntimeException e) {
            System.err.println("[RTG] " + root + ": monitor not installed (" + e.getMessage() + ")");
        }
    }

    /** An executable carrying the Picasso96 monitor's version string. */
    static boolean isMonitorProgram(byte[] data) {
        if (data.length < 32 || data[0] != 0 || data[1] != 0 || data[2] != 3 || (data[3] & 0xFF) != 0xF3) {
            return false;
        }
        outer:
        for (int i = 0; i + SIGNATURE.length <= data.length; i++) {
            for (int j = 0; j < SIGNATURE.length; j++) {
                if (data[i + j] != SIGNATURE[j]) continue outer;
            }
            return true;
        }
        return false;
    }

    /** {@code path} below {@code root} with each name matched ignoring case; null if absent. */
    private static Path resolve(Path root, String path) throws IOException {
        Path at = root;
        for (String part : path.split("/")) {
            Path exact = at.resolve(part);
            if (Files.exists(exact)) {
                at = exact;
                continue;
            }
            if (!Files.isDirectory(at)) return null;
            Path match = null;
            for (Path p : sorted(at)) {
                if (p.getFileName().toString().equalsIgnoreCase(part)) {
                    match = p;
                    break;
                }
            }
            if (match == null) return null;
            at = match;
        }
        return at;
    }

    private static List<Path> sorted(Path dir) throws IOException {
        List<Path> out = new ArrayList<>();
        try (DirectoryStream<Path> s = Files.newDirectoryStream(dir)) {
            for (Path p : s) out.add(p);
        }
        out.sort(null);
        return out;
    }

    // =========================================================================
    // The icon
    // =========================================================================

    /** A monitor drawn in four Workbench colours: 0 grey, 1 black, 2 white, 3 blue. */
    private static final String[] PICTURE = {
            "..1111111111111111111111111111..",
            ".122222222222222222222222222221.",
            ".121111111111111111111111111121.",
            ".121333333333333333333333333121.",
            ".121333333333333333333333333121.",
            ".121332222333333333333333333121.",
            ".121332222333333333333333333121.",
            ".121333333333333333333333333121.",
            ".121333333333333333333333333121.",
            ".121333333333333333333333333121.",
            ".121111111111111111111111111121.",
            ".122222222222222222222222222221.",
            "..1111111111111111111111111111..",
            "............12222222............",
            ".........11111111111111.........",
            ".........12222222222221.........",
            ".........11111111111111.........",
    };

    /** The icon of the monitor file: a tool with one tool type, no position, own picture. */
    static byte[] icon() {
        int w = PICTURE[0].length();
        int h = PICTURE.length;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // DiskObject
        w16(out, 0xE310);        // do_Magic
        w16(out, 1);             // do_Version
        // Gadget
        w32(out, 0);             // NextGadget
        w16(out, 0);             // LeftEdge
        w16(out, 0);             // TopEdge
        w16(out, w);             // Width
        w16(out, h + 1);         // Height
        w16(out, 4);             // Flags: GADGIMAGE, highlight by complement
        w16(out, 3);             // Activation: RELVERIFY | GADGIMMEDIATE
        w16(out, 1);             // GadgetType: BOOLGADGET
        w32(out, 1);             // GadgetRender: an image follows
        w32(out, 0);             // SelectRender
        w32(out, 0);             // GadgetText
        w32(out, 0);             // MutualExclude
        w32(out, 0);             // SpecialInfo
        w16(out, 0);             // GadgetID
        w32(out, 1);             // UserData: icon revision 1
        out.write(3);            // do_Type: WBTOOL
        out.write(0);
        w32(out, 0);             // do_DefaultTool
        w32(out, 1);             // do_ToolTypes: an array follows
        w32(out, 0x80000000);    // do_CurrentX: NO_ICON_POSITION
        w32(out, 0x80000000);    // do_CurrentY
        w32(out, 0);             // do_DrawerData
        w32(out, 0);             // do_ToolWindow
        w32(out, 4096);          // do_StackSize
        // Image
        w16(out, 0);             // LeftEdge
        w16(out, 0);             // TopEdge
        w16(out, w);
        w16(out, h);
        w16(out, 2);             // Depth
        w32(out, 1);             // ImageData
        out.write(3);            // PlanePick
        out.write(0);            // PlaneOnOff
        w32(out, 0);             // NextImage
        int rowBytes = (w + 15) / 16 * 2;
        for (int plane = 0; plane < 2; plane++) {
            for (String row : PICTURE) {
                byte[] bits = new byte[rowBytes];
                for (int x = 0; x < w; x++) {
                    char c = row.charAt(x);
                    int colour = c == '.' ? 0 : c - '0';
                    if ((colour >> plane & 1) != 0) bits[x >> 3] |= (byte) (0x80 >> (x & 7));
                }
                out.write(bits, 0, bits.length);
            }
        }
        // Tool types: the array size in bytes, then each string with its length.
        byte[] tt = TOOL_TYPE.getBytes(StandardCharsets.ISO_8859_1);
        w32(out, 8);
        w32(out, tt.length + 1);
        out.write(tt, 0, tt.length);
        out.write(0);
        return out.toByteArray();
    }

    private static void w16(ByteArrayOutputStream out, int v) {
        out.write(v >>> 8);
        out.write(v);
    }

    private static void w32(ByteArrayOutputStream out, int v) {
        w16(out, v >>> 16);
        w16(out, v);
    }
}
