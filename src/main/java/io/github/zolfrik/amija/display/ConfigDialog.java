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

package io.github.zolfrik.amija.display;

import static io.github.zolfrik.amija.display.UiScaling.derive;
import static io.github.zolfrik.amija.display.UiScaling.dim;
import static io.github.zolfrik.amija.display.UiScaling.pad;
import static io.github.zolfrik.amija.display.UiScaling.px;

import io.github.zolfrik.amija.assets.AssetCatalog;
import io.github.zolfrik.amija.assets.AssetPackage;
import io.github.zolfrik.amija.common.AppHome;
import io.github.zolfrik.amija.hardware.custom.Chipset;
import io.github.zolfrik.amija.hardware.common.cpu.CpuModel;
import io.github.zolfrik.amija.hardware.custom.VideoMode;
import io.github.zolfrik.amija.config.AmigaConfig;
import io.github.zolfrik.amija.config.MediaSet;
import io.github.zolfrik.amija.config.MediaSet.Kind;
import io.github.zolfrik.amija.config.HardwareRules;
import io.github.zolfrik.amija.display.render.RendererType;
import io.github.zolfrik.amija.i18n.Messages;
import io.github.zolfrik.amija.input.JoystickKeyMap;
import io.github.zolfrik.amija.input.PortDevice;
import io.github.zolfrik.amija.memory.KickstartFolder;
import io.github.zolfrik.amija.memory.KickstartImage;
import io.github.zolfrik.amija.net.RemotePlayControl;
import io.github.zolfrik.amija.net.mister.MisterControl;
import io.github.zolfrik.amija.state.SaveStateManager;
import io.github.zolfrik.amija.whdload.WhdLoadManager;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.Icon;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.JSpinner;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import javax.swing.ScrollPaneConstants;
import javax.swing.SpinnerNumberModel;
import javax.swing.ToolTipManager;
import javax.swing.border.TitledBorder;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import javax.swing.SwingConstants;
import javax.swing.Timer;
import java.io.IOException;

/**
 * Modal popup (F12) for editing {@code amiga.properties}.
 *
 * <p>Exposes every configurable value with the right control: text fields with a browse
 * button ({@code ...}) for absolute paths, drop-downs for Chip/Slow RAM, checkboxes for the
 * booleans, a spinner for the floppy sound volume. The contents are organised in sections
 * inside a vertically scrolling area.
 *
 * <p>Returns the action chosen by the user ({@link Result}); on {@link Result#OK} the
 * changed values are applied directly to the {@link AmigaConfig} passed in. The caller
 * saves the configuration and applies live only the floppy changes
 * (insert/replace/eject) without restarting the machine; the other settings (ROM, RAM,
 * language) take effect only at the next restart.
 */
public final class ConfigDialog {

    /** Outcome of the window: the action the caller must perform. */
    public enum Result {
        CANCEL, OK, RESTART, SOFT_RESET, QUIT,
        /**
         * The user asked to join a host (or to leave it). The caller performs the
         * transition: a guest emulates nothing, so joining <b>unmounts the machine</b>, and
         * a machine is not unmounted from inside a modal dialog while the emulation thread
         * runs. The popup's changes have not been applied: what counts is the address
         * recorded in {@code RemotePlayControl}.
         */
        REMOTE_PLAY_TRANSITION,
        /**
         * The state to load requires a machine different from the running one. The popup
         * closed <b>without</b> applying the pending changes: what counts now is the
         * configuration kept inside the slot, which the caller restores before rebuilding
         * the machine and retrying the load.
         */
        STATE_RESTORE,
        /**
         * "Paste Text": the popup closes without applying its changes, the emulation resumes
         * and the caller types the host's clipboard on the Amiga keyboard.
         */
        PASTE_TEXT
    }

    /**
     * Outcome of "Load State" as seen by the popup.
     *
     * @param message      text to show the user; {@code null} if there is nothing to say
     *                     yet because the operation continues elsewhere
     * @param needsRestart {@code true} if the load requires rebuilding the machine: the
     *                     popup closes with {@link Result#STATE_RESTORE} and the caller does
     *                     the rest
     */
    public record LoadStateOutcome(String message, boolean needsRestart) {

        /** Operation finished here: only the outcome remains to report. */
        public static LoadStateOutcome done(String message) {
            return new LoadStateOutcome(message, false);
        }

        /** Operation to resume outside the popup, after rebuilding the machine. */
        public static LoadStateOutcome restart() {
            return new LoadStateOutcome(null, true);
        }
    }

    /**
     * How long a tooltip stays on screen before disappearing by itself: twice Swing's 4 s.
     * Here tooltips are not labels to recognise but explanations to read, and four seconds
     * are not enough for a whole sentence.
     *
     * <p>An absolute value, not "the default times two", on purpose: {@link ToolTipManager}
     * is a JVM singleton, and doubling the current value at every opening of the popup would
     * grow it without end.
     */
    private static final int TOOLTIP_DISMISS_MS = 8000;
    /** Whether the popup offers the A500 with an A570 CD drive (built, not yet released). */
    private static final boolean A570_OFFERED = false;

    /** Width of the popup when it opens, before scaling: shows every button of the Expert rows. */
    private static final int DEFAULT_WIDTH = 758;

    // A method, not a constant: the size depends on the interface scale, which must be read
    // when the component is built, not when the class loads.
    private static Dimension driveToolButtonSize() {
        return dim(34, 26);
    }

    private static final Icon LOCK_CLOSED_ICON = new LockIcon(true);
    private static final Icon LOCK_OPEN_ICON = new LockIcon(false);
    private static final Icon NEW_ICON = new NewIcon();

    /** File sources of the popup; each one remembers its own last folder. */
    private enum BrowseKind { FLOPPY, ROM, HDF, WHDLOAD, MEDIA }

    // Sensible/possible values for the memory drop-downs (in KB).
    private static final Integer[] CHIP_RAM_OPTIONS = { 256, 512, 1024, 2048 };
    private static final Integer[] SLOW_RAM_OPTIONS = { 0, 512, 1024, 1536, 1792 };
    // Fast RAM: powers of two from 512 KB to 8 MB (Zorro II AutoConfig constraint), 0=none.
    private static final Integer[] FAST_RAM_OPTIONS = { 0, 512, 1024, 2048, 4096, 8192 };
    private static final Integer[] RTG_VRAM_OPTIONS = { 0, 1024, 2048, 4096 };

    // Palette sobria/professionale.
    private static final Color BG        = new Color(0x2B, 0x2D, 0x31);
    private static final Color PANEL_BG  = new Color(0x33, 0x36, 0x3B);
    private static final Color FG        = new Color(0xE6, 0xE6, 0xE8);
    private static final Color ACCENT    = new Color(0x4D, 0x9D, 0xE0);

    /**
     * The media mounted on the running machine: how many floppy drives exist, which hard
     * disk images are connected and which WHDLoad archive is running.
     *
     * <p>It is the yardstick with which the single list tells what is already running from
     * what the user is adding: adding a drive is a hardware change, and the hardware of a
     * running machine does not change. Entries that require new hardware are marked with an
     * asterisk and take effect at the next start.
     *
     * @param floppyDrives number of floppy drives connected
     * @param hdDisks      images of the mounted hard disks, in unit order
     * @param whdloadFile  WHDLoad archive running; empty string if none
     * @param cdImage      CD32 disc in the drive; empty string if none
     */
    public record DriveHardware(int floppyDrives, java.util.List<String> hdDisks,
            String whdloadFile, String cdImage) {

        public DriveHardware {
            hdDisks = java.util.List.copyOf(hdDisks);
            whdloadFile = whdloadFile == null ? "" : whdloadFile.trim();
            cdImage = cdImage == null ? "" : cdImage.trim();
        }
    }

    private ConfigDialog() {}

    /**
     * Shows the dialog modally and returns the chosen action. If the outcome is
     * {@link Result#OK} the changes have already been written to {@code config}.
     *
     * @param onScreenshot        action of the "Take Screenshot" button; returns the file
     *                            saved (or {@code null} on error).
     * @param shaderParamUpdater  callback {@code (name, value)} that applies the OpenGL
     *                            shader parameters live ("..." popup).
     * @param onSaveState         saves the slot and returns the outcome message.
     * @param onLoadState         loads the slot; see {@link LoadStateOutcome}.
     * @param mister              the MiSTer output, or {@code null} to leave its section out
     * @param hardware            the media of the running machine, or {@code null} if there
     *                            is none: without a machine nothing is deferred and the list
     *                            marks nothing.
     * @param rewind              the rewind history, or {@code null} when there is none to
     *                            offer (no machine, remote play)
     */
    public static Result show(JFrame parent, AmigaConfig config,
            java.util.function.Supplier<java.io.File> onScreenshot,
            java.util.function.BiConsumer<String, Float> shaderParamUpdater,
            java.util.function.Supplier<String> onSaveState,
            java.util.function.Supplier<LoadStateOutcome> onLoadState,
            RemotePlayControl remotePlay, MisterControl mister,
            io.github.zolfrik.amija.display.crt.CrtControl crt, DriveHardware hardware,
            RewindControl rewind, io.github.zolfrik.amija.net.serial.SerialControl serial) {
        final Result[] result = { Result.CANCEL };

        // Before building anything: the tooltips of this popup are meant to be read, not
        // glimpsed. The ToolTipManager is shared by the whole JVM, so it applies to the child
        // windows too (joystick keys, shader parameters, downloads).
        ToolTipManager.sharedInstance().setDismissDelay(TOOLTIP_DISMISS_MS);

        JDialog dialog = new JDialog(parent, Messages.t("dialog.title"), true);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);

        // The Optional files section, built further down; null when it is not shown.
        JPanel[] assetsRef = { null };

        // -------------------------------------------------------------------
        // Section: System
        // -------------------------------------------------------------------
        JPanel system = section(Messages.t("section.system"));

        // "Expert mode" (first entry, off by default): decides how much popup the user sees.
        // Off, the machine configures itself from the chosen media; what remains is the
        // Kickstart, split into the two ROMs the automation chooses between, and the single
        // list of drives. On, everything appears and the user decides. The wiring is further
        // down (syncAuto), after the sections it depends on.
        JCheckBox expertCheck = check(Messages.t("label.expert"), !config.autoEnabled());
        tip("label.expert", expertCheck);
        addRow(system, 0, expertCheck, null, null);
        java.util.function.BooleanSupplier simpleMode = () -> !expertCheck.isSelected();

        // Kickstart chosen by hand: visible in Expert only.
        JLabel kickLabel = label(Messages.t("label.kickstart"));
        JTextField kickField = textField(config.storedKickstartPath());
        JButton kickBrowse = browseButton();
        kickBrowse.addActionListener(e -> browse(dialog, config, BrowseKind.ROM, kickField,
                Messages.t("chooser.rom"), "rom"));
        tip("label.kickstart", kickLabel, kickField);
        addRow(system, 1, kickLabel, kickField, kickBrowse);

        // The CD32's extended ROM: shown under the Kickstart only when that Kickstart is the
        // CD32's (see syncAuto).
        JLabel cdExtLabel = label(Messages.t("cd32.extrom"));
        JTextField cdExt = textField(config.storedCd32ExtRomPath());
        JButton cdExtBrowse = browseButton();
        cdExtBrowse.addActionListener(e -> browse(dialog, config, BrowseKind.ROM, cdExt,
                Messages.t("chooser.cd32rom"), "rom", "bin"));
        tip("cd32.extrom", cdExtLabel, cdExt);
        addRow(system, 2, cdExtLabel, cdExt, cdExtBrowse);

        // The CDTV's extended ROM: in Expert, unless the Kickstart is the CD32's. A CDTV
        // extended ROM here makes the machine a CDTV; empty, it is an Amiga without one.
        JLabel cdtvExtLabel = label(Messages.t("cdtv.extrom"));
        JTextField cdtvExt = textField(config.storedCdtvExtRomPath());
        JButton cdtvExtBrowse = browseButton();
        cdtvExtBrowse.addActionListener(e -> browse(dialog, config, BrowseKind.ROM, cdtvExt,
                Messages.t("chooser.cdtvrom"), "rom", "bin"));
        tip("cdtv.extrom", cdtvExtLabel, cdtvExt);
        addRow(system, 4, cdtvExtLabel, cdtvExt, cdtvExtBrowse);

        // With a CDTV extended ROM: the machine is a CDTV, or an A500 with the A570 CD drive.
        // The A570 is not offered yet: the box stays hidden and unticked, so saving the
        // popup turns cdtv.a570 off.
        JCheckBox a570Check = check(Messages.t("cdtv.a570"), A570_OFFERED && config.cdtvA570());
        tip("cdtv.a570", a570Check);
        addRow(system, 5, a570Check, null, null);

        // The folder of Kickstart ROMs the automatic configuration picks from: visible only
        // with Expert off, i.e. when the emulator makes that choice. The label explains the
        // setting; the field's tooltip says what was found there for each machine. The folder
        // is read again in the background whenever it is chosen or its path is edited.
        JLabel ksDirLabel = label(Messages.t("label.kickstartdir"));
        JTextField ksDirField = textField(config.autoKickstartDir());
        JButton ksDirBrowse = browseButton();
        tip("label.kickstartdir", ksDirLabel);
        addRow(system, 3, ksDirLabel, ksDirField, ksDirBrowse);

