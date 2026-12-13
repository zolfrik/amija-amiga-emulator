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

import io.github.zolfrik.amija.net.nat.WindowsPowerShell;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

/**
 * Installs the Amiga modes for one monitor on Windows ({@code docs/real-crt-native-plan.md}
 * section 4.1), and takes them away.
 *
 * <p>Up to three places, written by one elevated PowerShell so Windows asks once:
 * <ul>
 *   <li>the monitor's EDID override, {@code Device Parameters\EDID_OVERRIDE} of its device
 *       instance: every driver that honours it lists the modes of {@link EdidBuilder}. An
 *       override written by another program is first copied to {@value #BACKUP_KEY}, next
 *       to it, and uninstalling puts it back;</li>
 *   <li>when the monitor hangs on an adapter driven by CRT Emudriver, the progressive modes in
 *       that driver's own table too ({@link CrtEmudriverTable}), because it drops the low
 *       progressive modes of an EDID. Only the values that were not there are added, and
 *       their names are kept in {@value #ADDED_VALUE}, so uninstalling removes those and
 *       nothing else;</li>
 *   <li>when that adapter's driver has the custom mode table of Intel drivers, every mode
 *       there too ({@link IntelDtdTable}), after the entries already counted, and taken back
 *       to exactly what was there on uninstall.</li>
 * </ul>
 * Drivers read both when they start, so the modes appear after the PC restarts. Reading the
 * state needs no privilege.
 */
public final class WindowsCrtInstall {

    /** Multi-string value of the driver key naming what AmiJa added, {@code name|entry}. */
    public static final String ADDED_VALUE = "AmiJaCrtModes";
    /** Key next to {@code EDID_OVERRIDE} holding the foreign override AmiJa's replaced. */
    public static final String BACKUP_KEY = "AmiJaEdidBackup";
    /** Registry root of the device instances. */
    static final String ENUM_ROOT = "HKLM:\\SYSTEM\\CurrentControlSet\\Enum";

    /**
     * What is installed for a monitor now.
     *
     * @param adapterInstance device instance of the adapter the monitor hangs on, whose driver
     *                        key Install writes; {@code null} when Windows does not say
     * @param adapterName     that adapter's name, or {@code null}
     * @param intelTable      the adapter's driver has the custom mode table of Intel drivers
     * @param intelInstalled  the Amiga modes are in that table
     */
    public record State(byte[] edid, boolean emudriver, List<String> tableModes,
            boolean foreignEdidKept, String adapterInstance, String adapterName,
            boolean intelTable, boolean intelInstalled) {

        /**
         * Whether the adapter the monitor hangs on is the one Windows shows the output on,
         * {@code adapterId} as {@link WindowsDisplays#adapterId} reads it. True when either
         * is unknown: only a proven difference counts.
         */
        public boolean sameAdapter(String adapterId) {
            return WindowsCrtInstall.sameAdapter(adapterInstance, adapterId);
        }

        /** True when an EDID override written by AmiJa is there. */
        public boolean edidInstalled() {
            return edid != null && Edid.isAmija(edid);
        }

        /** True when uninstalling has something to take away or to put back. */
        public boolean removable() {
            return edidInstalled() || foreignEdidKept || !tableModes.isEmpty() || intelInstalled;
        }

        /** True when an override is there that AmiJa did not write. */
        public boolean foreignEdid() {
            return edid != null && !Edid.isAmija(edid);
        }
    }

    private static final long READ_TIMEOUT_SECONDS = 30;
    /**
     * Keeps the scripts' output to their own lines: without it, the progress record of a
     * module loaded for the first time ({@code Get-PnpDeviceProperty}) comes out as a block of
     * serialized XML that can swallow the line printed after it.
     */
    static final String QUIET = "$ProgressPreference='SilentlyContinue';";
    /** The elevated part waits on the prompt, which the user may take a while to answer. */
    private static final long WRITE_TIMEOUT_SECONDS = 300;

    private WindowsCrtInstall() {
    }

    /**
     * The modes installed for super resolution {@code k}: the native ones always, those at
     * {@code k} as well, each standard progressive and interlaced. At most eight, what one
     * EDID holds.
     */
    public static List<CrtModeline> modes(int k) {
        return AmigaRaster.installedModes(k);
    }

    /** Reads what is installed for {@code instance}. Blocks for a few seconds. */
    public static State read(String instance) throws IOException, InterruptedException {
        return parse(WindowsPowerShell.run(readScript(checked(instance), ENUM_ROOT),
                READ_TIMEOUT_SECONDS));
    }

