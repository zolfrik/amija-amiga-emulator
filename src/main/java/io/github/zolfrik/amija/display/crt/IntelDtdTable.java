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

import java.util.Base64;
import java.util.List;

/**
 * The custom mode table of Intel graphics drivers: values {@code DTD_1} to {@code DTD_n} in
 * the adapter's driver key, each an EDID detailed timing descriptor of 18 bytes followed by two
 * bytes of flags, and {@code TotalDTDCount}, how many of them the driver reads. Drivers that
 * offer custom resolutions keep them there; the presence of {@code TotalDTDCount} marks one.
 *
 * <p>The Amiga modes go after the entries already counted, so custom modes the user made stay.
 * Every value written is first recorded in {@value #RECORD_VALUE} as {@code name|old bytes}
 * (empty when it did not exist), with the old count, so removing puts back exactly what was
 * there. The same is done in each copy of the table under {@code Control\Video} that belongs
 * to the adapter's service.
 *
 * <p>This class only writes PowerShell: {@link WindowsCrtInstall} runs it inside its single
 * elevated script.
 */
public final class IntelDtdTable {

    /** The value that marks a driver with the table, and counts its entries. */
    public static final String COUNT_VALUE = "TotalDTDCount";
    /** Prefix of an entry's name. */
    public static final String ENTRY_PREFIX = "DTD_";
    /** Multi-string value naming what AmiJa wrote, with what was there before. */
    public static final String RECORD_VALUE = "AmiJaDtdModes";
    /** Bytes of an entry. */
    public static final int ENTRY_BYTES = 20;
    /** The two bytes after the descriptor, as the driver writes them for its own entries. */
    static final byte[] FLAGS = {0x37, 0x01};

    private IntelDtdTable() {
    }

    /** The table entry of {@code m}: its detailed timing descriptor and the flags. */
    public static byte[] entry(CrtModeline m) {
        byte[] dtd = EdidBuilder.detailedTiming(m);
        byte[] e = new byte[ENTRY_BYTES];
        System.arraycopy(dtd, 0, e, 0, dtd.length);
        System.arraycopy(FLAGS, 0, e, dtd.length, FLAGS.length);
        return e;
    }

    /** The entries of {@code modes} as a PowerShell array of Base64 strings. */
    static String entries(List<CrtModeline> modes) {
        StringBuilder s = new StringBuilder("@(");
        for (int i = 0; i < modes.size(); i++) {
            if (i > 0) {
                s.append(',');
            }
            s.append(WindowsPowerShell.literal(
                    Base64.getEncoder().encodeToString(entry(modes.get(i)))));
        }
        return s.append(')').toString();
    }

    /**
     * Defines {@code Install-AmijaDtd $key $entries}, {@code Uninstall-AmijaDtd $key} and
     * {@code Get-AmijaDtdKeys $classKey $adapterInstance}. Installing first removes what an
     * earlier install wrote, so the table always holds the modes of the last one.
     */
    static String functions() {
        return "function Uninstall-AmijaDtd($k) { $p=Get-ItemProperty $k;"
                + "$rec=@(@($p." + RECORD_VALUE + ") | Where-Object { $_ });"
                + "if ($rec.Count -eq 0) { return };"
                + "foreach ($a in $rec) { $n,$v = $a -split '\\|',2;"
                + "if ($n -eq '" + COUNT_VALUE + "') { Set-ItemProperty $k -Name " + COUNT_VALUE
                + " -Value ([int]$v) }"
                + "elseif ($v) { $b=[byte[]](0..($v.Length/2-1) | ForEach-Object { "
                + "[Convert]::ToByte($v.Substring($_*2,2),16) });"
                + "New-ItemProperty $k -Name $n -PropertyType Binary -Value $b -Force | Out-Null }"
                + "else { Remove-ItemProperty $k -Name $n -ErrorAction SilentlyContinue } };"
                + "Remove-ItemProperty $k -Name " + RECORD_VALUE + " };"
                + "function Install-AmijaDtd($k, $entries) { Uninstall-AmijaDtd $k;"
                + "$p=Get-ItemProperty $k; if ($p." + COUNT_VALUE + " -eq $null) { return };"
                + "$old=[int]$p." + COUNT_VALUE + "; $rec=@('" + COUNT_VALUE + "|' + $old);"
                + "for ($i=0; $i -lt $entries.Count; $i++) { $n='" + ENTRY_PREFIX
                + "' + ($old+$i+1); $prev='';"
                + "if ($p.PSObject.Properties[$n]) { $prev=(($p.$n | ForEach-Object { "
                + "$_.ToString('x2') }) -join '') };"
                + "$rec += ($n + '|' + $prev);"
                + "New-ItemProperty $k -Name $n -PropertyType Binary "
                + "-Value ([Convert]::FromBase64String($entries[$i])) -Force | Out-Null };"
                + "Set-ItemProperty $k -Name " + COUNT_VALUE + " -Value ($old+$entries.Count);"
                + "New-ItemProperty $k -Name " + RECORD_VALUE + " -PropertyType MultiString "
                + "-Value ([string[]]$rec) -Force | Out-Null };"
                // The table may also live in the adapter's keys under Control\Video, one per
                // output, found by the service their Video subkey names.
                + "function Get-AmijaDtdKeys($ck, $parent) { $keys=@();"
                + "if ($ck -and (Get-ItemProperty $ck)." + COUNT_VALUE + " -ne $null) { $keys += $ck };"
                + "$svc=$null; if ($parent) { try { $svc=(Get-PnpDeviceProperty -InstanceId "
                + "$parent -KeyName DEVPKEY_Device_Service).Data } catch { } };"
                + "if ($svc) { foreach ($g in Get-ChildItem "
                + "'HKLM:\\SYSTEM\\CurrentControlSet\\Control\\Video' -ErrorAction "
                + "SilentlyContinue) { $vs=(Get-ItemProperty ($g.PSPath + '\\Video') "
                + "-ErrorAction SilentlyContinue).Service;"
                + "if ($vs -eq $svc) { foreach ($c in Get-ChildItem $g.PSPath -ErrorAction "
                + "SilentlyContinue) { if ($c.PSChildName -match '^\\d{4}$' -and "
                + "(Get-ItemProperty $c.PSPath)." + COUNT_VALUE + " -ne $null) { "
                + "$keys += $c.PSPath } } } } };"
                + "return ,$keys };";
    }
}