        // The last analysis and the folder it belongs to: the OK reuses it instead of reading
        // the folder again.
        KickstartFolder.Result[] ksScan = { null };
        String[] ksScanDir = { null };
        // Run whenever an analysis is over (or the field is emptied); set once the drive
        // list exists.
        Runnable[] ksScanned = { null };
        Runnable ksRescan = new Runnable() {
            private javax.swing.SwingWorker<KickstartFolder.Result, Void> running;

            @Override
            public void run() {
                String dir = ksDirField.getText().trim();
                if (dir.equals(ksScanDir[0])) return;
                if (running != null) running.cancel(false);
                ksScanDir[0] = dir;
                ksScan[0] = null;
                if (dir.isEmpty()) {
                    ksDirField.setToolTipText(foundSummary(null, Messages.t("kickstartdir.none")));
                    if (ksScanned[0] != null) ksScanned[0].run();
                    return;
                }
                ksDirField.setToolTipText(foundSummary(null, Messages.t("kickstartdir.scanning")));
                javax.swing.SwingWorker<KickstartFolder.Result, Void> w = new javax.swing.SwingWorker<>() {
                    @Override
                    protected KickstartFolder.Result doInBackground() {
                        try {
                            return KickstartFolder.scan(java.nio.file.Path.of(dir));
                        } catch (RuntimeException e) {
                            return KickstartFolder.scan(null);
                        }
                    }

                    @Override
                    protected void done() {
                        if (isCancelled() || !dir.equals(ksScanDir[0])) return;
                        try {
                            ksScan[0] = get();
                        } catch (Exception e) {
                            return;
                        }
                        ksDirField.setToolTipText(foundSummary(ksScan[0], null));
                        if (ksScanned[0] != null) ksScanned[0].run();
                    }
                };
                running = w;
                w.execute();
            }
        };
        ksDirBrowse.addActionListener(e -> {
            File chosen = chooseDirectory(dialog, config, ksDirField.getText(),
                    Messages.t("chooser.kickstartdir"));
            if (chosen != null) {
                ksDirField.setText(chosen.getAbsolutePath());
                ksDirField.setCaretPosition(ksDirField.getText().length());
            }
        });
        // Typing: the folder is read once the user stops for a moment.
        Timer ksTyping = new Timer(500, e -> ksRescan.run());
        ksTyping.setRepeats(false);
        ksDirField.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { ksTyping.restart(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { ksTyping.restart(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { ksTyping.restart(); }
        });
        ksRescan.run();

        // The six entries below describe the machine's hardware. With Expert off the
        // emulator decides them and the rows disappear entirely: someone who does not know
        // the Amiga has no way to choose between OCS and ECS, and seeing them read-only does
        // not help. They reappear, editable, as soon as Expert is switched on.

        // Processor (event-driven 68000/68010/68020): a change requires a cold restart. A
        // clocked model written by hand in the file shows as its event-driven twin.
        JComboBox<CpuModel> cpuCombo = new JComboBox<>(CpuModel.selectable());
        cpuCombo.setSelectedItem(config.cpuModel().toEventDriven());
        cpuCombo.setMaximumSize(dim(160, 26));
        cpuCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value,
                    int index, boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (value instanceof CpuModel model) setText(model.partNumber());
                return this;
            }
        });
        JLabel cpuLabel = addRow(system, 6, "label.cpu", cpuCombo, null);

        // OCS/ECS/AGA chipset: like the processor, a change requires a cold restart.
        JComboBox<Chipset> chipsetCombo = new JComboBox<>(Chipset.values());
        chipsetCombo.setSelectedItem(config.chipset());
        chipsetCombo.setMaximumSize(dim(160, 26));
        JLabel chipsetLabel = addRow(system, 7, "label.chipset", chipsetCombo, null);

        JComboBox<Integer> chipCombo = kbCombo(CHIP_RAM_OPTIONS, config.chipRamKb());
        JLabel chipLabel = addRow(system, 8, "label.chipram", chipCombo, null);

        JComboBox<Integer> slowCombo = kbCombo(SLOW_RAM_OPTIONS, config.slowRamKb());
        JLabel slowLabel = addRow(system, 9, "label.slowram", slowCombo, null);

        JComboBox<Integer> fastCombo = kbCombo(FAST_RAM_OPTIONS, config.fastRamKb());
        JLabel fastLabel = addRow(system, 10, "label.fastram", fastCombo, null);

        // The AmiJa graphics board: its video memory shares the Zorro II space with the Fast
        // RAM, hence its place next to it. Expert only, like the CD-ROM drive.
        // Beside it, in the same column, whether the emulator writes the board's monitor
        // file: the drop-down gives up the room, so the row ends where the others do.
        JComboBox<Integer> rtgCombo = kbCombo(RTG_VRAM_OPTIONS, config.storedRtgVramKb());
        JCheckBox rtgMonitorCheck = check(Messages.t("rtg.monitor"), config.rtgMonitorInstall());
        tip("rtg.monitor", rtgMonitorCheck);
        JPanel rtgRow = new JPanel(new BorderLayout(px(10), 0));
        rtgRow.setOpaque(false);
        rtgRow.add(rtgCombo, BorderLayout.CENTER);
        rtgRow.add(rtgMonitorCheck, BorderLayout.EAST);
        JLabel rtgLabel = addRow(system, 11, "label.rtg", rtgRow, null);
        tip("label.rtg", rtgCombo);
        Runnable rtgMonitorEnabled = () -> rtgMonitorCheck.setEnabled((Integer) rtgCombo.getSelectedItem() > 0);
        rtgCombo.addActionListener(e -> rtgMonitorEnabled.run());
        rtgMonitorEnabled.run();

        // Fast RAM and the board's video memory share the Zorro II space: each drop-down
        // offers only what fits next to the other's choice. On a machine without the board
        // (CD32, CDTV) the Fast RAM has the whole space.
        boolean[] boardApplies = { true };
        boolean[] linking = { false };
        Runnable linkZorro = () -> {
            if (linking[0]) return;
            linking[0] = true;
            try {
                int fast = (Integer) fastCombo.getSelectedItem();
                int rtg = (Integer) rtgCombo.getSelectedItem();
                int space = HardwareRules.ZORRO_II_KB;
                if (boardApplies[0] && fast + rtg > space) {
                    rtg = largestFitting(RTG_VRAM_OPTIONS, space - fast);
                }
                setKbOptions(fastCombo, FAST_RAM_OPTIONS, boardApplies[0] ? space - rtg : space, fast);
                setKbOptions(rtgCombo, RTG_VRAM_OPTIONS, space - fast, rtg);
            } finally {
                linking[0] = false;
            }
        };
        fastCombo.addActionListener(e -> linkZorro.run());
        rtgCombo.addActionListener(e -> linkZorro.run());
        linkZorro.run();

        // PAL/NTSC video mode: changing it requires restarting the emulator (handled by
        // Amija: an OK with a different mode forces a cold restart).
        JComboBox<VideoMode> videoModeCombo = new JComboBox<>(VideoMode.values());
        videoModeCombo.setSelectedItem(config.videoMode());
        videoModeCombo.setMaximumSize(dim(160, 26));
        JLabel videoLabel = addRow(system, 12, "label.videomode", videoModeCombo, null);

        // Standard machines, Expert only: each button sets the whole System section to that
        // model. With a Kickstart folder its ROMs are chosen as Auto mode would choose them;
        // without one the ROM fields keep what they hold, except a ROM that would make the
        // machine another one (a CDTV extended ROM, a CD32 Kickstart), which is cleared.
        JPanel presetRow = new JPanel(new java.awt.GridLayout(1, MachinePreset.values().length, px(6), 0));
        presetRow.setOpaque(false);
        for (MachinePreset preset : MachinePreset.values()) {
            JButton b = button(preset.label, false);
            tip("machine.preset", b);
            b.addActionListener(e -> {
                String dir = ksDirField.getText().trim();
                KickstartFolder.Result scan = dir.isEmpty() ? null
                        : ksScan[0] != null && dir.equals(ksScanDir[0]) ? ksScan[0]
                        : scanQuietly(dir);
                java.util.function.Function<KickstartFolder.Role, String> rom = role -> {
                    KickstartFolder.Found f = role == null || scan == null ? null : scan.get(role);
                    return f == null ? null : f.path().toString();
                };
                String ks = rom.apply(preset.kickstart);
                if (ks != null) {
                    kickField.setText(ks);
                } else if (preset != MachinePreset.CD32
                        && KickstartImage.isCd32Kickstart(kickField.getText().trim())) {
                    kickField.setText("");
                }
                kickField.setCaretPosition(0);
                String ext = rom.apply(preset.extRom);
                if (preset == MachinePreset.CD32) {
                    if (ext != null) cdExt.setText(ext);
                } else if (preset == MachinePreset.CDTV) {
                    if (ext != null) cdtvExt.setText(ext);
                } else {
                    cdtvExt.setText("");
                }
                cdExt.setCaretPosition(0);
                cdtvExt.setCaretPosition(0);
                a570Check.setSelected(false);
                cpuCombo.setSelectedItem(preset.cpu);
                chipsetCombo.setSelectedItem(preset.chipset);
                selectKb(chipCombo, preset.chipKb);
                selectKb(slowCombo, preset.slowKb);
                selectKb(fastCombo, 0);
                selectKb(rtgCombo, 0);
                videoModeCombo.setSelectedItem(VideoMode.PAL);
            });
            presetRow.add(b);
        }
        GridBagConstraints presetGc = new GridBagConstraints();
        presetGc.gridy = 13;
        presetGc.gridx = 0;
        presetGc.gridwidth = 3;
        presetGc.weightx = 1;
        presetGc.fill = GridBagConstraints.HORIZONTAL;
        presetGc.insets = new Insets(px(10), px(4), px(4), px(4));
        system.add(presetRow, presetGc);

        // -------------------------------------------------------------------
        // Section: Game ports
        // -------------------------------------------------------------------
        // Device plugged into each game port (mouse / real joystick / keyboard joystick /
        // empty). Applied live: no restart needed. With "Joystick (via keyboard)" the "..."
        // button appears next to the drop-down and opens that port's key configuration. The
        // two maps are edited as copies and written to the configuration only on confirm.
        //
        // In remote play the two ports have TWO OWNERS: the host gives one of them to the
        // guest, and from then on the guest decides what to plug into it and with which
        // keys. Each therefore has the drop-down of its own port and not of the other's;
        // otherwise whoever confirms the popup last would override the other's choice.
        JPanel ports = section(Messages.t("section.gameports"), "gameports", config);
        JoystickKeyMap[] joyKeyMaps = { config.joystickKeyMap(0), config.joystickKeyMap(1) };
        io.github.zolfrik.amija.input.JoypadMap[] joypadMap = { config.joypadMap() };
        // Whether the machine being configured is a CD32: its joystick port holds the pad
        // (set by syncAuto, which knows the Kickstart and the media).
        boolean[] cd32Machine = { false };

        // The button goes in the section's trailing column, the same in which the other
        // sections put their "...": it stays aligned with them and the drop-down keeps its
        // width whether the button is there or not.
        JComboBox<PortDevice> port0Combo = deviceCombo(config.portDevice(0), () -> false);
        JButton port0Keys = joystickKeysButton();
        JLabel port0Label = addRow(ports, 0, "label.port0", port0Combo, port0Keys);

        JComboBox<PortDevice> port1Combo = deviceCombo(config.portDevice(1), () -> cd32Machine[0]);
        JButton port1Keys = joystickKeysButton();
        JLabel port1Label = addRow(ports, 1, "label.port1", port1Combo, port1Keys);

        // A port switched off for no reason is a fault; with the reason written below it is
        // a rule. The row appears only when a session is really involved.
        JLabel portOwnerNote = label("");
        addRow(ports, 2, new JLabel(""), portOwnerNote, null);

        // A keyboard plugged into the CD32: shown only when the machine is one (see syncAuto).
        JCheckBox cdKeyboard = check(Messages.t("cd32.keyboard"), config.cd32Keyboard());
        tip("cd32.keyboard", cdKeyboard);
        addRow(ports, 3, cdKeyboard, null, null);

        // A keyboard plugged into the CDTV: shown only when the machine is one (see syncAuto).
        JCheckBox cdtvKeyboard = check(Messages.t("cdtv.keyboard"), config.cdtvKeyboard());
        tip("cdtv.keyboard", cdtvKeyboard);
        addRow(ports, 4, cdtvKeyboard, null, null);

        port0Keys.addActionListener(e -> JoystickKeysDialog.show(dialog, 0, joyKeyMaps));
        // On a CD32 the joystick port holds the pad: its keyboard keys carry the pad's names,
        // and a real controller gets its own button mapping.
        port1Keys.addActionListener(e -> {
            if (port1Combo.getSelectedItem() == PortDevice.JOYSTICK_REAL) {
                JoypadButtonsDialog.show(dialog, joypadMap);
            } else {
                JoystickKeysDialog.show(dialog, 1, joyKeyMaps, cd32Machine[0]);
            }
        });

        // A single place where the two rows realign: who owns which port, and the keys
        // button, which appears only on one's OWN port set to the keyboard joystick. Called
        // by the drop-downs and (because guest and host come and go while the popup is open)
        // by the timer of the "Remote play" section.
        Runnable syncPorts = () -> {
            int remotePort = remotePlay == null ? -1 : remotePlay.remoteGamePort();
            boolean hosting = remotePlay != null && remotePlay.isHosting();
            boolean guest = remotePlay != null && remotePlay.isGuest();
            // Hosting, the port given away is lost; as a guest only one's own port exists.
            boolean[] mine = {
                !(hosting && remotePort == 0) && !(guest && remotePort != 0),
                !(hosting && remotePort == 1) && !(guest && remotePort != 1),
            };
            port0Combo.setEnabled(mine[0]);
            port1Combo.setEnabled(mine[1]);
            port0Label.setEnabled(mine[0]);
            port1Label.setEnabled(mine[1]);
            setJoystickKeysButtonVisible(port0Keys, mine[0]
                    && port0Combo.getSelectedItem() == PortDevice.JOYSTICK_KEYBOARD);
            setJoystickKeysButtonVisible(port1Keys, mine[1]
                    && (port1Combo.getSelectedItem() == PortDevice.JOYSTICK_KEYBOARD
                        || (cd32Machine[0] && port1Combo.getSelectedItem() == PortDevice.JOYSTICK_REAL)));
            port1Keys.setToolTipText(Messages.t(
                    port1Combo.getSelectedItem() == PortDevice.JOYSTICK_REAL ? "joypad.tooltip"
                            : cd32Machine[0] ? "joykeys.tooltip.pad" : "joykeys.tooltip"));

            String note = null;
            if (guest && remotePort >= 0) {
                note = Messages.t("msg.ports.guestowns", Messages.t(portName(remotePort)),
                        Messages.t(portName(1 - remotePort)));
            } else if (hosting && remotePort >= 0) {
                note = Messages.t("msg.ports.hostgaveaway", Messages.t(portName(remotePort)));
            }
            portOwnerNote.setText(note == null ? ""
                    : "<html><body style='width: 320px'>" + note + "</body></html>");
            setRowVisible(note != null, portOwnerNote);
        };
        port0Combo.addActionListener(e -> syncPorts.run());
        port1Combo.addActionListener(e -> syncPorts.run());
        syncPorts.run();

        // -------------------------------------------------------------------
        // Section: Floppy drives
        // -------------------------------------------------------------------
        JPanel drives = section(Messages.t("section.drives"));
        JCheckBox[] driveEnabled = new JCheckBox[4];
        JTextField[] driveDisk   = new JTextField[4];
        JToggleButton[] driveReadOnly = new JToggleButton[4];
        // The functions that realign a row's controls to its state. Also needed from outside:
        // when Auto mode's single list pours its media in here, setSelected/setText fire no
        // events and nobody would call them.
        java.util.List<Runnable> classicSyncs = new java.util.ArrayList<>();
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            JCheckBox enabled = check(Messages.t("drive.connected", i), config.driveEnabled(i));
            JTextField disk = textField(config.driveDisk(i) == null ? "" : config.driveDisk(i));
            JButton diskBrowse = browseButton();
            JToggleButton diskReadOnly = readOnlyButton(config.driveReadOnly(i));
            JButton diskEject = ejectButton();

            // The disk path is editable only if the drive is connected; the eject button is
            // active only if there really is a disk.
            Runnable sync = () -> {
                boolean on = enabled.isSelected();
                disk.setEnabled(on);
                diskBrowse.setEnabled(on);
                diskReadOnly.setEnabled(on);
                diskEject.setEnabled(on && !disk.getText().trim().isEmpty());
            };
            diskBrowse.addActionListener(e -> {
                browse(dialog, config, BrowseKind.FLOPPY, disk, Messages.t("chooser.disk"), "adf", "ipf", "zip");
                if (isZipPath(disk.getText())) diskReadOnly.setSelected(true);
                sync.run();
            });
            // Eject: clears the field. The difference from the current state is applied to
            // the real disk when confirming with OK (the actual eject).
            diskEject.addActionListener(e -> {
                disk.setText("");
                disk.setCaretPosition(0);
                sync.run();
            });
            enabled.addActionListener(e -> sync.run());
            classicSyncs.add(sync);
            sync.run();

            // "..." and "Eject" side by side in the trailing column (eject on the right).
            JPanel trailing = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 4, 0));
            trailing.setOpaque(false);
            trailing.add(diskBrowse);
            trailing.add(diskReadOnly);
            trailing.add(diskEject);

            driveEnabled[idx] = enabled;
            driveDisk[idx] = disk;
            driveReadOnly[idx] = diskReadOnly;
            tip("drive.connected", enabled, disk);
            addRow(drives, i, enabled, disk, trailing);
        }

        // -------------------------------------------------------------------
        // Section: Hard disks, four units mounted in order: each holds a hard disk image
        // or a folder of this computer, never both (the type chosen in the row's combo).
        // -------------------------------------------------------------------
        JPanel hds = section(Messages.t("section.harddisks"));
        int hdCount = AmigaConfig.HD_SLOTS;
        @SuppressWarnings("unchecked")
        JComboBox<String>[] hdKind = new JComboBox[hdCount];
        JTextField[] hdDisk   = new JTextField[hdCount];
        JToggleButton[] hdReadOnly = new JToggleButton[hdCount];
        JCheckBox[] hdBoot = new JCheckBox[hdCount];
        for (int i = 0; i < hdCount; i++) {
            JComboBox<String> kind = new JComboBox<>(new String[] {
                    Messages.t("hd.kind.hdf", i + 1), Messages.t("hd.kind.folder", i + 1) });
            kind.setSelectedIndex(config.hdKind(i) == AmigaConfig.HdKind.FOLDER ? 1 : 0);
            JTextField disk = textField(config.hdPath(i) == null ? "" : config.hdPath(i));
            JButton diskBrowse = browseButton();
            JToggleButton diskReadOnly = readOnlyButton(config.hdReadOnly(i));
            JCheckBox boot = check(Messages.t("hd.boot"),
                    config.storedHdBootPriority(i) > AmigaConfig.NO_BOOT);
            JButton diskEject = ejectButton();
            JButton diskNew = new JButton(NEW_ICON);
            diskNew.setFocusPainted(false);
            styleDriveToolButton(diskNew);

            Runnable sync = () -> {
                boolean has = !disk.getText().trim().isEmpty();
                diskNew.setVisible(kind.getSelectedIndex() == 0);
                diskReadOnly.setEnabled(has);
                boot.setEnabled(has);
                diskEject.setEnabled(has);
            };
            // Changing the type empties the unit: an image path is no folder, and vice versa.
            kind.addActionListener(e -> {
                boolean folder = kind.getSelectedIndex() == 1;
                String path = disk.getText().trim();
                if (!path.isEmpty() && new File(path).isDirectory() != folder) disk.setText("");
                sync.run();
            });
            diskBrowse.addActionListener(e -> {
                if (kind.getSelectedIndex() == 1) {
                    File chosen = chooseDirectory(dialog, config, disk.getText(),
                            Messages.t("chooser.hostfs"));
                    if (chosen != null) {
                        disk.setText(chosen.getAbsolutePath());
                        disk.setCaretPosition(disk.getText().length());
                    }
                } else {
                    browse(dialog, config, BrowseKind.HDF, disk, Messages.t("chooser.hdf"), "hdf");
                }
                sync.run();
            });
            diskEject.addActionListener(e -> {
                disk.setText("");
                disk.setCaretPosition(0);
                sync.run();
            });
            // A new, empty image, written where the user says and put in this unit.
            diskNew.addActionListener(e -> {
                File made = NewHardDiskDialog.show(dialog, config);
                if (made != null) {
                    disk.setText(made.getAbsolutePath());
                    disk.setCaretPosition(disk.getText().length());
                    diskReadOnly.setSelected(false);
                    boot.setSelected(true);
                }
                sync.run();
            });
            disk.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
                @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { sync.run(); }
                @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { sync.run(); }
                @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { sync.run(); }
            });
            classicSyncs.add(sync);
            sync.run();

            JPanel trailing = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 4, 0));
            trailing.setOpaque(false);
            trailing.add(diskBrowse);
            trailing.add(diskReadOnly);
            trailing.add(diskEject);
            // The button's place stays when it is hidden, so Boot lines up on every row.
            JPanel newSlot = new JPanel(new java.awt.BorderLayout());
            newSlot.setOpaque(false);
            newSlot.setPreferredSize(driveToolButtonSize());
            newSlot.add(diskNew);
            trailing.add(newSlot);
            trailing.add(boot);

            hdKind[i] = kind;
            hdDisk[i] = disk;
            hdReadOnly[i] = diskReadOnly;
            hdBoot[i] = boot;
            tip("hd.unit", kind, disk);
            tip("hd.boot", boot);
            tip("hd.new", diskNew);
            addRow(hds, i, kind, disk, trailing);
        }

        // -------------------------------------------------------------------
        // Section: WHDLoad (.lha archive started automatically)
        // -------------------------------------------------------------------
        JPanel whd = section(Messages.t("section.whdload"));
        JCheckBox whdEnabled = check(Messages.t("whdload.enabled"), config.whdloadEnabled());
        JTextField whdFile = textField(config.whdloadFile() == null ? "" : config.whdloadFile());
        JButton whdBrowse = browseButton();
        JButton whdEject = ejectButton();

        Runnable whdSync = () -> {
            boolean on = whdEnabled.isSelected();
            whdFile.setEnabled(on);
            whdBrowse.setEnabled(on);
            whdEject.setEnabled(on && !whdFile.getText().trim().isEmpty());
        };
        whdBrowse.addActionListener(e -> {
            browse(dialog, config, BrowseKind.WHDLOAD, whdFile, Messages.t("chooser.whdload"), "lha", "lzh");
            whdSync.run();
            // Point of need: the archive chosen will not run without the WHDLoad system
            // files, which AmiJa cannot redistribute. Here the question makes sense, not at
            // the first start, where it would be asked even of those who will never use them.
            if (!whdFile.getText().trim().isEmpty() && !new WhdLoadManager().isAvailable()) {
                int answer = JOptionPane.showConfirmDialog(dialog,
                        Messages.t("assets.whdload.offer"), Messages.t("assets.title"),
                        JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);
                if (answer == JOptionPane.YES_OPTION) {
                    AssetDownloadDialog.show(dialog, config);
                    hideAssetsIfInstalled(assetsRef[0], config);
                }
            }
        });
        whdEject.addActionListener(e -> {
            whdFile.setText("");
            whdFile.setCaretPosition(0);
            whdSync.run();
        });
        whdEnabled.addActionListener(e -> whdSync.run());
        classicSyncs.add(whdSync);
        whdSync.run();

        JPanel whdTrailing = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 4, 0));
        whdTrailing.setOpaque(false);
        whdTrailing.add(whdBrowse);
        whdTrailing.add(whdEject);
        tip("whdload.enabled", whdEnabled, whdFile);
        addRow(whd, 0, whdEnabled, whdFile, whdTrailing);

        // -------------------------------------------------------------------
        // Section: CD32, the disc and the keyboard. Expert only, and only when the Kickstart
        // of the System section is the CD32's; in Auto the disc is an entry of the drive list.
        // -------------------------------------------------------------------
        JPanel cd32Panel = section(Messages.t("section.cd32"));
        JTextField cdDisc = textField(config.cdImage() == null ? "" : config.cdImage());
        JButton cdBrowse = browseButton();
        JButton cdEject = ejectButton();
        Runnable cdSync = () -> cdEject.setEnabled(!cdDisc.getText().trim().isEmpty());
        cdBrowse.addActionListener(e -> {
            browse(dialog, config, BrowseKind.MEDIA, cdDisc, Messages.t("chooser.cd32disc"),
                    "cue", "iso", "zip");
            cdSync.run();
        });
        cdEject.addActionListener(e -> {
            cdDisc.setText("");
            cdSync.run();
        });
        cdSync.run();
        JPanel cdTrailing = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 4, 0));
        cdTrailing.setOpaque(false);
        cdTrailing.add(cdBrowse);
        cdTrailing.add(cdEject);
        JLabel cdLabel = label(Messages.t("cd32.disc"));
        tip("cd32.disc", cdLabel, cdDisc);
        addRow(cd32Panel, 0, cdLabel, cdDisc, cdTrailing);

        // -------------------------------------------------------------------
        // Section: the CD-ROM drive of a floppy machine (served by the AmiJa bridge board).
        // Expert only.
        // -------------------------------------------------------------------
        JPanel hostPanel = section(Messages.t("section.hostfs"));
        JCheckBox cdromCheck = check(Messages.t("hostfs.cdrom"), config.storedCdromEnabled());
        JTextField cdromImage = textField(config.cdromImage() == null ? "" : config.cdromImage());
        JButton cdromBrowse = browseButton();
        JButton cdromEject = ejectButton();
        Runnable cdromSync = () -> {
            boolean on = cdromCheck.isSelected();
            cdromImage.setEnabled(on);
            cdromBrowse.setEnabled(on);
            cdromEject.setEnabled(on && !cdromImage.getText().trim().isEmpty());
        };
        cdromCheck.addActionListener(e -> cdromSync.run());
        cdromBrowse.addActionListener(e -> {
            browse(dialog, config, BrowseKind.MEDIA, cdromImage, Messages.t("chooser.cdrom"),
                    "cue", "iso", "zip");
            cdromSync.run();
        });
        cdromEject.addActionListener(e -> {
            cdromImage.setText("");
            cdromSync.run();
        });
        cdromSync.run();
        JPanel cdromTrailing = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 4, 0));
        cdromTrailing.setOpaque(false);
        cdromTrailing.add(cdromBrowse);
        cdromTrailing.add(cdromEject);
        tip("hostfs.cdrom", cdromCheck, cdromImage);
        addRow(hostPanel, 0, cdromCheck, cdromImage, cdromTrailing);


        // -------------------------------------------------------------------
        // Section: Drives, the single list of Auto mode, which replaces the three sections
        // above. See DriveList.
        // -------------------------------------------------------------------
        JPanel media = section(Messages.t("section.media"));
        DriveList driveList = new DriveList(dialog, config, media, hardware);
        driveList.seed(MediaSet.fromConfig(config));

        // A machine running on the built-in ROM is a stand-in until a Kickstart is found: once
        // the folder holds one, the stand-in's drives are no longer listed as present, and
        // the list starts from its generic empty entry.
        String runningKs = config.kickstartPath();
        boolean runningBuiltin = hardware != null
                && (runningKs.isEmpty() || !new File(runningKs).isFile());
        // Likewise a machine configured in Expert stops being the one the list describes when
        // Expert is switched off: Auto builds its own.
        boolean[] leftExpert = { false };
        ksScanned[0] = () -> driveList.setLiveDrivesReplaced(leftExpert[0]
                || (runningBuiltin && !ksDirField.getText().trim().isEmpty()
                && hasSocketKickstart(ksScan[0])));
        ksScanned[0].run();

        // The media as the three classic sections see them, and how to put them back: the
        // two directions of the exchange with the single list.
        java.util.function.Supplier<MediaSet> classicMedia = () -> {
            MediaSet s = new MediaSet();
            for (int i = 0; i < 4; i++) {
                s.floppyDisk[i] = driveDisk[i].getText();
                s.floppyConnected[i] = driveEnabled[i].isSelected();
                s.floppyReadOnly[i] = driveReadOnly[i].isSelected();
            }
            for (int u = 0; u < hdCount; u++) {
                s.hdDisk[u] = hdDisk[u].getText();
                s.hdFolder[u] = hdKind[u].getSelectedIndex() == 1;
                s.hdReadOnly[u] = hdReadOnly[u].isSelected();
            }
            s.whdloadEnabled = whdEnabled.isSelected();
            s.whdloadFile = whdFile.getText();
            s.cdImage = cdDisc.getText();
            return s;
        };
        java.util.function.Consumer<MediaSet> applyToClassic = s -> {
            for (int i = 0; i < 4; i++) {
                driveDisk[i].setText(s.floppyDisk[i] == null ? "" : s.floppyDisk[i]);
                driveDisk[i].setCaretPosition(0);
                driveEnabled[i].setSelected(s.floppyConnected[i]);
                driveReadOnly[i].setSelected(s.floppyReadOnly[i]);
            }
            for (int u = 0; u < hdCount; u++) {
                // The type first: changing it empties the path field.
                hdKind[u].setSelectedIndex(s.hdFolder[u] ? 1 : 0);
                hdDisk[u].setText(s.hdDisk[u] == null ? "" : s.hdDisk[u]);
                hdDisk[u].setCaretPosition(0);
                hdReadOnly[u].setSelected(s.hdReadOnly[u]);
            }
            whdEnabled.setSelected(s.whdloadEnabled);
            whdFile.setText(s.whdloadFile == null ? "" : s.whdloadFile);
            whdFile.setCaretPosition(0);
            cdDisc.setText(s.cdImage == null ? "" : s.cdImage);
            cdDisc.setCaretPosition(0);
            // setSelected/setText fire no events: the row controls must be realigned by
            // hand, or they would stay enabled as before.
            classicSyncs.forEach(Runnable::run);
        };

        // -------------------------------------------------------------------
        // Wiring of "Expert mode" (first entry of the System section).
        //
        // It is here, not up there, because it must know both views of the media: the three
        // classic sections and the single list. Switching Expert on or off swaps the views
        // passing along what the user chose, so a game just put in the list does not vanish
        // when changing one's mind about the mode.
        // -------------------------------------------------------------------
        // Whether the Kickstart field names the CD32's Kickstart; the file is read again only
        // when the text changes.
        String[] cdtvChecked = { null };
        boolean[] cdtvRom = { false };
        java.util.function.BooleanSupplier extIsCdtv = () -> {
            String path = cdtvExt.getText().trim();
            if (!path.equals(cdtvChecked[0])) {
                cdtvChecked[0] = path;
                cdtvRom[0] = KickstartImage.isCdtvExtendedRom(path);
            }
            return cdtvRom[0];
        };
        // The console the disc of the Auto list is made for, read again only when it changes.
        String[] discChecked = { null };
        boolean[] discCdtv = { false };
        java.util.function.BooleanSupplier listHasCdtvDisc = () -> {
            String path = driveList.cdPath();
            if (path == null) return false;
            if (!path.equals(discChecked[0])) {
                discChecked[0] = path;
                discCdtv[0] = io.github.zolfrik.amija.media.CdImage.console(java.nio.file.Path.of(path))
                        == io.github.zolfrik.amija.media.CdImage.Console.CDTV;
            }
            return discCdtv[0];
        };
        String[] kickChecked = { null };
        boolean[] kickCd32 = { false };
        java.util.function.BooleanSupplier kickIsCd32 = () -> {
            String path = kickField.getText().trim();
            if (!path.equals(kickChecked[0])) {
                kickChecked[0] = path;
                kickCd32[0] = KickstartImage.isCd32Kickstart(path);
            }
            return kickCd32[0];
        };
        boolean guestPopup = remotePlay != null && remotePlay.isGuest();
        Runnable syncAuto = () -> {
            boolean simple = simpleMode.getAsBoolean();
            // In Expert a CD32 Kickstart makes the machine a CD32: the extended ROM appears
            // under it, the CD32 section appears, and what the CD32 fixes or lacks goes
            // away (processor, chipset, Chip and Slow RAM, floppy drives, hard disks,
            // WHDLoad). Fast RAM stays: some discs need an expanded CD32.
            boolean cd32 = !simple && kickIsCd32.getAsBoolean();
            // In Expert a CDTV extended ROM makes the machine a CDTV, with the same rows gone.
            boolean cdtv = !simple && !cd32 && extIsCdtv.getAsBoolean();
            // An A500 with an A570 keeps its floppy drives, its keyboard and its Fast RAM.
            boolean a570 = cdtv && a570Check.isSelected();
            boolean cdMachine = cd32 || cdtv;
            expertCheck.setToolTipText(expertTip(config, simple));
            setRowVisible(!simple, kickLabel, kickField, kickBrowse);
            setRowVisible(cd32, cdExtLabel, cdExt, cdExtBrowse);
            setRowVisible(!simple && !cd32, cdtvExtLabel, cdtvExt, cdtvExtBrowse);
            a570Check.setVisible(A570_OFFERED && cdtv);
            setRowVisible(simple, ksDirLabel, ksDirField, ksDirBrowse);
            // Outside Expert the emulator decides the hardware: the rows are not needed.
            setRowVisible(!simple && !cdMachine, chipLabel, chipCombo);
            setRowVisible(!simple && !cdMachine, slowLabel, slowCombo);
            setRowVisible(!simple && (!cdMachine || cd32 || a570), fastLabel, fastCombo);
            setRowVisible(!simple && !cdMachine, rtgLabel, rtgRow);
            boardApplies[0] = !cdMachine;
            linkZorro.run();
            setRowVisible(!simple, videoLabel, videoModeCombo);
            setRowVisible(!simple, presetRow);
            setRowVisible(!simple && !cdMachine, chipsetLabel, chipsetCombo);
            setRowVisible(!simple && (!cdMachine || cd32), cpuLabel, cpuCombo);
            // A single list instead of the three sections per media type.
            media.setVisible(simple);
            drives.setVisible(!simple && (!cdMachine || a570));
            hds.setVisible(!simple && !cdMachine);
            whd.setVisible(!simple && !cdMachine);
            // In Auto a CD disc goes in the list of drives like any other medium.
            cd32Panel.setVisible(cdMachine);
            hostPanel.setVisible(!simple && !cdMachine);
            setSectionTitle(cd32Panel, Messages.t(cdtv ? "section.cdtv" : "section.cd32"));
            cdLabel.setText(Messages.t(cdtv ? "cdtv.disc" : "cd32.disc"));
            tip(cdtv ? "cdtv.disc" : "cd32.disc", cdLabel, cdDisc);
            // The CD32 keyboard: in Expert with the CD32 Kickstart, in Auto with a CD32 disc in
            // the list (the machine Auto builds then boots the CD32 Kickstart); the CDTV one
            // likewise. A guest has no machine of its own.
            boolean autoCdtv = simple && driveList.hasCd() && listHasCdtvDisc.getAsBoolean();
            cd32Machine[0] = cd32 || (simple && driveList.hasCd() && !autoCdtv);
            cdKeyboard.setVisible(!guestPopup && cd32Machine[0]);
            cdtvKeyboard.setVisible(!guestPopup && ((cdtv && !a570) || autoCdtv));
            // The joystick port's names and its "..." follow the machine.
            syncPorts.run();
            port1Combo.repaint();
            Container box = media.getParent();
            if (box != null) {
                box.revalidate();
                box.repaint();
            }
        };

        // The list tells when a CD32 disc comes or goes.
        driveList.setOnChange(syncAuto);

        // The Kickstart and CDTV extended ROM fields are checked again at every edit.
        javax.swing.event.DocumentListener resync = new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { syncAuto.run(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { syncAuto.run(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { syncAuto.run(); }
        };
        kickField.getDocument().addDocumentListener(resync);
        cdtvExt.getDocument().addDocumentListener(resync);
        a570Check.addActionListener(e -> syncAuto.run());

        // Switching Expert off when the popup opened in Expert starts Auto from an empty list:
        // the media of the machine configured by hand are not carried over and are ejected
        // when the choice is applied (host folders, which Auto does not mount, keep their
        // units). They come back if Expert is switched on again before anything is listed.
        boolean openedInExpert = !config.autoEnabled();
        MediaSet[] expertMedia = { null };
        expertCheck.addActionListener(e -> {
            if (simpleMode.getAsBoolean()) {
                if (openedInExpert) {
                    expertMedia[0] = classicMedia.get();
                    leftExpert[0] = true;
                    ksScanned[0].run();
                    driveList.seed(new MediaSet());
                } else {
                    driveList.seed(classicMedia.get());
                }
            } else {
                // Switching Expert on brings back the system settings chosen by hand, left
                // untouched in the file for as long as the machine configured itself; the
                // media instead are those of the list, or the ones left behind if the list
                // is still empty.
                boolean back = leftExpert[0] && expertMedia[0] != null && !driveList.hasMedia();
                applyToClassic.accept(back ? expertMedia[0] : driveList.toMediaState());
                leftExpert[0] = false;
                ksScanned[0].run();
                selectKb(chipCombo, config.storedChipRamKb());
                selectKb(slowCombo, config.storedSlowRamKb());
                selectKb(fastCombo, config.storedFastRamKb());
                videoModeCombo.setSelectedItem(config.storedVideoMode());
                chipsetCombo.setSelectedItem(config.storedChipset());
                cpuCombo.setSelectedItem(config.storedCpuModel().toEventDriven());
            }
            syncAuto.run();
        });

        // -------------------------------------------------------------------
        // Section: optional third-party files (download assistant). Material AmiJa cannot
        // redistribute and the user can have downloaded from the official sites. See
        // THIRD-PARTY-NOTICES.md section 5.
        //
        // If they are all installed already, the section has nothing left to offer: it is
        // omitted entirely (assets == null) instead of offering an assistant that would only
        // show "Already installed". The state is read again when the assistant closes, so
        // the section disappears as soon as every package is installed.
        // -------------------------------------------------------------------
        JPanel assets = null;
        if (!allAssetsInstalled(config)) {
            assets = section(Messages.t("section.assets"));
            assetsRef[0] = assets;
            JButton assetsOpen = button(Messages.t("assets.open"), false);
            assetsOpen.addActionListener(e -> {
                AssetDownloadDialog.show(dialog, config);
                hideAssetsIfInstalled(assetsRef[0], config);
            });
            addRow(assets, 0, "assets.label", null, assetsOpen);
            tip("assets.label", assetsOpen);
        }

        // -------------------------------------------------------------------
        // Section: Audio / Video
        // -------------------------------------------------------------------
        JPanel av = section(Messages.t("section.av"), "av", config);

        // Rendering (first entry): software (Java2D) or OpenGL (LWJGL, ready for shaders).
        JComboBox<RendererType> rendererCombo = new JComboBox<>(RendererType.values());
        rendererCombo.setSelectedItem(config.renderer());
        rendererCombo.setMaximumSize(dim(220, 26));
        rendererCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value,
                    int index, boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (value instanceof RendererType type) {
                    setText(Messages.t("renderer." + type.configValue()));
                }
                return this;
            }
        });
        addRow(av, 0, "label.renderer", rendererCombo, null);

        // RetroArch shader: filled with the presets in the "shaders" folder (+ "None").
        // Editable only with the OpenGL renderer.
        JComboBox<String> shaderCombo = new JComboBox<>(scanShaderNames());
        String curShader = config.shader();
        boolean shaderPresent = false;
        for (int i = 0; i < shaderCombo.getItemCount(); i++) {
            if (shaderCombo.getItemAt(i).equals(curShader)) { shaderPresent = true; break; }
        }
        shaderCombo.setSelectedItem(shaderPresent ? curShader : "none");
        shaderCombo.setMaximumSize(dim(220, 26));
        shaderCombo.setMaximumRowCount(16);
        shaderCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value,
                    int index, boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if ("none".equals(value)) {
                    setText(Messages.t("shader.none"));
                } else if (value != null) {
                    // A pack like the Mega Bezel brings hundreds of nested presets and the
                    // full path does not fit in a 220px drop-down. The last two parts are
                    // shown (enough to tell apart names repeated in different folders) and
                    // the full path goes in the tooltip.
                    String name = value.toString();
                    int last = name.lastIndexOf('/');
                    int prev = last < 0 ? -1 : name.lastIndexOf('/', last - 1);
                    setText(prev >= 0 ? name.substring(prev + 1) : name);
                    setToolTipText(name);
                }
                return this;
            }
        });
        // "..." button for the parameters of the selected shader.
        JButton shaderParamsBtn = button("...", false);
        styleDriveToolButton(shaderParamsBtn);
        shaderParamsBtn.setToolTipText(Messages.t("shaderParams.tooltip"));

        shaderParamsBtn.addActionListener(e -> {
            Object sel = shaderCombo.getSelectedItem();
            if (sel == null || "none".equals(sel)) return;
            java.nio.file.Path preset =
                    io.github.zolfrik.amija.display.render.gl.ShaderCatalog.resolve(sel.toString());
            if (preset != null) {
                ShaderParamsDialog.show(dialog, preset, shaderParamUpdater);
            }
        });

        // BorderLayout: the drop-down (CENTER) widens to fill the column, the "..." (EAST)
        // stays at the right edge. So drop-down + button have the same total width as the
        // other drop-downs, aligned both left and right.
        JPanel shaderRow = new JPanel(new BorderLayout(4, 0));
        shaderRow.setOpaque(false);
        shaderRow.add(shaderCombo, BorderLayout.CENTER);
        shaderRow.add(shaderParamsBtn, BorderLayout.EAST);
        JLabel shaderLabel = addRow(av, 1, "label.shader", shaderRow, null);

        // The row exists only with the OpenGL renderer. The "..." is enabled only for a real
        // shader (not "none") that is also the one currently applied, so the live preview of
        // the parameters matches.
        final String appliedShader = config.shader();
        Runnable syncShaderTools = () -> {
            boolean gl = rendererCombo.getSelectedItem() == RendererType.OPENGL;
            setRowVisible(gl, shaderLabel, shaderRow);
            Object sel = shaderCombo.getSelectedItem();
            boolean real = sel != null && !"none".equals(sel);
            shaderParamsBtn.setEnabled(gl && real && sel.equals(appliedShader));
        };
        rendererCombo.addActionListener(e -> syncShaderTools.run());
        shaderCombo.addActionListener(e -> syncShaderTools.run());
        syncShaderTools.run();

        // Shader of the graphics board's screen: the same as the chipset's, none, or a
        // preset of its own. Only with the OpenGL renderer and a graphics board.
        java.util.List<String> rtgShaderItems = new java.util.ArrayList<>();
        rtgShaderItems.add(AmigaConfig.RTG_SHADER_SAME);
        for (int i = 0; i < shaderCombo.getItemCount(); i++) rtgShaderItems.add(shaderCombo.getItemAt(i));
        JComboBox<String> rtgShaderCombo = new JComboBox<>(rtgShaderItems.toArray(new String[0]));
        String curRtgShader = config.rtgShader();
        rtgShaderCombo.setSelectedItem(rtgShaderItems.contains(curRtgShader)
                ? curRtgShader : AmigaConfig.RTG_SHADER_SAME);
        rtgShaderCombo.setMaximumSize(dim(220, 26));
        rtgShaderCombo.setMaximumRowCount(16);
        javax.swing.ListCellRenderer<? super String> shaderNames = shaderCombo.getRenderer();
        rtgShaderCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value,
                    int index, boolean isSelected, boolean cellHasFocus) {
                if (AmigaConfig.RTG_SHADER_SAME.equals(value)) {
                    super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                    setText(Messages.t("shader.rtg.same"));
                    return this;
                }
                @SuppressWarnings("unchecked")
                JList<String> l = (JList<String>) list;
                return shaderNames.getListCellRendererComponent(l, (String) value, index,
                        isSelected, cellHasFocus);
            }
        });
        JLabel rtgShaderLabel = addRow(av, 2, "label.shader.rtg", rtgShaderCombo, null);
        Runnable syncRtgShader = () -> setRowVisible(
                rendererCombo.getSelectedItem() == RendererType.OPENGL
                        && (Integer) rtgCombo.getSelectedItem() > 0,
                rtgShaderLabel, rtgShaderCombo);
        rendererCombo.addActionListener(e -> syncRtgShader.run());
        rtgCombo.addActionListener(e -> syncRtgShader.run());
        syncRtgShader.run();

        JComboBox<AmigaWindowMode> windowModeCombo = new JComboBox<>(AmigaWindowMode.values());
        windowModeCombo.setSelectedItem(config.windowMode());
        windowModeCombo.setMaximumSize(dim(220, 26));
        windowModeCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value,
                    int index, boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (value instanceof AmigaWindowMode mode) {
                    setText(Messages.t("windowMode." + mode.configValue()));
                }
                return this;
            }
        });
        addRow(av, 3, "label.windowMode", windowModeCombo, null);

        // Monitor to open the emulator on: indices 0..n-1 of the connected monitors (0 =
        // primary). The configured value stays selectable even if that monitor is not
        // connected right now, so it is not lost.
        int monitorCount = Math.max(1, AmigaDisplay.screenDevices().length);
        int selectedMonitor = config.monitorIndex();
        java.util.List<Integer> monitorItems = new java.util.ArrayList<>();
        for (int i = 0; i < monitorCount; i++) monitorItems.add(i);
        if (!monitorItems.contains(selectedMonitor)) monitorItems.add(selectedMonitor);
        JComboBox<Integer> monitorCombo =
                new JComboBox<>(monitorItems.toArray(new Integer[0]));
        monitorCombo.setSelectedItem(selectedMonitor);
        monitorCombo.setMaximumSize(dim(220, 26));
        JLabel monitorLabel = addRow(av, 4, "label.monitor", monitorCombo, null);
        // With a single monitor connected there is nothing to choose: the row is hidden and
        // the configured value is saved unchanged.
        setRowVisible(monitorCount > 1, monitorLabel, monitorCombo);

        JSpinner scalingSpinner = new JSpinner(
                new SpinnerNumberModel(config.integerScaling(), 1, null, 1));
        scalingSpinner.setPreferredSize(dim(56, 26));
        JCheckBox overscanCheck = check(Messages.t("label.overscan"), config.overscanEnabled());
        tip("label.overscan", overscanCheck);
        JPanel scalingWrap = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 0, 0));
        scalingWrap.setOpaque(false);
        scalingWrap.add(scalingSpinner);
        scalingWrap.add(javax.swing.Box.createHorizontalStrut(px(16)));
        scalingWrap.add(overscanCheck);
        addRow(av, 5, "label.integerScaling", scalingWrap, null);

        JSpinner soundSpinner = new JSpinner(
                new SpinnerNumberModel(config.floppySoundVolume(), 0, 10, 1));
        soundSpinner.setPreferredSize(dim(56, 26));
        JPanel soundWrap = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 0, 0));
        soundWrap.setOpaque(false);
        soundWrap.add(soundSpinner);
        addRow(av, 6, "label.sound", soundWrap, null);

        // -------------------------------------------------------------------
        // Section: GUI, the look of AmiJa's popup and windows, not of the emulated machine:
        // language, interface scale and the LED panel, which is an ornament of the window and
        // not a device. Future interface entries go here rather than in "System".
        // -------------------------------------------------------------------
        JPanel gui = section(Messages.t("section.gui"), "gui", config);

        JComboBox<String> langCombo = new JComboBox<>(new String[]{ "English", "Italiano" });
        langCombo.setSelectedIndex("it".equalsIgnoreCase(config.language()) ? 1 : 0);
        langCombo.setMaximumSize(dim(160, 26));
        addRow(gui, 0, "label.language", langCombo, null);

        // Scale of the interface only. Fractional: unlike the integer scaling of the emulated
        // window, here interpolation takes nothing away from anyone. Shown as a percentage
        // because that is how Windows presents the same idea in its display settings; the
        // file keeps a number (1, 1.25, ...). A value written by hand outside the list is
        // added rather than lost.
        java.util.List<Double> scaleItems = new java.util.ArrayList<>(
                java.util.List.of(1.0, 1.25, 1.5, 1.75, 2.0, 2.5, 3.0));
        double currentUiScale = config.uiScale();
        if (!scaleItems.contains(currentUiScale)) {
            scaleItems.add(currentUiScale);
            java.util.Collections.sort(scaleItems);
        }
        JComboBox<Double> uiScaleCombo =
                new JComboBox<>(scaleItems.toArray(new Double[0]));
        uiScaleCombo.setSelectedItem(currentUiScale);
        uiScaleCombo.setMaximumSize(dim(160, 26));
        uiScaleCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value,
                    int index, boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (value instanceof Double d) {
                    setText(Math.round(d * 100) + "%");
                }
                return this;
            }
        });
        addRow(gui, 1, "label.uiScale", uiScaleCombo, null);

        JCheckBox ledCheck = check(Messages.t("label.leds"), config.ledsVisible());
        tip("label.leds", ledCheck);
        addRow(gui, 2, ledCheck, null, null);

        // -------------------------------------------------------------------
        // Section: Saved state (the five slots, each with its picture and date)
        // -------------------------------------------------------------------
        JPanel state = stateSection(dialog, result, config, onSaveState, onLoadState);

        // -------------------------------------------------------------------
        // Section: Rewind (the bar over the last seconds of play)
        // -------------------------------------------------------------------
        JComboBox<Integer> rewindCombo = rewindSecondsCombo(config, rewind);
        JPanel rewindPanel = rewindSection(rewind, rewindCombo, config);

        // -------------------------------------------------------------------
        // Section: Remote play (docs/remote-play-plan.md section 9)
        // -------------------------------------------------------------------
        // It comes after the game ports because it is about them: the guest takes one. The
        // dialog passes it its widgets instead of duplicating them: they are the same, and
        // two copies would diverge at the first palette tweak.
        // The realignment of the game ports rides on this section's timer instead of having
        // its own: what makes it necessary (a guest connecting or dropping while the popup is
        // open) is exactly what that timer watches.
        // The null modem cable lives here too: a guest has no machine and therefore no port.
        RemotePlaySection.Built remotePlaySection = remotePlay == null ? null
                : RemotePlaySection.build(config, remotePlay,
                        remotePlay.isGuest() ? null : serial,
                        title -> section(title, "remoteplay", config),
                        widgets(dialog, result), syncPorts,
                        new RemotePlaySection.Ports() {
                            @Override public java.awt.Window owner() { return dialog; }
                            @Override public PortDevice device(int port) {
                                Object d = (port == 0 ? port0Combo : port1Combo).getSelectedItem();
                                return d instanceof PortDevice pd ? pd : PortDevice.NONE;
                            }
                            @Override public JoystickKeyMap keys(int port) {
                                return joyKeyMaps[port];
                            }
                            @Override public boolean cd32Pad(int port) {
                                return port == 1 && cd32Machine[0];
                            }
                        });

        // -------------------------------------------------------------------
        // Section: MiSTer (docs/groovy-mister-plan.md Phase 7). A guest has no machine whose
        // picture could go anywhere, so it does not get the section.
        // -------------------------------------------------------------------
        MisterSection.Built misterSection = mister == null
                || (remotePlay != null && remotePlay.isGuest()) ? null
                : MisterSection.build(config, mister,
                        title -> section(title, "mister", config), widgets(dialog, result));
        // Section: CRT on a second output (docs/real-crt-native-plan.md). Windows only, and
        // like the MiSTer's, not for a guest.
        CrtSection.Built crtSection = crt == null || !CrtSection.applies()
                || (remotePlay != null && remotePlay.isGuest()) ? null
                : CrtSection.build(config, crt,
                        title -> section(title, "crt", config), widgets(dialog, result));

        // -------------------------------------------------------------------
        // Scrollable content
        // -------------------------------------------------------------------
        JPanel content = new JPanel();
        content.setBackground(BG);
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setBorder(pad(14, 16, 14, 16));
        content.add(header());
        content.add(Box.createVerticalStrut(10));
        // Guest mode: this machine emulates NOTHING (plan section 3), so there is no machine
        // to configure. The related sections are not hidden, they are not built into the
        // container at all: the local ones remain (video, audio, interface), which do matter
        // to the guest, because crop, scaling, shaders and fullscreen are its own choice.
        boolean guestMode = remotePlay != null && remotePlay.isGuest();
        // Optional files come first: while something is missing, it is the first thing to see.
        if (assets != null && !guestMode) {
            content.add(assets);
        }
        if (!guestMode) {
            content.add(system);
            content.add(media);   // Auto mode: replaces the three sections below
            content.add(drives);
            content.add(hds);
            content.add(whd);
            content.add(cd32Panel);
            content.add(hostPanel);
        }
        // The game ports and Audio/Video follow the media, after ALL of them, i.e. also after
        // the per-type sections that in Expert mode replace the single list. The game ports
        // are there for the guest too, and that is the point: the port the host gave it is
        // filled by the guest. It needs one of the two rows (the other is the host's and
        // stays off), but without this section it would have no way to say it plays with a
        // joystick, or with which keys. They are its own, read from its amiga.properties.
        content.add(ports);
        content.add(av);
        // The saved state is the only section that sets nothing but acts on the running
        // machine.
        if (!guestMode) {
            content.add(state);
            if (rewindPanel != null) content.add(rewindPanel);
        }
        if (remotePlaySection != null) {
            content.add(remotePlaySection.panel());
        }
        if (misterSection != null) {
            content.add(misterSection.panel());
        }
        if (crtSection != null) {
            content.add(crtSection.panel());
        }
        content.add(gui);
        content.add(Box.createVerticalGlue());

        // Only now that the sections are in the container: the first pass decides which ones
        // are visible, and makes the popup consistent with the current mode.
        syncAuto.run();

        JScrollPane scroll = new JScrollPane(content,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getViewport().setBackground(BG);
        scroll.setBorder(null);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        // Visible size of the scrolling area: if the content is taller, the vertical scroll
        // bar appears.
        scroll.setPreferredSize(dim(580, 460));

        // -------------------------------------------------------------------
        // Button bar
        // -------------------------------------------------------------------
        JButton about      = button(Messages.t("button.about"), false);
        JButton screenshot = button(Messages.t("button.screenshot"), false);
        JButton paste      = button(Messages.t("button.paste"), false);
        JButton softReset = button(Messages.t("button.softreset"), false);
        JButton restart   = button(Messages.t("button.restart"), false);
        JButton quit      = button(Messages.t("button.quit"), false);
        JButton cancel    = button(Messages.t("button.cancel"), false);
        JButton ok        = button(Messages.t("button.ok"), true);

        // The buttons explain themselves too: the difference between "Soft Reset" and
        // "Restart" cannot be guessed, and someone opening the popup for the first time
        // deserves to know it before pressing.
        tip("button.about", about);
        tip("button.screenshot", screenshot);
        tip("button.paste", paste);
        tip("button.softreset", softReset);
        tip("button.restart", restart);
        tip("button.quit", quit);
        tip("button.cancel", cancel);
        tip("button.ok", ok);

        // "About": logo, version, author and address of the project. It touches nothing in
        // the configuration, so it needs neither to apply nor to close.
        about.addActionListener(e -> AboutDialog.show(dialog));

        // "Take Screenshot": saves the game window (not the popup) to screenshots/. Works
        // both in software (Java2D composition) and in OpenGL (glReadPixels).
        screenshot.addActionListener(e -> {
            java.io.File f = onScreenshot != null ? onScreenshot.get() : null;
            if (f != null) {
                JOptionPane.showMessageDialog(dialog,
                        Messages.t("screenshot.saved", f.getAbsolutePath()),
                        Messages.t("app.title"), JOptionPane.INFORMATION_MESSAGE);
            } else {
                JOptionPane.showMessageDialog(dialog, Messages.t("screenshot.failed"),
                        Messages.t("app.title"), JOptionPane.ERROR_MESSAGE);
            }
        });

        java.util.function.Consumer<AmigaConfig> applyTo = cfg -> {
            cfg.setAutoEnabled(simpleMode.getAsBoolean());
            // The Kickstart folder, and what it holds: the analysis made in the popup when it
            // is about this folder, otherwise a fresh one (only if the folder changed).
            String ksDir = ksDirField.getText().trim();
            cfg.setAutoKickstartDir(ksDir);
            if (ksScan[0] != null && ksDir.equals(ksScanDir[0])) {
                cfg.applyKickstartScan(ksScan[0]);
            } else {
                cfg.refreshKickstartFolder();
            }
            // With Expert off the system parameters are derived, not chosen: the saved ones
            // are NOT touched, so switching Expert on gives the user back exactly the machine
            // they configured by hand.
            if (!simpleMode.getAsBoolean()) {
                cfg.setKickstartPath(kickField.getText());
                cfg.setChipRamKb((Integer) chipCombo.getSelectedItem());
                cfg.setSlowRamKb((Integer) slowCombo.getSelectedItem());
                cfg.setFastRamKb((Integer) fastCombo.getSelectedItem());
                cfg.setVideoMode((VideoMode) videoModeCombo.getSelectedItem());
                cfg.setChipset((Chipset) chipsetCombo.getSelectedItem());
                cfg.setCpuModel((CpuModel) cpuCombo.getSelectedItem());
            }
            // The media come from the view the user has in front of them: the single list
            // with Expert off, the three per-type sections with Expert on.
            // The list of Auto mode holds images only: the host folders of the Expert rows,
            // which Auto does not mount, keep their units.
            MediaSet chosen = classicMedia.get();
            if (simpleMode.getAsBoolean()) {
                MediaSet list = driveList.toMediaState();
                list.keepFoldersOf(chosen);
                chosen = list;
            }
            chosen.toConfig(cfg);
            // The Boot boxes are Expert rows: Auto leaves the stored priorities alone.
            for (int i = 0; i < AmigaConfig.HD_SLOTS && !simpleMode.getAsBoolean(); i++) {
                // A ticked box boots at priority 0, as a hard disk partition does; the
                // priority set by hand in the configuration file is kept while it boots.
                int pri = cfg.storedHdBootPriority(i);
                if (!hdBoot[i].isSelected()) {
                    pri = AmigaConfig.NO_BOOT;
                } else if (pri == AmigaConfig.NO_BOOT) {
                    pri = 0;
                }
                cfg.setHdBootPriority(i, pri);
            }
            // Expert rows: in Auto they are hidden, and what they hold stays as it was.
            if (!simpleMode.getAsBoolean()) {
                cfg.setCdromEnabled(cdromCheck.isSelected());
                cfg.setRtgVramKb((Integer) rtgCombo.getSelectedItem());
                cfg.setRtgMonitorInstall(rtgMonitorCheck.isSelected());
                cfg.setCdromImage(cdromImage.getText().trim());
            }
            cfg.setCd32ExtRomPath(cdExt.getText().trim());
            cfg.setCd32Keyboard(cdKeyboard.isSelected());
            cfg.setCdtvExtRomPath(cdtvExt.getText().trim());
            cfg.setCdtvKeyboard(cdtvKeyboard.isSelected());
            cfg.setCdtvA570(a570Check.isSelected());
            cfg.setFloppySoundVolume((Integer) soundSpinner.getValue());
            cfg.setLedsVisible(ledCheck.isSelected());
            cfg.setOverscanEnabled(overscanCheck.isSelected());
            cfg.setWindowMode((AmigaWindowMode) windowModeCombo.getSelectedItem());
            cfg.setMonitorIndex((Integer) monitorCombo.getSelectedItem());
            cfg.setRenderer((RendererType) rendererCombo.getSelectedItem());
            cfg.setShader((String) shaderCombo.getSelectedItem());
            cfg.setRtgShader((String) rtgShaderCombo.getSelectedItem());
            cfg.setPortDevice(0, (PortDevice) port0Combo.getSelectedItem());
            cfg.setPortDevice(1, (PortDevice) port1Combo.getSelectedItem());
            cfg.setJoystickKeyMap(0, joyKeyMaps[0]);
            cfg.setJoystickKeyMap(1, joyKeyMaps[1]);
            cfg.setJoypadMap(joypadMap[0]);
            cfg.setLanguage(langCombo.getSelectedIndex() == 1 ? "it" : "en");
            cfg.setIntegerScaling((Integer) scalingSpinner.getValue());
            cfg.setUiScale((Double) uiScaleCombo.getSelectedItem());
            if (rewindPanel != null) cfg.setRewindSeconds((Integer) rewindCombo.getSelectedItem());
        };
        Runnable applyConfig = () -> applyTo.accept(config);

        // The choices are tried on a copy first: a machine whose Kickstart demands what the
        // rest of it lacks would not start, so the popup stays open and says what clashes.
        java.util.function.BooleanSupplier hardwareOk = () -> {
            AmigaConfig probe = config.copy();
            applyTo.accept(probe);
            java.util.List<HardwareRules.Conflict> conflicts = probe.hardwareConflicts();
            if (conflicts.isEmpty()) return true;
            JOptionPane.showMessageDialog(dialog, HardwareRules.describe(conflicts, probe, false),
                    Messages.t("app.title"), JOptionPane.WARNING_MESSAGE);
            return false;
        };

        softReset.addActionListener(e -> {
            if (!hardwareOk.getAsBoolean()) return;
            applyConfig.run();
            result[0] = Result.SOFT_RESET;
            dialog.dispose();
        });
        restart.addActionListener(e -> {
            if (!hardwareOk.getAsBoolean()) return;
            applyConfig.run();
            result[0] = Result.RESTART;
            dialog.dispose();
        });
        quit.addActionListener(e -> { result[0] = Result.QUIT; dialog.dispose(); });
        cancel.addActionListener(e -> { result[0] = Result.CANCEL; dialog.dispose(); });
        paste.addActionListener(e -> { result[0] = Result.PASTE_TEXT; dialog.dispose(); });
        ok.addActionListener(e -> {
            if (!hardwareOk.getAsBoolean()) return;
            // Applies the modified values to the AmigaConfig before closing.
            applyConfig.run();
            if (remotePlaySection != null) {
                remotePlaySection.applyToConfig().run();
            }
            if (crtSection != null) {
                crtSection.applyToConfig().run();
            }
            if (misterSection != null) {
                misterSection.applyToConfig().run();
            }
            // If a connection to a host was made during the popup, confirming means really
            // becoming the guest, i.e. unmounting the machine, which this dialog cannot do by
            // itself. It exits with the outcome that has it done outside.
            boolean joined = remotePlaySection != null
                    && remotePlaySection.outcome().get() == RemotePlaySection.Outcome.JOIN;
            result[0] = joined ? Result.REMOTE_PLAY_TRANSITION : Result.OK;
            dialog.dispose();
        });

        // Two rows. The first holds the tools, on the left; the second the ways out of the
        // popup: Quit on the left, the two resets in the middle, OK and Cancel on the right.
        JPanel buttons = new JPanel(new BorderLayout());
        buttons.setBackground(PANEL_BG);
        buttons.setBorder(pad(10, 16, 10, 16));

        JPanel tools = new JPanel(new FlowLayout(FlowLayout.LEFT));
        tools.setOpaque(false);
        tools.add(about);
        tools.add(screenshot);
        // Typing needs a machine with a keyboard: a guest has none of its own.
        if (!guestMode && hardware != null) {
            tools.add(paste);
        }

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT));
        left.setOpaque(false);
        left.add(quit);

        // "Reset" and "Restart" act on a machine, and a guest has none: the same reasons it
        // does not see the sections describing it. The screenshot it does have: it is taken
        // of the video it is watching, which is as much its own as anyone's.
        JPanel center = new JPanel(new FlowLayout(FlowLayout.CENTER));
        center.setOpaque(false);
        if (!guestMode) {
            center.add(softReset);
            center.add(restart);
        }

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        right.setOpaque(false);
        right.add(ok);
        right.add(cancel);

        // Three equal columns, so the middle group sits at the true centre of the bar
        // whatever the widths of the two side groups.
        JPanel exits = new JPanel(new java.awt.GridLayout(1, 3));
        exits.setOpaque(false);
        exits.add(left);
        exits.add(center);
        exits.add(right);

        buttons.add(tools, BorderLayout.NORTH);
        buttons.add(exits, BorderLayout.SOUTH);

        // -------------------------------------------------------------------
        // Assemblaggio finale
        // -------------------------------------------------------------------
        dialog.getContentPane().setBackground(BG);
        dialog.getContentPane().setLayout(new BorderLayout());
        dialog.getContentPane().add(scroll, BorderLayout.CENTER);
        dialog.getContentPane().add(buttons, BorderLayout.SOUTH);

        // ESC = Annulla, INVIO = OK.
        dialog.getRootPane().setDefaultButton(ok);
        dialog.getRootPane().registerKeyboardAction(
                e -> { result[0] = Result.CANCEL; dialog.dispose(); },
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);

        dialog.pack();
        dialog.setMinimumSize(dim(560, 320));
        // Wide enough at opening for every button of the Expert rows to be visible.
        if (dialog.getWidth() < px(DEFAULT_WIDTH)) {
            dialog.setSize(px(DEFAULT_WIDTH), dialog.getHeight());
        }
        fitToScreen(dialog);
        dialog.setLocationRelativeTo(parent);
        prepareDialogFocus(dialog, ok);
        dialog.setVisible(true); // bloccante (modale)

        // The timer of the "Remote play" section is stopped here and not in its close
        // listener: a Swing Timer is not tied to the window's life cycle and would keep
        // ticking on the EDT for the life of the process, once for every time the popup was
        // opened.
        if (remotePlaySection != null) {
            remotePlaySection.dispose().run();
        }
        if (crtSection != null) {
            crtSection.dispose().run();
        }
        if (misterSection != null) {
            misterSection.dispose().run();
        }
        return result[0];
    }

    /**
     * Shrinks the popup to what fits on the screen, if it exceeds it after {@code pack()}.
     *
     * <p>The content is already inside a scrolling pane, so shrinking hides nothing: it
     * scrolls. Otherwise the buttons at the bottom (OK, Cancel, Restart) end up off screen
     * and the popup becomes unusable, because it is not resizable and the buttons are the
     * only way to confirm.
     *
     * <p>A high integer scaling on a small screen is enough to hit it; the fractional
     * interface scale only makes it easier to reach.
     *
     * <p>The <em>work area</em> is used, not the screen bounds, so the popup does not end up
     * under the taskbar.
     */
    private static void fitToScreen(JDialog dialog) {
        Rectangle usable = GraphicsEnvironment.getLocalGraphicsEnvironment()
                .getMaximumWindowBounds();
        int w = Math.min(dialog.getWidth(), usable.width - px(20));
        int h = Math.min(dialog.getHeight(), usable.height - px(20));
        if (w < dialog.getWidth() || h < dialog.getHeight()) {
            dialog.setSize(w, h);
        }
    }

    private static void prepareDialogFocus(JDialog dialog, Component initialFocus) {
        dialog.setAutoRequestFocus(true);
        dialog.setFocusableWindowState(true);
        dialog.setAlwaysOnTop(true);
        dialog.addWindowListener(new WindowAdapter() {
            @Override
            public void windowOpened(WindowEvent e) {
                requestDialogFocus(dialog, initialFocus);
            }

            @Override
            public void windowClosed(WindowEvent e) {
                dialog.setAlwaysOnTop(false);
            }
        });
    }

    private static void requestDialogFocus(JDialog dialog, Component initialFocus) {
        javax.swing.SwingUtilities.invokeLater(() -> {
            dialog.toFront();
            dialog.requestFocus();
            if (initialFocus != null) {
                initialFocus.requestFocusInWindow();
            } else {
                dialog.requestFocusInWindow();
            }
        });
        javax.swing.Timer timer = new javax.swing.Timer(120, e -> {
            dialog.toFront();
            if (initialFocus != null && !initialFocus.hasFocus()) {
                initialFocus.requestFocusInWindow();
            }
        });
        timer.setRepeats(false);
        timer.start();
    }

    // =========================================================================
    // Widget construction
    // =========================================================================

    private static JPanel header() {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel title = new JLabel(Messages.t("header.title"));
        title.setForeground(FG);
        title.setFont(derive(title.getFont(), Font.BOLD, 18f));
        title.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel sub = new JLabel(Messages.t("header.subtitle"));
        sub.setForeground(new Color(0xA8, 0xAC, 0xB3));
        sub.setFont(derive(sub.getFont(), Font.PLAIN, 11f));
        sub.setAlignmentX(Component.LEFT_ALIGNMENT);

        p.add(title);
        p.add(Box.createVerticalStrut(2));
        p.add(sub);
        return p;
    }

    // =========================================================================
    // "Saved state" section
    // =========================================================================

    /**
     * The section of the state slots: one tab per slot ({@link SaveStateManager#SLOT_COUNT}
     * in all), each with the picture of the machine as it was when that state was taken and
     * the moment it happened. The buttons are below the tabs and always act on the open slot.
     *
     * <p>The chosen tab is not a pending change: it is written to the configuration at once
     * ({@code savestate.slot}), because that is where "Save state" and "Load state", which
     * act immediately with the popup open, read which slot to use. For the same reason it
     * stays valid even if the popup closes with Cancel.
     *
     * <p>Pictures, dates and tab titles are re-read from disk at every operation, so the
     * section always shows the real slots and not those there were when the popup opened.
     * The title of an occupied tab carries a dot: which slots are full can be seen without
     * opening them one by one.
     *
     * <p>Loading may not end here: if the state requires a machine different from the
     * running one, the popup closes with {@link Result#STATE_RESTORE} and the caller carries
     * on (see {@link LoadStateOutcome}).
     */
    private static JPanel stateSection(JDialog dialog, Result[] result, AmigaConfig config,
            java.util.function.Supplier<String> onSaveState,
            java.util.function.Supplier<LoadStateOutcome> onLoadState) {
        JPanel panel = section(Messages.t("section.state"), "state", config);

        final int slots = SaveStateManager.SLOT_COUNT;
        StatePreview[] previews = new StatePreview[slots];
        JLabel[] whens = new JLabel[slots];

        JTabbedPane tabs = new JTabbedPane();
        tabs.setBackground(PANEL_BG);
        tabs.setOpaque(false);
        for (int i = 0; i < slots; i++) {
            previews[i] = new StatePreview();
            whens[i] = label("");
            JPanel tab = new JPanel(new GridBagLayout());
            tab.setOpaque(false);
            GridBagConstraints tc = new GridBagConstraints();
            tc.gridx = 0;
            tc.gridy = 0;
            tc.insets = new Insets(px(6), px(6), px(6), px(10));
            tc.anchor = GridBagConstraints.NORTHWEST;
            tab.add(previews[i], tc);
            tc.gridx = 1;
            tc.weightx = 1;
            tc.fill = GridBagConstraints.HORIZONTAL;
            tc.insets = new Insets(px(6), px(0), px(6), px(6));
            tab.add(whens[i], tc);
            tabs.addTab(Messages.t("state.slot.name", i + 1), tab);
        }

        JButton save = button(Messages.t("button.savestate"), false);
        JButton load = button(Messages.t("button.loadstate"), false);
        JButton clear = button(Messages.t("button.clearstate"), false);
        tip("button.savestate", save);
        tip("button.loadstate", load);
        tip("button.clearstate", clear);

        // Re-reads ALL the slots from disk: pictures, dates, tab titles and the availability
        // of the buttons for the open slot. It costs five header reads and happens only at
        // each user operation, not continuously.
        Runnable refresh = () -> {
            for (int i = 0; i < slots; i++) {
                int slot = i + 1;
                boolean present = SaveStateManager.slotPresent(slot);
                previews[i].setImage(present
                        ? readImage(SaveStateManager.slotScreenshot(slot)) : null);
                previews[i].setEmptyText(Messages.t("state.empty.short"));
                whens[i].setText(present
                        ? Messages.t("state.savedOn", formatTimestamp(
                                slotTimestamp(SaveStateManager.slotFile(slot))))
                        : Messages.t("state.empty"));
                tabs.setTitleAt(i, present
                        ? Messages.t("state.slot.name.full", slot)
                        : Messages.t("state.slot.name", slot));
            }
            boolean current = SaveStateManager.slotPresent(tabs.getSelectedIndex() + 1);
            load.setEnabled(current);
            clear.setEnabled(current);
        };

        // The tab open when the popup opens is the active slot; changing it changes the slot.
        // clampSlot() because the value comes from a text file.
        tabs.setSelectedIndex(SaveStateManager.clampSlot(config.saveStateSlot()) - 1);
        tabs.addChangeListener(e -> {
            config.setSaveStateSlot(tabs.getSelectedIndex() + 1);
            refresh.run();
        });
        refresh.run();

        save.addActionListener(e -> {
            String msg = onSaveState != null ? onSaveState.get() : null;
            // First realign the section, then speak: closing the message the user finds the
            // new picture, not the old one.
            refresh.run();
            message(dialog, msg != null ? msg : Messages.t("savestate.save.fail", "?"));
        });
        load.addActionListener(e -> {
            LoadStateOutcome outcome = onLoadState == null ? null : onLoadState.get();
            if (outcome == null) {
                message(dialog, Messages.t("savestate.load.fail", "?"));
                return;
            }
            if (outcome.needsRestart()) {
                // The pending changes of the popup are NOT applied: the machine that counts
                // now is the one described inside the state.
                result[0] = Result.STATE_RESTORE;
                dialog.dispose();
                return;
            }
            if (outcome.message() != null) message(dialog, outcome.message());
        });
        clear.addActionListener(e -> {
            int slot = tabs.getSelectedIndex() + 1;
            // Clearing a slot is the one action of this section that cannot be undone in any
            // way: confirmation is a must.
            int answer = JOptionPane.showConfirmDialog(dialog,
                    Messages.t("savestate.clear.confirm", slot), Messages.t("app.title"),
                    JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            if (answer != JOptionPane.YES_OPTION) return;
            String msg;
            try {
                msg = SaveStateManager.deleteSlot(slot)
                        ? Messages.t("savestate.clear.ok", slot)
                        : Messages.t("savestate.load.none");
            } catch (IOException ex) {
                msg = Messages.t("savestate.clear.fail", String.valueOf(ex.getMessage()));
            }
            refresh.run();
            message(dialog, msg);
        });

        JPanel buttons = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 6, 0));
        buttons.setOpaque(false);
        buttons.add(save);
        buttons.add(load);
        buttons.add(clear);

        tip("state.slot", tabs);

        GridBagConstraints gc = new GridBagConstraints();
        gc.gridx = 0;
        gc.gridy = 0;
        gc.weightx = 1;
        gc.fill = GridBagConstraints.HORIZONTAL;
        gc.insets = new Insets(px(2), px(4), px(2), px(4));
        gc.anchor = GridBagConstraints.NORTHWEST;
        panel.add(tabs, gc);

        gc.gridy = 1;
        gc.fill = GridBagConstraints.NONE;
        gc.insets = new Insets(px(4), px(0), px(2), px(4));
        panel.add(buttons, gc);
        return panel;
    }

    /** Choices of the rewind length, in seconds; 0 = off. */
    private static final Integer[] REWIND_OPTIONS = { 0, 30, 60, 120, 300, 600 };

    /**
     * The drop-down of the rewind length. Lengths that do not fit in the memory the history
     * may use stay listed but cannot be chosen.
     */
    private static JComboBox<Integer> rewindSecondsCombo(AmigaConfig config, RewindControl rewind) {
        long max = rewind == null ? Long.MAX_VALUE : rewind.maxSeconds();
        JComboBox<Integer> combo = new JComboBox<>(REWIND_OPTIONS);
        int current = config.rewindSeconds();
        boolean listed = false;
        for (Integer o : REWIND_OPTIONS) listed |= o == current;
        if (!listed) combo.addItem(current);
        combo.setSelectedItem(current);
        combo.setMaximumSize(dim(200, 26));
        combo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value,
                    int index, boolean isSelected, boolean cellHasFocus) {
                int sec = value instanceof Integer i ? i : 0;
                boolean fits = sec <= max || sec == current;
                Component c = super.getListCellRendererComponent(list,
                        sec == 0 ? Messages.t("rewind.option.off") : formatLength(sec),
                        index, isSelected && fits, cellHasFocus);
                c.setEnabled(fits);
                if (c instanceof JComponent jc) {
                    jc.setToolTipText(fits ? null : Messages.t("rewind.option.toolong"));
                }
                return c;
            }
        });
        final Object[] last = { combo.getSelectedItem() };
        combo.addActionListener(e -> {
            Object v = combo.getSelectedItem();
            if (v instanceof Integer sec && sec > max && sec != current) {
                combo.setSelectedItem(last[0]);
                return;
            }
            last[0] = v;
        });
        return combo;
    }

    /** "45 s", "2 min", "1:30". */
    private static String formatLength(long seconds) {
        if (seconds < 60) return Messages.t("rewind.option.seconds", seconds);
        if (seconds % 60 == 0) return Messages.t("rewind.option.minutes", seconds / 60);
        return String.format("%d:%02d", seconds / 60, seconds % 60);
    }

    /** "-0:37": how far back a position is. */
    private static String formatAgo(double seconds) {
        long s = Math.round(seconds);
        return String.format("-%d:%02d", s / 60, s % 60);
    }

    /**
     * Section "Rewind": how much history to keep, the picture of the chosen moment and the
     * bar to choose it, right end = the moment the popup opened. The choice is applied by OK.
     * {@code null} when there is no history to offer.
     */
    private static JPanel rewindSection(RewindControl rewind,
            JComboBox<Integer> combo, AmigaConfig config) {
        if (rewind == null) return null;
        JPanel panel = section(Messages.t("section.rewind"), "rewind", config);

        long max = rewind.maxSeconds();
        JLabel maxLabel = label(Messages.t("rewind.max",
                formatLength(max >= 60 ? max / 60 * 60 : max)));
        maxLabel.setForeground(new Color(0x9A, 0x9F, 0xA6));
        JPanel lengthRow = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, px(8), 0));
        lengthRow.setOpaque(false);
        lengthRow.add(combo);
        lengthRow.add(maxLabel);
        addRow(panel, 0, "label.rewind.seconds", lengthRow, null);

        int n = rewind.positions();
        int last = n - 1;
        StatePreview preview = new StatePreview(320, 255);
        JLabel when = label(Messages.t("rewind.now"));
        when.setHorizontalAlignment(JLabel.CENTER);
        when.setFont(derive(when.getFont(), Font.BOLD, 13f));

        JSlider bar = new JSlider(0, Math.max(0, last), last);
        bar.setOpaque(false);
        bar.setEnabled(n > 1);
        JLabel oldest = label(n > 1 ? formatAgo(rewind.secondsBefore(0)) : "");
        JLabel newest = label(Messages.t("rewind.now"));
        tip("rewind.bar", bar, preview);



        // Thumbnails are decompressed on demand; the last one shown is kept.
        final java.awt.image.BufferedImage[] cache = { rewind.image(last) };
        final int[] cached = { last };
        preview.setImage(cache[0]);
        bar.addChangeListener(e -> {
            int p = bar.getValue();
            if (p != cached[0]) {
                cache[0] = rewind.image(p);
                cached[0] = p;
            }
            preview.setImage(cache[0]);
            when.setText(p == last ? Messages.t("rewind.now") : formatAgo(rewind.secondsBefore(p)));
            rewind.select(p);
        });

        GridBagConstraints gc = new GridBagConstraints();
        gc.gridx = 0;
        gc.gridwidth = 3;
        gc.weightx = 1;
        gc.insets = new Insets(px(4), px(4), px(2), px(4));
        gc.anchor = GridBagConstraints.CENTER;
        gc.gridy = 1;
        panel.add(preview, gc);
        gc.gridy = 2;
        gc.fill = GridBagConstraints.HORIZONTAL;
        panel.add(when, gc);
        gc.gridy = 3;
        panel.add(bar, gc);

        JPanel ends = new JPanel(new BorderLayout());
        ends.setOpaque(false);
        ends.add(oldest, BorderLayout.WEST);
        ends.add(newest, BorderLayout.EAST);
        gc.gridy = 4;
        gc.insets = new Insets(0, px(4), px(4), px(4));
        panel.add(ends, gc);
        return panel;
    }

    /** Informational message in the style of the popup (application title). */
    private static void message(JDialog parent, String text) {
        JOptionPane.showMessageDialog(parent, text, Messages.t("app.title"),
                JOptionPane.INFORMATION_MESSAGE);
    }

    /**
     * Instant at which the slot was saved, read from its header. If the slot cannot be read
     * (e.g. written by an earlier version of the format) the file date is used: a wrong date
     * is better than not showing the section.
     */
    private static long slotTimestamp(File slot) {
        try {
            return SaveStateManager.readInfo(slot).savedAt();
        } catch (IOException e) {
            return slot.lastModified();
        }
    }

    /** Date and time in the format of the language chosen for the interface. */
    private static String formatTimestamp(long millis) {
        return java.text.DateFormat.getDateTimeInstance(
                java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT, Messages.locale())
                .format(new java.util.Date(millis));
    }

    /** Reads an image, or {@code null} if it is missing or cannot be decoded. */
    private static java.awt.image.BufferedImage readImage(File file) {
        if (file == null || !file.isFile()) return null;
        try {
            return javax.imageio.ImageIO.read(file);
        } catch (IOException e) {
            System.err.println("[UI] State preview not readable ("
                    + file.getName() + "): " + e.getMessage());
            return null;
        }
    }

    /**
     * The frame with the slot's picture: the image fits inside whole, scaled down as needed
     * and centred, without distortion. The size is fixed even when there is no saved state,
     * so the section does not change height at the first save, making the whole popup jump.
     */
    private static final class StatePreview extends JComponent {

        private static final int W = 168;
        private static final int H = 126; // 4:3, the proportions of the Amiga screen

        private transient java.awt.image.BufferedImage image;
        private String emptyText = "";

        StatePreview() {
            this(W, H);
        }

        StatePreview(int width, int height) {
            Dimension size = dim(width, height);
            setPreferredSize(size);
            setMinimumSize(size);
            setMaximumSize(size);
            setOpaque(true);
        }

        void setImage(java.awt.image.BufferedImage image) {
            this.image = image;
            repaint();
        }

        void setEmptyText(String text) {
            this.emptyText = text == null ? "" : text;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                int w = getWidth();
                int h = getHeight();
                g2.setColor(new Color(0x1C, 0x1E, 0x21));
                g2.fillRect(0, 0, w, h);

                if (image != null) {
                    g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                            RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    double scale = Math.min((w - 2.0) / image.getWidth(),
                            (h - 2.0) / image.getHeight());
                    int dw = Math.max(1, (int) Math.round(image.getWidth() * scale));
                    int dh = Math.max(1, (int) Math.round(image.getHeight() * scale));
                    g2.drawImage(image, (w - dw) / 2, (h - dh) / 2, dw, dh, null);
                } else if (!emptyText.isEmpty()) {
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                            RenderingHints.VALUE_ANTIALIAS_ON);
                    g2.setColor(new Color(0x6E, 0x73, 0x7B));
                    g2.setFont(derive(getFont(), Font.PLAIN, 11f));
                    java.awt.FontMetrics fm = g2.getFontMetrics();
                    g2.drawString(emptyText, (w - fm.stringWidth(emptyText)) / 2,
                            (h + fm.getAscent() - fm.getDescent()) / 2);
                }

                g2.setColor(new Color(0x45, 0x49, 0x50));
                g2.drawRect(0, 0, w - 1, h - 1);
            } finally {
                g2.dispose();
            }
        }
    }

    /**
     * The pieces of this dialog that {@link RemotePlaySection} uses, passed rather than
     * duplicated: they are the same widgets as the other sections, and two copies would
     * diverge at the first palette tweak.
     */
    private static RemotePlaySection.Widgets widgets(JDialog dialog, Result[] result) {
        return new RemotePlaySection.Widgets() {
            @Override
            public <T> JComboBox<T> combo(T[] values) {
                JComboBox<T> c = new JComboBox<>(values);
                c.setMaximumSize(dim(200, 26));
                return c;
            }

            @Override
            public JTextField text(String value) {
                return textField(value);
            }

            @Override
            public JTextField readOnlyText(String value) {
                JTextField tf = textField(value);
                tf.setEditable(false);
                // Not disabled: disabled, the text fades and cannot be selected, and these are
                // exactly the fields that are copied by hand.
                tf.setFocusable(true);
                return tf;
            }

            @Override
            public JCheckBox check(String text, boolean selected) {
                return ConfigDialog.check(text, selected);
            }

            @Override
            public JButton button(String text) {
                return ConfigDialog.button(text, false);
            }

            @Override
            public JLabel addRow(JComponent panel, int row, String labelKey,
                                 JComponent field, JComponent trailing) {
                return ConfigDialog.addRow((JPanel) panel, row, labelKey, field, trailing);
            }

            @Override
            public void addCheckRow(JComponent panel, int row, String key, JCheckBox check) {
                ConfigDialog.tip(key, check);
                ConfigDialog.addRow((JPanel) panel, row, check, null, null);
            }

            @Override
            public void setRowVisible(boolean visible, java.util.List<JComponent> comps) {
                ConfigDialog.setRowVisible(visible, comps.toArray(new JComponent[0]));
            }

            @Override
            public void tip(String baseKey, JComponent... components) {
                ConfigDialog.tip(baseKey, components);
            }

            @Override
            public void error(String message) {
                JOptionPane.showMessageDialog(dialog, message, Messages.t("app.title"),
                        JOptionPane.WARNING_MESSAGE);
            }

            @Override
            public void closeDialog() {
                result[0] = Result.REMOTE_PLAY_TRANSITION;
                dialog.dispose();
            }
        };
    }

    /**
     * A section that closes down to its title: a click on the title opens or closes it. Every
     * section except System, Drives (or the three per-type sections that replace it in Expert
     * mode) and Optional files is built this way. They start closed, and whether each one is
     * open is kept in the configuration under {@code id}.
     */
    private static JPanel section(String title, String id, AmigaConfig config) {
        return new CollapsibleSection(title, id, config);
    }

    /**
     * The panel of a collapsible section. The rows the callers add go into an inner body,
     * so that closing the section is hiding that body: the rows keep the visibility their
     * own section gives them (Auto mode, remote play) and get it back when it reopens.
     */
    private static final class CollapsibleSection extends JPanel {
        private final JPanel body = new JPanel(new GridBagLayout());
        private final ArrowTitledBorder titleBorder;
        private final String title;
        private final boolean ready;

        CollapsibleSection(String title, String id, AmigaConfig config) {
            super(new BorderLayout());
            this.title = title;
            setBackground(PANEL_BG);
            setAlignmentX(Component.LEFT_ALIGNMENT);
            titleBorder = new ArrowTitledBorder(
                    BorderFactory.createLineBorder(new Color(0x45, 0x49, 0x50), px(1)), title);
            titleBorder.setTitleColor(ACCENT);
            titleBorder.setTitleFont(derive(getFont(), Font.BOLD, 13f));
            // The padding belongs to the body, so a closed section is only its title.
            setBorder(BorderFactory.createCompoundBorder(pad(0, 0, 12, 0), titleBorder));
            body.setOpaque(false);
            body.setBorder(pad(8, 10, 10, 10));
            super.addImpl(body, BorderLayout.CENTER, -1);
            ready = true;
            setExpanded(config.expandedPopupSections().contains(id));

            java.awt.event.MouseAdapter mouse = new java.awt.event.MouseAdapter() {
                @Override
                public void mousePressed(java.awt.event.MouseEvent e) {
                    if (!onTitle(e)) return;
                    boolean open = !body.isVisible();
                    setExpanded(open);
                    config.setPopupSectionExpanded(id, open);
                    try {
                        config.save();
                    } catch (IOException ex) {
                        System.err.println("[CONFIG] Cannot save the open popup sections: "
                                + ex.getMessage());
                    }
                    if (open) {
                        // Bring the opened rows into view once the layout has made room.
                        javax.swing.SwingUtilities.invokeLater(() -> scrollRectToVisible(
                                new Rectangle(0, 0, getWidth(), getHeight())));
                    }
                }

                @Override
                public void mouseMoved(java.awt.event.MouseEvent e) {
                    setCursor(onTitle(e)
                            ? java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR)
                            : java.awt.Cursor.getDefaultCursor());
                }
            };
            addMouseListener(mouse);
            addMouseMotionListener(mouse);
        }

        /** The title strip is the top part of the border, above the body. */
        private boolean onTitle(java.awt.event.MouseEvent e) {
            return e.getY() < getInsets().top;
        }

        private void setExpanded(boolean open) {
            body.setVisible(open);
            titleBorder.open = open;
            titleBorder.setTitle(titleBorder.arrowGap(this) + title);
            revalidate();
            repaint();
        }

        @Override
        protected void addImpl(Component comp, Object constraints, int index) {
            if (ready) {
                body.add(comp, constraints, index);
            } else {
                super.addImpl(comp, constraints, index);
            }
        }
    }

    /**
     * Title border of a collapsible section: the title is preceded by a triangle, pointing
     * right when the section is closed and down when it is open. The triangle is drawn, not
     * a character, so both directions have the same size whatever the font.
     */
    private static final class ArrowTitledBorder extends TitledBorder {
        boolean open;

        ArrowTitledBorder(javax.swing.border.Border border, String title) {
            super(border, title);
        }

        /** Side of the square the triangle fits in. */
        private int arrowSize(Component c) {
            return Math.max(px(6), Math.round(c.getFontMetrics(getTitleFont()).getAscent() * 0.85f));
        }

        /** Spaces in front of the title, wide enough for the triangle and a gap after it. */
        String arrowGap(Component c) {
            java.awt.FontMetrics fm = c.getFontMetrics(getTitleFont());
            int needed = arrowSize(c) + px(6);
            int space = Math.max(1, fm.charWidth(' '));
            return " ".repeat((needed + space - 1) / space);
        }

        @Override
        public void paintBorder(Component c, Graphics g, int x, int y, int width, int height) {
            super.paintBorder(c, g, x, y, width, height);
            java.awt.FontMetrics fm = c.getFontMetrics(getTitleFont());
            Insets line = getBorder().getBorderInsets(c);
            // Where the title text starts with the default leading justification.
            int left = x + line.left + EDGE_SPACING + TEXT_INSET_H;
            int s = arrowSize(c);
            int cy = y + fm.getHeight() / 2;
            java.awt.Polygon tri = new java.awt.Polygon();
            if (open) {
                int h = Math.round(s * 0.8f);
                tri.addPoint(left, cy - h / 2);
                tri.addPoint(left + s, cy - h / 2);
                tri.addPoint(left + s / 2, cy - h / 2 + h);
            } else {
                int w = Math.round(s * 0.8f);
                tri.addPoint(left + (s - w) / 2, cy - s / 2);
                tri.addPoint(left + (s - w) / 2, cy - s / 2 + s);
                tri.addPoint(left + (s - w) / 2 + w, cy);
            }
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING,
                    java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(getTitleColor());
            g2.fillPolygon(tri);
            g2.dispose();
        }
    }

    /** Changes the title of a section made by {@link #section(String)}. */
    private static void setSectionTitle(JPanel section, String title) {
        if (section.getBorder() instanceof javax.swing.border.CompoundBorder outer
                && outer.getInsideBorder() instanceof javax.swing.border.CompoundBorder inner
                && inner.getOutsideBorder() instanceof TitledBorder tb
                && !title.equals(tb.getTitle())) {
            tb.setTitle(title);
            section.repaint();
        }
    }

    private static JPanel section(String title) {
        JPanel p = new JPanel(new GridBagLayout());
        p.setBackground(PANEL_BG);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        TitledBorder tb = BorderFactory.createTitledBorder(
                BorderFactory.createLineBorder(new Color(0x45, 0x49, 0x50), px(1)), title);
        tb.setTitleColor(ACCENT);
        tb.setTitleFont(derive(p.getFont(), Font.BOLD, 13f));
        // The space between one section and the next is a margin of the section, not a strut
        // in the BoxLayout: so a hidden section takes its space away with it instead of
        // leaving a hole (Auto mode hides three sections).
        p.setBorder(BorderFactory.createCompoundBorder(
                pad(0, 0, 12, 0),
                BorderFactory.createCompoundBorder(tb,
                        pad(8, 10, 10, 10))));
        return p;
    }

    /**
     * Adds a row whose label comes from the bundle key {@code labelKey}, with the tooltip
     * from {@code <labelKey>.tip} (see {@link #tip}). The tooltip is not put on the trailing
     * buttons, which already have their own.
     */
    private static JLabel addRow(JPanel panel, int row, String labelKey, JComponent field, JComponent trailing) {
        JLabel l = label(Messages.t(labelKey));
        tip(labelKey, l, field);
        addRow(panel, row, l, field, trailing);
        return l;
    }

    /**
     * Applies to the whole row the tooltip of {@code baseKey}, i.e. the bundle entry
     * {@code <baseKey>.tip}: the convention by which every option of the popup explains
     * itself. If the entry is missing nothing happens.
     *
     * <p><b>Rule:</b> every option of the popup must have its own {@code .tip}, and that text
     * must be updated together with the feature it describes. A tooltip that lies is worse
     * than a missing one.
     */
    private static void tip(String baseKey, JComponent... components) {
        String text = Messages.tOrNull(baseKey + ".tip");
        if (text == null) return;
        // HTML wraps by itself: without it the explanation would stay on a single line as
        // wide as the screen.
        String html = "<html><body style='width: 260px'>" + text + "</body></html>";
        for (JComponent c : components) {
            applyTip(c, html);
        }
    }

    /**
     * Tooltip of "Expert mode". With the box unticked it ends with the machine Auto mode is
     * running now, one component per line; the media are left out, the list above shows them.
     */
    private static String expertTip(AmigaConfig config, boolean simple) {
        String text = Messages.t("label.expert.tip");
        if (simple) {
            AmigaConfig.AutoProfile p = config.autoProfile();
            String ks = p.kickstartPath();
            String ksName = ks == null || ks.isEmpty() ? Messages.t("ram.none")
                    : ks.substring(Math.max(ks.lastIndexOf('/'), ks.lastIndexOf('\\')) + 1);
            text += "<br><br><b>" + Messages.t("msg.expert.current") + "</b>"
                    + "<br>Kickstart: " + escapeHtml(ksName)
                    + "<br>" + Messages.t("label.cpu") + " " + p.cpuModel().partNumber()
                    + "<br>" + Messages.t("label.chipset") + " " + p.chipset()
                    + "<br>" + Messages.t("label.chipram") + " " + formatKb(p.chipRamKb())
                    + "<br>" + Messages.t("label.slowram") + " " + formatKb(p.slowRamKb())
                    + "<br>" + Messages.t("label.fastram") + " " + formatKb(p.fastRamKb())
                    + "<br>" + Messages.t("label.videomode") + " " + p.videoMode();
        }
        return "<html><body style='width: 260px'>" + text + "</body></html>";
    }

    /**
     * Tooltip of the Kickstart folder field: one row per machine, with the file chosen or
     * "missing". With {@code status} not null, that text alone.
     */
    private static String foundSummary(KickstartFolder.Result result, String status) {
        StringBuilder sb = new StringBuilder("<html><body>");
        if (status != null) {
            sb.append("<i>").append(escapeHtml(status)).append("</i>");
        } else {
            sb.append("<b>").append(escapeHtml(Messages.t("kickstartdir.found"))).append("</b>");
            sb.append("<table cellpadding='1' cellspacing='0'>");
            for (KickstartFolder.Role role : KickstartFolder.Role.values()) {
                sb.append("<tr><td valign='top' nowrap>").append(escapeHtml(Messages.t(
                        "kickstartdir.role." + role.name().toLowerCase(java.util.Locale.ROOT))))
                  .append("&nbsp;&nbsp;</td><td valign='top' nowrap>");
                KickstartFolder.Found f = result.get(role);
                if (f == null) {
                    sb.append("<font color='#E0A040'>")
                      .append(escapeHtml(Messages.t("kickstartdir.missing"))).append("</font>");
                } else {
                    sb.append(escapeHtml(f.fileName()));
                    if (!f.known()) {
                        sb.append(" <i>(").append(escapeHtml(Messages.t("kickstartdir.variant")))
                          .append(")</i>");
                    }
                }
                sb.append("</td></tr>");
            }
            sb.append("</table>");
        }
        return sb.append("</body></html>").toString();
    }

    private static String escapeHtml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /**
     * Assigns the tooltip to the component and to every child that does not have one. The
     * descent is for composite controls: on a JPanel wrapping a drop-down and a button, or on
     * a JSpinner (a panel with its text field), the container's tooltip would never appear,
     * because the child receives the mouse.
     */
    private static void applyTip(Component c, String html) {
        if (!(c instanceof JComponent jc)) return;
        if (jc.getToolTipText() == null) jc.setToolTipText(html);
        for (Component child : jc.getComponents()) {
            applyTip(child, html);
        }
    }

    /** Row label in the style of the popup. */
    private static JLabel label(String text) {
        JLabel l = new JLabel(text);
        l.setForeground(FG);
        return l;
    }

    /** Analysis of a Kickstart folder; an empty one when the path cannot be read. */
    private static KickstartFolder.Result scanQuietly(String dir) {
        try {
            return KickstartFolder.scan(java.nio.file.Path.of(dir));
        } catch (RuntimeException e) {
            return KickstartFolder.scan(null);
        }
    }

    /**
     * The standard machines of the System section's preset buttons: processor, chipset,
     * memory and the roles of the Kickstart folder their ROMs come from. Fast RAM is none
     * and the video mode PAL for every one; the A500 has its 512 KB trapdoor expansion.
     */
    private enum MachinePreset {
        A500("A500", CpuModel.M68000E, Chipset.OCS, 512, 512, KickstartFolder.Role.KS13, null),
        A600("A600", CpuModel.M68000E, Chipset.ECS, 1024, 0, KickstartFolder.Role.KS205, null),
        A1200("A1200", CpuModel.M68020, Chipset.AGA, 2048, 0, KickstartFolder.Role.KS31_A1200, null),
        CDTV("CDTV", CpuModel.M68000E, Chipset.ECS, 1024, 0, KickstartFolder.Role.KS13,
                KickstartFolder.Role.CDTV_EXT),
        CD32("CD32", CpuModel.M68020, Chipset.AGA, 2048, 0, KickstartFolder.Role.CD32,
                KickstartFolder.Role.CD32_EXT);

        final String label;
        final CpuModel cpu;
        final Chipset chipset;
        final int chipKb;
        final int slowKb;
        final KickstartFolder.Role kickstart;
        final KickstartFolder.Role extRom;

        MachinePreset(String label, CpuModel cpu, Chipset chipset, int chipKb, int slowKb,
                KickstartFolder.Role kickstart, KickstartFolder.Role extRom) {
            this.label = label;
            this.cpu = cpu;
            this.chipset = chipset;
            this.chipKb = chipKb;
            this.slowKb = slowKb;
            this.kickstart = kickstart;
            this.extRom = extRom;
        }
    }

    /** True if the analysis found a Kickstart for the socket of at least one machine. */
    private static boolean hasSocketKickstart(KickstartFolder.Result scan) {
        return scan != null && (scan.get(KickstartFolder.Role.KS13) != null
                || scan.get(KickstartFolder.Role.KS31) != null
                || scan.get(KickstartFolder.Role.KS31_A1200) != null);
    }

    private static boolean allAssetsInstalled(AmigaConfig config) {
        return AssetCatalog.packages(config).stream().allMatch(AssetPackage::installed);
    }

    /** Hides the Optional files section once every package it offers is installed. */
    private static void hideAssetsIfInstalled(JPanel assets, AmigaConfig config) {
        if (assets == null || !assets.isVisible() || !allAssetsInstalled(config)) return;
        assets.setVisible(false);
        Container parent = assets.getParent();
        if (parent != null) {
            parent.revalidate();
            parent.repaint();
        }
    }

    /**
     * Shows or hides a whole row of a section. With GridBagLayout the row disappears
     * entirely (zero height) when all its components are invisible, so no hole is left:
     * that is how the System section swaps the single Kickstart for the two of Auto mode.
     */
    private static void setRowVisible(boolean visible, JComponent... components) {
        boolean changed = false;
        for (JComponent c : components) {
            if (c != null && c.isVisible() != visible) {
                c.setVisible(visible);
                changed = true;
            }
        }
        if (changed && components.length > 0 && components[0] != null) {
            Container parent = components[0].getParent();
            if (parent != null) {
                parent.revalidate();
                parent.repaint();
            }
        }
    }

    /**
     * Selects a value in a memory drop-down, appending it if it is not among the options:
     * Auto mode's profiles come from {@code amiga.properties} and the user may have put an
     * unusual size there.
     */
    /** The largest of {@code options} not above {@code max} (the first option if none is). */
    private static int largestFitting(Integer[] options, int max) {
        int best = options[0];
        for (Integer o : options) {
            if (o <= max && o > best) best = o;
        }
        return best;
    }

    /**
     * Puts in {@code combo} the {@code options} not above {@code max}, plus {@code selected}
     * (kept even when it is not a standard size), and selects it. The list is rebuilt only
     * when it changes.
     */
    private static void setKbOptions(JComboBox<Integer> combo, Integer[] options, int max, int selected) {
        java.util.List<Integer> items = new java.util.ArrayList<>();
        for (Integer o : options) {
            if (o <= max || o == selected) items.add(o);
        }
        if (!items.contains(selected)) items.add(selected);
        items.sort(null);
        boolean same = combo.getItemCount() == items.size();
        for (int i = 0; same && i < items.size(); i++) same = combo.getItemAt(i).equals(items.get(i));
        if (!same) combo.setModel(new javax.swing.DefaultComboBoxModel<>(items.toArray(new Integer[0])));
        combo.setSelectedItem(selected);
    }

    private static void selectKb(JComboBox<Integer> combo, int value) {
        for (int i = 0; i < combo.getItemCount(); i++) {
            if (combo.getItemAt(i) == value) {
                combo.setSelectedIndex(i);
                return;
            }
        }
        combo.addItem(value);
        combo.setSelectedItem(value);
    }

    /** Adds a row with a leading component (e.g. a checkbox), a field and a browse button. */
    private static void addRow(JPanel panel, int row, JComponent lead, JComponent field, JComponent trailing) {
        GridBagConstraints gc = new GridBagConstraints();
        gc.gridy = row;
        gc.insets = new Insets(px(4), px(4), px(4), px(4));
        gc.anchor = GridBagConstraints.WEST;

        gc.gridx = 0;
        gc.weightx = 0;
        gc.fill = GridBagConstraints.NONE;
        panel.add(lead, gc);

        if (field != null) {
            gc.gridx = 1;
            gc.weightx = 1;
            gc.fill = GridBagConstraints.HORIZONTAL;
            panel.add(field, gc);
        }

        if (trailing != null) {
            gc.gridx = 2;
            gc.weightx = 0;
            gc.fill = GridBagConstraints.NONE;
            panel.add(trailing, gc);
        }
    }

    private static JTextField textField(String value) {
        JTextField tf = new JTextField(value == null ? "" : value);
        tf.setColumns(28);
        tf.setBackground(new Color(0x25, 0x27, 0x2A));
        tf.setForeground(FG);
        tf.setCaretColor(FG);
        tf.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(0x45, 0x49, 0x50), px(1)),
                pad(3, 5, 3, 5)));
        return tf;
    }

    private static JButton browseButton() {
        JButton b = button("...", false);
        styleDriveToolButton(b);
        b.setToolTipText(Messages.t("browse.tooltip"));
        return b;
    }

    private static JButton ejectButton() {
        JButton b = button("⏏", false); // "eject" symbol
        styleDriveToolButton(b);
        b.setToolTipText(Messages.t("eject.tooltip"));
        return b;
    }

    private static JToggleButton readOnlyButton(boolean selected) {
        JToggleButton b = new JToggleButton();
        b.setSelected(selected);
        b.setFocusPainted(false);
        styleDriveToolButton(b);
        b.setToolTipText(Messages.t("readonly.tooltip"));
        updateReadOnlyButtonIcon(b);
        b.addItemListener(e -> updateReadOnlyButtonIcon(b));
        return b;
    }

    private static void updateReadOnlyButtonIcon(JToggleButton b) {
        b.setIcon(b.isSelected() ? LOCK_CLOSED_ICON : LOCK_OPEN_ICON);
    }

    private static void styleDriveToolButton(javax.swing.AbstractButton b) {
        b.setMargin(new Insets(px(2), px(4), px(2), px(4)));
        Dimension size = driveToolButtonSize();
        b.setPreferredSize(size);
        b.setMinimumSize(size);
        b.setMaximumSize(size);
    }

    private static JCheckBox check(String text, boolean selected) {
        JCheckBox c = new JCheckBox(text, selected);
        c.setOpaque(false);
        c.setForeground(FG);
        return c;
    }

    /**
     * Key of a game port's name <b>without the colon</b>: {@code label.portN} has it, because
     * it is a row label, and putting it in the middle of a sentence would give "Port 1: is
     * filled by the guest".
     */
    private static String portName(int port) {
        return port == 0 ? "port.name.0" : "port.name.1";
    }

    /** Drop-down choosing a game port's device (Mouse / Joystick / Empty). */
    /**
     * Drop-down of a port's device. With {@code padNames} true the port holds a CD32 pad and
     * the two joystick entries are called joypads.
     */
    private static JComboBox<PortDevice> deviceCombo(PortDevice current,
            java.util.function.BooleanSupplier padNames) {
        JComboBox<PortDevice> combo = new JComboBox<>(PortDevice.values());
        combo.setSelectedItem(current);
        combo.setMaximumSize(dim(200, 26));
        combo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value,
                    int index, boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (value instanceof PortDevice d) {
                    String key = d.messageKey();
                    if (padNames.getAsBoolean() && d == PortDevice.JOYSTICK_REAL) key = "port.device.joypadReal";
                    if (padNames.getAsBoolean() && d == PortDevice.JOYSTICK_KEYBOARD) key = "port.device.joypadKeyboard";
                    setText(Messages.t(key));
                }
                return this;
            }
        });
        return combo;
    }

    /** "..." button that opens the key configuration of the keyboard joystick. */
    private static JButton joystickKeysButton() {
        JButton b = button("...", false);
        styleDriveToolButton(b);
        b.setToolTipText(Messages.t("joykeys.tooltip"));
        return b;
    }

    /**
     * Shows or hides the joystick keys button. The section's trailing column stays sized by
     * the Kickstart's "...", so the button appearing does not change the width of the
     * drop-down next to it.
     */
    private static void setJoystickKeysButtonVisible(JButton keysButton, boolean visible) {
        if (keysButton.isVisible() == visible) return;
        keysButton.setVisible(visible);
        Container parent = keysButton.getParent();
        if (parent != null) {
            parent.revalidate();
            parent.repaint();
        }
    }

    private static JComboBox<Integer> kbCombo(Integer[] options, int current) {
        JComboBox<Integer> combo = new JComboBox<>(ensureContains(options, current));
        combo.setSelectedItem(current);
        combo.setMaximumSize(dim(160, 26));
        combo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value,
                    int index, boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                setText(formatKb((Integer) value));
                return this;
            }
        });
        return combo;
    }

    /** Makes sure {@code value} is among the options (appends it if absent). */
    private static Integer[] ensureContains(Integer[] options, int value) {
        for (Integer o : options) {
            if (o == value) return options;
        }
        Integer[] extended = new Integer[options.length + 1];
        System.arraycopy(options, 0, extended, 0, options.length);
        extended[options.length] = value;
        return extended;
    }

    private static String formatKb(int kb) {
        if (kb == 0) return Messages.t("ram.none");
        if (kb % 1024 == 0) return (kb / 1024) + " MB";
        return kb + " KB";
    }

    private static JButton button(String text, boolean primary) {
        JButton b = new JButton(text);
        b.setFocusPainted(false);
        if (primary) {
            b.setBackground(ACCENT);
            b.setForeground(Color.BLACK);
            b.setFont(b.getFont().deriveFont(Font.BOLD));
        }
        return b;
    }

    /** True for the individual disks of a multi-disk zip as well ({@code <zip>!<n>}). */
    private static boolean isZipPath(String path) {
        return io.github.zolfrik.amija.media.DiskImage.isZipDisk(path);
    }

    /**
     * Lists the available shader presets: {@code "none"} followed by the names returned by
     * {@link io.github.zolfrik.amija.display.render.gl.ShaderCatalog}, i.e. the
     * {@code .glslp} and {@code .slangp} under {@code shaders/}, subfolders included (a pack
     * like the Mega Bezel brings hundreds, all nested).
     */
    private static String[] scanShaderNames() {
        java.util.List<String> names = new java.util.ArrayList<>();
        names.add(io.github.zolfrik.amija.display.render.gl.ShaderCatalog.NONE);
        names.addAll(io.github.zolfrik.amija.display.render.gl.ShaderCatalog.names());
        return names.toArray(new String[0]);
    }

    // =========================================================================
    // Single media list (Auto mode)
    // =========================================================================

    /**
     * The "Drives" section of Auto mode: a single list in which users put their files
     * without having to wonder which section they belong to. It starts with an empty entry;
     * once a file is chosen, the entry takes the name of the place the file went to (DF0,
     * hard drive master, WHDLoad) and another appears below it, as long as there is room for
     * something more.
     *
     * <p>The type is inferred from the extension, and the rules of the real machine do the
     * rest: four floppies at most, two hard disks, a single WHDLoad, and hard disk and
     * WHDLoad do not coexist, because both would be the boot volume. Whatever can no longer
     * be added disappears from the browser's filter, so the list cannot reach a state the
     * machine could not mount.
     *
     * <p>Adding an entry that requires a new drive is a hardware change, which is not made
     * on a running machine: the entry is marked with an asterisk, the legend at the bottom of
     * the section says why, and the drive appears at the next start. What stays immediate is
     * the content of the drives that already exist: removing and reinserting a floppy while
     * the game runs is the most normal thing in the world, and the drive left empty does not
     * disappear before the restart.
     */
    private static final class DriveList {

        /** A file chosen by the user: its type and how it is to be mounted. */
        private static final class Item {
            final Kind kind;
            final String path;
            boolean readOnly;

            Item(Kind kind, String path, boolean readOnly) {
                this.kind = kind;
                this.path = path;
                this.readOnly = readOnly;
            }
        }

        private final JDialog owner;
        private final AmigaConfig config;
        private final JPanel panel;
        /** The media of the running machine, or {@code null} if there is none. */
        private final DriveHardware hardware;
        private final java.util.List<Item> items = new java.util.ArrayList<>();
        /** Called after every change of the list; null until set. */
        private Runnable onChange;
        /** See {@link #setLiveDrivesReplaced}. */
        private boolean liveDrivesReplaced;

        DriveList(JDialog owner, AmigaConfig config, JPanel panel, DriveHardware hardware) {
            this.owner = owner;
            this.config = config;
            this.panel = panel;
            this.hardware = hardware;
        }

        /**
         * Rebuilds the list from the configured media. The disks AmiJa extracted from a
         * multi-disk zip in DF0 do not become entries of their own: the entry is the
         * archive, and the disks it contains go back to their places by themselves at the
         * next start.
         */
        void seed(MediaSet state) {
            items.clear();
            String df0 = MediaSet.text(state.floppyDisk[0]);
            for (int i = 0; i < 4; i++) {
                String path = MediaSet.text(state.floppyDisk[i]);
                if (path.isEmpty() || !state.floppyConnected[i]) {
                    // The drive the running machine really has stays in the list even without
                    // a disk: what was ejected is the floppy, not the drive.
                    if (i < liveFloppyDrives()) items.add(emptyFloppy());
                    continue;
                }
                if (i > 0 && isZipEntryOf(path, df0)) continue;
                add(path, state.floppyReadOnly[i]);
            }
            for (int u = 0; u < state.hdDisk.length; u++) {
                if (state.isImageUnit(u)) add(MediaSet.text(state.hdDisk[u]), state.hdReadOnly[u]);
            }
            String whd = MediaSet.text(state.whdloadFile);
            if (state.whdloadEnabled && !whd.isEmpty()) add(whd, false);
            String cd = MediaSet.text(state.cdImage);
            if (!cd.isEmpty()) {
                // A CD32 has no floppy drive: the empty drives of the machine are not listed.
                items.removeIf(DriveList::isEmptyDrive);
                items.add(new Item(Kind.CD, cd, true));
            }
            rebuild();
        }

        private void add(String path, boolean readOnly) {
            Kind kind = Kind.of(path);
            if (kind != null) items.add(new Item(kind, path, readOnly));
        }

        /** A connected, empty floppy drive: it is there, but has nothing inside. */
        private static Item emptyFloppy() {
            return new Item(Kind.FLOPPY, "", false);
        }

        /** {@code true} if the entry is an empty drive and not a disk. */
        private static boolean isEmptyDrive(Item item) {
            return item.path.isEmpty();
        }

        /** How many floppy drives the running machine has (0 if there is none). */
        private int liveFloppyDrives() {
            return hardware == null || liveDrivesReplaced ? 0 : hardware.floppyDrives();
        }

        /**
         * Whether the running machine's drives stop being listed as present: true when that
         * machine is a stand-in about to be replaced. Its empty drives leave the list, and come
         * back when the flag is cleared.
         */
        void setLiveDrivesReplaced(boolean replaced) {
            if (replaced == liveDrivesReplaced) return;
            liveDrivesReplaced = replaced;
            if (replaced) {
                items.removeIf(DriveList::isEmptyDrive);
            } else if (!hasCd()) {
                int floppies = 0;
                int insertAt = 0;
                for (int i = 0; i < items.size(); i++) {
                    if (items.get(i).kind == Kind.FLOPPY) {
                        floppies++;
                        insertAt = i + 1;
                    }
                }
                for (; floppies < liveFloppyDrives(); floppies++) {
                    items.add(insertAt++, emptyFloppy());
                }
            }
            rebuild();
        }

        void setOnChange(Runnable onChange) {
            this.onChange = onChange;
        }

        /** True if the list holds any medium (an empty drive is not one). */
        boolean hasMedia() {
            return items.stream().anyMatch(item -> !isEmptyDrive(item));
        }

        /** True if the list holds a CD32 disc: the machine will be a CD32. */
        boolean hasCd() {
            return cdPath() != null;
        }

        /** The disc of the list, or null. */
        String cdPath() {
            for (Item item : items) {
                if (item.kind == Kind.CD) return item.path;
            }
            return null;
        }

        /** The media of the list, spread over the machine's drives. */
        MediaSet toMediaState() {
            java.util.List<MediaSet.Entry> entries = new java.util.ArrayList<>();
            for (Item item : items) entries.add(new MediaSet.Entry(item.kind, item.path, item.readOnly));
            return MediaSet.fromList(entries);
        }

        /** {@code true} if {@code disk} is a disk extracted from the zip {@code zipPath}. */
        private static boolean isZipEntryOf(String disk, String zipPath) {
            return !zipPath.isEmpty() && isZipPath(zipPath)
                    && disk.regionMatches(true, 0, zipPath, 0, zipPath.length())
                    && disk.length() > zipPath.length()
                    && disk.charAt(zipPath.length())
                        == io.github.zolfrik.amija.media.DiskImage.ZIP_ENTRY_SEPARATOR;
        }

        /**
         * Types still addable in row {@code index}, ignoring what the row holds now (it is
         * about to be replaced). {@code index == items.size()} is the empty trailing row.
         */
        private java.util.EnumSet<Kind> allowed(int index) {
            java.util.EnumSet<Kind> out = java.util.EnumSet.noneOf(Kind.class);
            for (Kind kind : Kind.values()) {
                if (count(kind, index) >= kind.max) continue;
                // Hard disk and WHDLoad are both the boot volume: the first to arrive
                // excludes the other.
                if (kind == Kind.HARDDISK && count(Kind.WHDLOAD, index) > 0) continue;
                if (kind == Kind.WHDLOAD && count(Kind.HARDDISK, index) > 0) continue;
                // A CD32 disc makes the machine a CD32: it goes alone, and nothing joins it.
                if (kind == Kind.CD && countMedia(index) > 0) continue;
                if (kind != Kind.CD && count(Kind.CD, index) > 0) continue;
                out.add(kind);
            }
            return out;
        }

        /** How many entries of that type there are, excluding row {@code except}. */
        private int count(Kind kind, int except) {
            int n = 0;
            for (int i = 0; i < items.size(); i++) {
                if (i != except && items.get(i).kind == kind) n++;
            }
            return n;
        }

        /** How many entries hold a file (empty drives excluded), excluding row {@code except}. */
        private int countMedia(int except) {
            int n = 0;
            for (int i = 0; i < items.size(); i++) {
                if (i != except && !isEmptyDrive(items.get(i))) n++;
            }
            return n;
        }

        /** Position of the entry among those of the same type (0 = the first). */
        private int ordinal(int index) {
            Kind kind = items.get(index).kind;
            int nth = 0;
            for (int i = 0; i < index; i++) {
                if (items.get(i).kind == kind) nth++;
            }
            return nth;
        }

        /**
         * {@code true} if the entry requires a drive the running machine does not have, or a
         * medium that cannot be swapped live: it takes effect at the next start.
         *
         * <p>The floppy is a half exception: the drive is hardware, the disk inside it is
         * not. An entry in an already connected drive is therefore immediate, and stays so
         * even after being removed and put back. Hard disk and WHDLoad are mounted when the
         * machine is built: there a different file is enough.
         */
        private boolean pending(int index) {
            if (hardware == null || index >= items.size()) return false;
            Item item = items.get(index);
            int nth = ordinal(index);
            return switch (item.kind) {
                // A multi-disk zip in DF0 wants one drive per disk.
                case FLOPPY -> nth >= hardware.floppyDrives()
                        || (nth == 0 && MediaSet.zipDiskCount(item.path) > hardware.floppyDrives());
                case HARDDISK -> nth >= hardware.hdDisks().size()
                        || !hardware.hdDisks().get(nth).equals(item.path);
                case WHDLOAD -> !hardware.whdloadFile().equals(item.path);
                // A disc in or out of the drive, or another disc, restarts the machine.
                case CD -> !hardware.cdImage().equals(item.path);
            };
        }

        /** Label of the row: the place the file went to, or "Drive n" if empty. */
        private String labelFor(int index) {
            if (index >= items.size()) {
                return Messages.t("drive.entry.generic", index + 1);
            }
            int nth = ordinal(index);
            String text = switch (items.get(index).kind) {
                case FLOPPY -> Messages.t("drive.entry.floppy", nth);
                case HARDDISK -> Messages.t("drive.entry.hd", nth + 1);
                case WHDLOAD -> Messages.t("drive.entry.whdload");
                case CD -> Messages.t("drive.entry.cd");
            };
            return pending(index) ? text + " *" : text;
        }

        /** Key of the row's tooltip, by type (the labels are dynamic). */
        private String tipKeyFor(int index) {
            if (index >= items.size()) return "drive.entry.generic";
            return switch (items.get(index).kind) {
                case FLOPPY -> "drive.entry.floppy";
                case HARDDISK -> "drive.entry.hd";
                case WHDLOAD -> "drive.entry.whdload";
                case CD -> "drive.entry.cd";
            };
        }

        void rebuild() {
            panel.removeAll();
            // The empty trailing row is for adding: if the last entry is already an empty
            // drive, that row exists by itself and a second one would be a duplicate.
            boolean trailing = !allowed(items.size()).isEmpty()
                    && (items.isEmpty() || !isEmptyDrive(items.get(items.size() - 1)));
            int rows = items.size() + (trailing ? 1 : 0);
            boolean anyPending = false;
            for (int row = 0; row < rows; row++) {
                addEntryRow(row);
                anyPending |= pending(row);
            }
            // The legend appears only when there is an asterisk to explain.
            if (anyPending) {
                JLabel legend = label(Messages.t("drive.entry.pending.legend"));
                legend.setForeground(ACCENT);
                tip("drive.entry.pending.legend", legend);
                addRow(panel, rows, legend, null, null);
            }
            panel.revalidate();
            panel.repaint();
            if (onChange != null) onChange.run();
        }

        private void addEntryRow(int index) {
            boolean filled = index < items.size();
            JLabel label = label(labelFor(index));
            JTextField path = textField(filled ? items.get(index).path : "");
            // Not editable by hand: in this mode the file's type decides where it goes, so it
            // is chosen with the browser and that is all.
            path.setEditable(false);

            JButton browse = browseButton();
            browse.addActionListener(e -> browseInto(index));

            boolean hasMedia = filled && !isEmptyDrive(items.get(index));
            JToggleButton readOnly = readOnlyButton(filled && items.get(index).readOnly);
            // WHDLoad is not mounted: AmiJa builds it a hard disk of its own, which must be
            // able to write the saves.
            readOnly.setEnabled(hasMedia && items.get(index).kind != Kind.WHDLOAD
                    && items.get(index).kind != Kind.CD);
            readOnly.addItemListener(e -> {
                if (index < items.size()) items.get(index).readOnly = readOnly.isSelected();
            });

            JButton eject = ejectButton();
            boolean liveDrive = filled && items.get(index).kind == Kind.FLOPPY
                    && ordinal(index) < liveFloppyDrives();
            eject.setToolTipText(Messages.t(liveDrive ? "eject.tooltip" : "eject.entry.tooltip"));
            eject.setEnabled(hasMedia);
            eject.addActionListener(e -> {
                if (index >= items.size()) return;
                // On a drive the machine really has, only the disk is ejected: the drive
                // stays, empty, ready for another. It disappears at the next start, when the
                // list no longer asks for that place.
                if (liveDrive) {
                    items.set(index, emptyFloppy());
                } else {
                    items.remove(index);
                }
                rebuild();
            });

            JPanel trailing = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 4, 0));
            trailing.setOpaque(false);
            trailing.add(browse);
            trailing.add(readOnly);
            trailing.add(eject);

            tip(tipKeyFor(index), label, path);
            addRow(panel, index, label, path, trailing);
        }

        /** Chooses the file of row {@code index} and recomputes the whole list. */
        private void browseInto(int index) {
            java.util.EnumSet<Kind> allowed = allowed(index);
            if (allowed.isEmpty()) return;
            java.util.List<String> extensions = new java.util.ArrayList<>();
            for (Kind kind : allowed) extensions.addAll(java.util.List.of(kind.extensions));
            StringBuilder desc = new StringBuilder(Messages.t("chooser.media")).append(" (");
            for (int i = 0; i < extensions.size(); i++) {
                desc.append(i == 0 ? "*." : ", *.").append(extensions.get(i));
            }
            desc.append(')');

            String current = index < items.size() ? items.get(index).path : "";
            File chosen = chooseFile(owner, config, BrowseKind.MEDIA, current,
                    desc.toString(), extensions.toArray(new String[0]));
            if (chosen == null) return;

            String path = chosen.getAbsolutePath();
            Kind kind = Kind.of(path);
            // The browser's filter offers only the allowed types, but the name can also be
            // typed: if what comes out does not fit, say why.
            if (kind == null || !allowed.contains(kind)) {
                JOptionPane.showMessageDialog(owner,
                        Messages.t(kind == null ? "drive.entry.unknown" : "drive.entry.rejected",
                                chosen.getName()),
                        Messages.t("app.title"), JOptionPane.WARNING_MESSAGE);
                return;
            }
            Item item = new Item(kind, path, kind == Kind.CD || isZipPath(path));
            // A CD32 has no floppy drive: the empty drives go away with the disc's arrival.
            if (kind == Kind.CD) {
                for (int i = items.size() - 1; i >= 0; i--) {
                    if (i != index && isEmptyDrive(items.get(i))) {
                        items.remove(i);
                        if (i < index) index--;
                    }
                }
            }
            if (index < items.size()) {
                items.set(index, item);
            } else {
                items.add(item);
            }
            rebuild();
        }
    }

    /** "New": a sheet with a folded corner and a plus sign. */
    private static final class NewIcon implements Icon {
        @Override
        public int getIconWidth() {
            return 16;
        }

        @Override
        public int getIconHeight() {
            return 16;
        }

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                // The button's own text colour, as the glyph of the eject button next to it.
                Color disabled = javax.swing.UIManager.getColor("Button.disabledText");
                g2.setColor(c.isEnabled() ? c.getForeground()
                        : disabled != null ? disabled : new Color(0x64, 0x68, 0x70));
                g2.setStroke(new java.awt.BasicStroke(1.5f, java.awt.BasicStroke.CAP_ROUND,
                        java.awt.BasicStroke.JOIN_ROUND));
                java.awt.geom.Path2D sheet = new java.awt.geom.Path2D.Float();
                sheet.moveTo(x + 3, y + 1.5);
                sheet.lineTo(x + 9.5, y + 1.5);
                sheet.lineTo(x + 13, y + 5);
                sheet.lineTo(x + 13, y + 14.5);
                sheet.lineTo(x + 3, y + 14.5);
                sheet.closePath();
                g2.draw(sheet);
                g2.draw(new java.awt.geom.Line2D.Float(x + 9.5f, y + 1.5f, x + 9.5f, y + 5f));
                g2.draw(new java.awt.geom.Line2D.Float(x + 9.5f, y + 5f, x + 13f, y + 5f));
                g2.setStroke(new java.awt.BasicStroke(2f, java.awt.BasicStroke.CAP_ROUND,
                        java.awt.BasicStroke.JOIN_ROUND));
                g2.draw(new java.awt.geom.Line2D.Float(x + 8f, y + 7f, x + 8f, y + 12f));
                g2.draw(new java.awt.geom.Line2D.Float(x + 5.5f, y + 9.5f, x + 10.5f, y + 9.5f));
            } finally {
                g2.dispose();
            }
        }
    }

    private static final class LockIcon implements Icon {
        private final boolean closed;

        LockIcon(boolean closed) {
            this.closed = closed;
        }

        @Override
        public int getIconWidth() {
            return 16;
        }

        @Override
        public int getIconHeight() {
            return 16;
        }

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(c.isEnabled() ? new Color(0x20, 0x22, 0x26) : new Color(0x64, 0x68, 0x70));

                if (closed) {
                    g2.setStroke(new java.awt.BasicStroke(2f, java.awt.BasicStroke.CAP_ROUND,
                            java.awt.BasicStroke.JOIN_ROUND));
                    g2.drawArc(x + 4, y + 2, 8, 9, 0, 180);
                    g2.drawLine(x + 4, y + 7, x + 4, y + 9);
                    g2.drawLine(x + 12, y + 7, x + 12, y + 9);
                } else {
                    g2.setStroke(new java.awt.BasicStroke(2f, java.awt.BasicStroke.CAP_ROUND,
                            java.awt.BasicStroke.JOIN_ROUND));
                    g2.drawArc(x + 1, y + 1, 8, 9, 18, 170);
                    g2.drawLine(x + 1, y + 6, x + 1, y + 8);
                }

                g2.fillRoundRect(x + 3, y + 8, 11, 7, 2, 2);
                g2.setColor(new Color(0xE6, 0xE8, 0xEC));
                g2.fillOval(x + 7, y + 10, 3, 3);
            } finally {
                g2.dispose();
            }
        }
    }

    // =========================================================================
    // File chooser
    // =========================================================================

    private static void browse(JDialog parent, AmigaConfig config, BrowseKind kind,
            JTextField target, String desc, String... extensions) {
        File selected = chooseFile(parent, config, kind, target.getText(), desc, extensions);
        if (selected != null) {
            target.setText(selected.getAbsolutePath());
            target.setCaretPosition(target.getText().length());
        }
    }

    /**
     * Opens the file browser and returns the file chosen, or {@code null} if the user
     * cancels. Starts from the last folder used by this {@code kind} (or from that of the
     * current file) and, once a choice is made, remembers it.
     */
    private static File chooseFile(JDialog parent, AmigaConfig config, BrowseKind kind,
            String currentPath, String desc, String... extensions) {
        // Shared instance with a fast folder listing: see FastFileChooser.
        JFileChooser fc = FastFileChooser.acquire();
        fc.setDialogTitle(desc);

        String lastDir = switch (kind) {
            case ROM -> config.lastRomDirectory();
            case HDF -> config.lastHdfDirectory();
            case WHDLOAD -> config.lastWhdloadDirectory();
            case MEDIA -> config.lastMediaDirectory();
            default  -> config.lastFloppyDirectory();
        };
        boolean usingLastDir = false;
        if (!lastDir.isEmpty()) {
            File dir = new File(lastDir);
            if (dir.isDirectory()) {
                fc.setCurrentDirectory(dir);
                usingLastDir = true;
            }
        }

        String current = currentPath == null ? "" : currentPath.trim();
        File currentFile = current.isEmpty() ? null : new File(current);
        if (!usingLastDir && currentFile != null) {
            File f = currentFile;
            if (f.getParentFile() != null && f.getParentFile().isDirectory()) {
                fc.setCurrentDirectory(f.getParentFile());
            }
            if (f.exists()) fc.setSelectedFile(f);
        } else if (currentFile != null && currentFile.exists()) {
            File parentDir = currentFile.getParentFile();
            if (parentDir != null && parentDir.equals(fc.getCurrentDirectory())) {
                fc.setSelectedFile(currentFile);
            }
        }
        if (extensions.length > 0) {
            fc.setFileFilter(new FileNameExtensionFilter(desc, extensions));
        }
        // The instance is reused: without a rescan it would show the listing of the previous
        // round, which may have changed on disk meanwhile.
        fc.rescanCurrentDirectory();
        if (fc.showOpenDialog(parent) != JFileChooser.APPROVE_OPTION) return null;
        File selected = fc.getSelectedFile();
        File parentDir = selected.getParentFile();
        if (parentDir != null) {
            rememberLastDirectory(config, kind, parentDir);
        }
        return selected;
    }

    /**
     * Opens the file browser in folder mode and returns the folder chosen, or {@code null}.
     * Starts from the current folder, or from the last ROM folder visited.
     */
    private static File chooseDirectory(JDialog parent, AmigaConfig config, String currentPath,
            String desc) {
        JFileChooser fc = FastFileChooser.acquire();
        fc.setDialogTitle(desc);
        fc.resetChoosableFileFilters();
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        try {
            String current = currentPath == null ? "" : currentPath.trim();
            File start = !current.isEmpty() && new File(current).isDirectory() ? new File(current)
                    : config.lastRomDirectory().isEmpty() ? null : new File(config.lastRomDirectory());
            if (start != null && start.isDirectory()) {
                File up = start.getParentFile();
                fc.setCurrentDirectory(up != null ? up : start);
                fc.setSelectedFile(start);
            }
            fc.rescanCurrentDirectory();
            if (fc.showOpenDialog(parent) != JFileChooser.APPROVE_OPTION) return null;
            File selected = fc.getSelectedFile();
            if (selected != null && selected.isDirectory()) {
                rememberLastDirectory(config, BrowseKind.ROM, selected);
            }
            return selected;
        } finally {
            // The instance is shared with the file browsers.
            fc.setFileSelectionMode(JFileChooser.FILES_ONLY);
        }
    }

    private static void rememberLastDirectory(AmigaConfig config, BrowseKind kind, File dir) {
        switch (kind) {
            case ROM -> config.setLastRomDirectory(dir.getAbsolutePath());
            case MEDIA -> config.setLastMediaDirectory(dir.getAbsolutePath());
            case HDF -> config.setLastHdfDirectory(dir.getAbsolutePath());
            case WHDLOAD -> config.setLastWhdloadDirectory(dir.getAbsolutePath());
            default  -> config.setLastFloppyDirectory(dir.getAbsolutePath());
        }
        try {
            config.save();
        } catch (IOException ex) {
            System.err.println("[CONFIG] Cannot save the file browser's last folder: "
                    + ex.getMessage());
        }
    }
}