    /** The state printed by {@link #readScript}. */
    static State parse(String out) {
        byte[] edid = null;
        boolean emudriver = false;
        boolean kept = false;
        String parent = null;
        boolean intel = false;
        boolean intelDtd = false;
        String adapter = null;
        List<String> table = new ArrayList<>();
        for (String line : out.split("\r?\n")) {
            String l = line.trim();
            if (l.startsWith("EDID=") && l.length() > 5) {
                edid = HexFormat.of().parseHex(l.substring(5));
            } else if (l.equals("EMUDRIVER=True")) {
                emudriver = true;
            } else if (l.startsWith("TABLE=")) {
                table.add(l.substring(6).split("\\|")[0]);
            } else if (l.equals("KEPT=True")) {
                kept = true;
            } else if (l.startsWith("PARENT=") && l.length() > 7) {
                parent = l.substring(7);
            } else if (l.startsWith("ADAPTER=") && l.length() > 8) {
                adapter = l.substring(8);
            } else if (l.equals("INTEL=True")) {
                intel = true;
            } else if (l.equals("INTELDTD=True")) {
                intelDtd = true;
            }
        }
        return new State(edid, emudriver, table, kept, parent, adapter, intel, intelDtd);
    }

    /**
     * Whether two device identifiers name the same kind of adapter: the same vendor, device
     * and, when both carry it, subsystem ({@code VEN_xxxx&DEV_xxxx&SUBSYS_xxxxxxxx}). True
     * when either is missing or carries no vendor and device.
     */
    static boolean sameAdapter(String a, String b) {
        String ka = adapterKey(a);
        String kb = adapterKey(b);
        if (ka == null || kb == null) {
            return true;
        }
        String[] pa = ka.split("&");
        String[] pb = kb.split("&");
        int n = Math.min(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            if (!pa[i].equals(pb[i])) {
                return false;
            }
        }
        return true;
    }

    /** {@code VEN_xxxx&DEV_xxxx[&SUBSYS_xxxxxxxx]} of a PCI identifier, upper case, or null. */
    private static String adapterKey(String id) {
        if (id == null) {
            return null;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "(VEN_[0-9A-F]{4}&DEV_[0-9A-F]{4})(&SUBSYS_[0-9A-F]{8})?",
                java.util.regex.Pattern.CASE_INSENSITIVE).matcher(id);
        if (!m.find()) {
            return null;
        }
        return (m.group(1) + (m.group(2) == null ? "" : m.group(2)))
                .toUpperCase(java.util.Locale.ROOT);
    }

    /**
     * Installs {@code modes} for {@code instance}, through Windows' elevation prompt.
     *
     * @return {@code true} if the elevated part ran (the user said yes) without errors
     */
    public static boolean install(String instance, List<CrtModeline> modes)
            throws InterruptedException {
        byte[] edid = EdidBuilder.build(modes, EdidBuilder.Input.ANALOG);
        return elevated(installScript(checked(instance), ENUM_ROOT, edid, modes));
    }

    /**
     * Removes what AmiJa installed for {@code instance}, and puts back the override of another
     * program that installing replaced, through the elevation prompt.
     */
    public static boolean uninstall(String instance) throws InterruptedException {
        return elevated(uninstallScript(checked(instance), ENUM_ROOT));
    }

    // =====================================================================

    /** The instance, refused if it holds what no device instance ever does. */
    static String checked(String instance) {
        if (instance == null || !instance.matches("[A-Za-z0-9_&\\\\.-]+")) {
            throw new IllegalArgumentException("unusable monitor instance: " + instance);
        }
        return instance;
    }

    /** Lines that find the driver key of the adapter the monitor hangs on, into $ck. */
    private static String driverKey(String instance) {
        return "$inst=" + WindowsPowerShell.literal(instance) + ";"
                + "$ck=$null;"
                + "try { $parent=(Get-PnpDeviceProperty -InstanceId $inst -KeyName "
                + "DEVPKEY_Device_Parent).Data;"
                + "$drv=(Get-PnpDeviceProperty -InstanceId $parent -KeyName "
                + "DEVPKEY_Device_Driver).Data;"
                + "if ($drv) { $ck='HKLM:\\SYSTEM\\CurrentControlSet\\Control\\Class\\' + $drv } "
                + "} catch { }";
    }

    /**
     * Lines that set $ek (the override) and $bk (the copy of a foreign one) for the instance
     * under {@code root}, and define Read-AmijaEdid (an EDID key's blocks as bytes),
     * Test-AmijaEdid (whether AmiJa wrote that EDID) and Copy-AmijaEdid (one EDID key's blocks
     * into a new key).
     */
    private static String edidKey(String root) {
        return "$dp=" + WindowsPowerShell.literal(root) + " + '\\' + $inst + "
                + "'\\Device Parameters';"
                + "$ek=$dp + '\\EDID_OVERRIDE'; $bk=$dp + '\\" + BACKUP_KEY + "';"
                + "function Read-AmijaEdid($k) { $v=Get-ItemProperty $k; $b=@();"
                + "for ($i=0; $v.PSObject.Properties[\"$i\"]; $i++) { $b += [byte[]]$v.\"$i\" };"
                + "return ,([byte[]]$b) };"
                + "function Test-AmijaEdid($k) { $b=Read-AmijaEdid $k; if ($b.Length -lt 12) "
                + "{ return $false }; return ((($b[8..11] | ForEach-Object { $_.ToString('x2') }) "
                + "-join '') -eq " + WindowsPowerShell.literal(ownId()) + ") };"
                + "function Copy-AmijaEdid($from, $to) { $b=Read-AmijaEdid $from;"
                + "New-Item $to -Force | Out-Null;"
                + "for ($i=0; $i -lt $b.Length/128; $i++) { New-ItemProperty $to -Name \"$i\" "
                + "-PropertyType Binary -Value ([byte[]]$b[($i*128)..($i*128+127)]) -Force "
                + "| Out-Null } };";
    }

    /** Hex of EDID bytes 8-11, manufacturer and product code, as AmiJa writes them. */
    static String ownId() {
        byte[] e = EdidBuilder.build(AmigaRaster.crtModes(false, 1, false),
                EdidBuilder.Input.ANALOG);
        return HexFormat.of().formatHex(e, 8, 12);
    }

    static String readScript(String instance, String root) {
        return "$ErrorActionPreference='SilentlyContinue';" + QUIET + driverKey(instance)
                + edidKey(root)
                + "if (Test-Path $ek) { $b=Read-AmijaEdid $ek;"
                + "'EDID=' + (($b | ForEach-Object { $_.ToString('x2') }) -join '') };"
                + "if (Test-Path $bk) { 'KEPT=True' };"
                + "if ($parent) { 'PARENT=' + $parent };"
                + "if ($ck) { $p=Get-ItemProperty $ck; 'ADAPTER=' + $p.DriverDesc;"
                + "'EMUDRIVER=' + ($p." + CrtEmudriverTable.MARKER_VALUE + " -ne $null);"
                + "foreach ($a in @($p." + ADDED_VALUE + ")) { if ($a) { 'TABLE=' + $a } } };"
                + IntelDtdTable.functions()
                + "foreach ($dk in (Get-AmijaDtdKeys $ck $parent)) { 'INTEL=True';"
                + "if ((Get-ItemProperty $dk)." + IntelDtdTable.RECORD_VALUE + ") {"
                + "'INTELDTD=True' } }";
    }

    /** Lines that write $hex back as the driver's mode list; an empty list has no value. */
    private static String writeList() {
        return "if ($hex) { $bytes=[byte[]](0..($hex.Length/2-1) | ForEach-Object { "
                + "[Convert]::ToByte($hex.Substring($_*2,2),16) });"
                + "Set-ItemProperty $ck -Name " + CrtEmudriverTable.LIST_VALUE
                + " -Value $bytes -Type Binary } else { Remove-ItemProperty $ck -Name "
                + CrtEmudriverTable.LIST_VALUE + " -ErrorAction SilentlyContinue };";
    }

    static String installScript(String instance, String root, byte[] edid,
            List<CrtModeline> modes) {
        StringBuilder entries = new StringBuilder("@(");
        boolean first = true;
        for (CrtModeline m : modes) {
            if (m.interlaced()) {
                continue;
            }
            if (!first) {
                entries.append(',');
            }
            first = false;
            entries.append("@(").append(WindowsPowerShell.literal(CrtEmudriverTable.timingName(m)))
                    .append(',').append(WindowsPowerShell.literal(
                            Base64.getEncoder().encodeToString(CrtEmudriverTable.timing(m))))
                    .append(',').append(WindowsPowerShell.literal(
                            HexFormat.of().formatHex(CrtEmudriverTable.listEntry(m))))
                    .append(')');
        }
        entries.append(')');
        return "$ErrorActionPreference='Stop';" + QUIET + driverKey(instance) + edidKey(root)
                + "$edid=[Convert]::FromBase64String("
                + WindowsPowerShell.literal(Base64.getEncoder().encodeToString(edid)) + ");"
                // An override that is not AmiJa's is kept, replacing an older copy.
                + "if (Test-Path $ek) { if (-not (Test-AmijaEdid $ek)) {"
                + "if (Test-Path $bk) { Remove-Item $bk -Recurse -Force };"
                + "Copy-AmijaEdid $ek $bk };"
                + "Remove-Item $ek -Recurse -Force };"
                + "New-Item $ek -Force | Out-Null;"
                + "for ($i=0; $i -lt $edid.Length/128; $i++) { New-ItemProperty $ek -Name \"$i\" "
                + "-PropertyType Binary -Value ([byte[]]$edid[($i*128)..($i*128+127)]) -Force "
                + "| Out-Null };"
                + "if ($ck) { $p=Get-ItemProperty $ck;"
                + "if ($p." + CrtEmudriverTable.MARKER_VALUE + " -ne $null) {"
                + "$hex=''; if ($p." + CrtEmudriverTable.LIST_VALUE + ") { $hex=(($p."
                + CrtEmudriverTable.LIST_VALUE + " | ForEach-Object { $_.ToString('x2') }) -join '') };"
                + "$added=@(@($p." + ADDED_VALUE + ") | Where-Object { $_ });"
                + "foreach ($e in " + entries + ") {"
                + "if ($p.PSObject.Properties[$e[0]] -eq $null) {"
                + "New-ItemProperty $ck -Name $e[0] -PropertyType Binary "
                + "-Value ([Convert]::FromBase64String($e[1])) | Out-Null;"
                + "$added += ($e[0] + '|' + $e[2]);"
                + "$have=$false; for ($j=0; $j -lt $hex.Length; $j+=16) {"
                + "if ($hex.Substring($j,16) -eq $e[2]) { $have=$true } };"
                + "if (-not $have) { $hex += $e[2] } } };"
                + writeList()
                + "New-ItemProperty $ck -Name " + ADDED_VALUE + " -PropertyType MultiString "
                + "-Value ([string[]]$added) -Force | Out-Null } };"
                // Intel drivers with a custom mode table: every mode, after the user's own.
                + IntelDtdTable.functions()
                + "foreach ($dk in (Get-AmijaDtdKeys $ck $parent)) { Install-AmijaDtd $dk "
                + IntelDtdTable.entries(modes) + " }";
    }

    static String uninstallScript(String instance, String root) {
        return "$ErrorActionPreference='Stop';" + QUIET + driverKey(instance) + edidKey(root)
                // An override another program wrote since stays, and is newer than the copy.
                + "if ((Test-Path $ek) -and (Test-AmijaEdid $ek)) { "
                + "Remove-Item $ek -Recurse -Force };"
                + "if (Test-Path $bk) { if (-not (Test-Path $ek)) { Copy-AmijaEdid $bk $ek };"
                + "Remove-Item $bk -Recurse -Force };"
                + "if ($ck) { $p=Get-ItemProperty $ck; $added=@(@($p." + ADDED_VALUE
                + ") | Where-Object { $_ });"
                + "if ($added.Count -gt 0) {"
                + "$hex=''; if ($p." + CrtEmudriverTable.LIST_VALUE + ") { $hex=(($p."
                + CrtEmudriverTable.LIST_VALUE + " | ForEach-Object { $_.ToString('x2') }) -join '') };"
                + "foreach ($a in $added) { $n,$entry = $a -split '\\|';"
                + "Remove-ItemProperty $ck -Name $n -ErrorAction SilentlyContinue;"
                + "$kept=''; for ($j=0; $j -lt $hex.Length; $j+=16) { $c=$hex.Substring($j,16);"
                + "if ($c -ne $entry) { $kept += $c } }; $hex=$kept };"
                + writeList()
                + "Remove-ItemProperty $ck -Name " + ADDED_VALUE + " } };"
                + IntelDtdTable.functions()
                + "foreach ($dk in (Get-AmijaDtdKeys $ck $parent)) { Uninstall-AmijaDtd $dk }";
    }

    /** The environment variable that carries the encoded inner script to the outer one. */
    private static final String INNER_VARIABLE = "AMIJA_ELEVATED_SCRIPT";

    /** Runs {@code inner} elevated; true when it ran and printed no error. */
    private static boolean elevated(String inner) throws InterruptedException {
        return launch(inner, "-Verb RunAs ");
    }

    /**
     * Runs {@code inner} in a PowerShell of its own, started by another one with {@code verb}
     * as Start-Process takes it; true when it ran and printed no error.
     */
    static boolean launch(String inner, String verb) throws InterruptedException {
        String wrapped = "try { " + inner + "; exit 0 } catch { exit 1 }";
        String script = "$ErrorActionPreference='Stop';"
                + "try { $pr=Start-Process -FilePath "
                + WindowsPowerShell.literal(WindowsPowerShell.executable().toString())
                + " " + verb + "-Wait -PassThru -WindowStyle Hidden -ArgumentList @('-NoProfile',"
                + "'-EncodedCommand',$env:" + INNER_VARIABLE
                + "); if ($pr.ExitCode -eq 0) { 'DONE' } else { 'FAILED' } } catch { 'CANCELLED' }";
        try {
            return WindowsPowerShell.run(script, WRITE_TIMEOUT_SECONDS, java.util.Map.of(
                    INNER_VARIABLE, WindowsPowerShell.encode(wrapped))).contains("DONE");
        } catch (IOException e) {
            return false;
        }
    }
}
