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

import io.github.zolfrik.amija.common.AppHome;
import io.github.zolfrik.amija.config.AmigaConfig;
import io.github.zolfrik.amija.display.crt.CrtModeExport;
import io.github.zolfrik.amija.display.crt.AmigaRaster;
import io.github.zolfrik.amija.display.crt.CrtDisplays;
import io.github.zolfrik.amija.display.crt.CrtControl;
import io.github.zolfrik.amija.display.crt.CrtOutput;
import io.github.zolfrik.amija.display.crt.WindowsCrtInstall;
import io.github.zolfrik.amija.display.crt.WindowsDisplays;
import io.github.zolfrik.amija.i18n.Messages;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import javax.swing.event.ChangeListener;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * The "CRT" section of the F12 popup ({@code docs/real-crt-native-plan.md}): which monitor is
 * the CRT, the super resolution, interlace, installing the Amiga modes for that monitor and
 * starting the output. Windows only.
 *
 * <p>Installing writes to the system through one elevation prompt and takes effect after the
 * PC restarts; reading what is installed takes a few seconds, so both run off the event
 * thread. The output itself, like the MiSTer one, lives outside the popup.
 */
final class CrtSection {

    private static final int REFRESH_MS = 500;

    /** Folder of the home where Export writes the EDID and the modelines. */
    private static final String EXPORT_DIR = "crt";

    private CrtSection() {
    }

    record Built(JComponent panel, Runnable applyToConfig, Runnable dispose) {
    }

    /** A monitor in the drop-down: its device instance and what the user reads. */
    private record Monitor(String instance, String label) {
        @Override
        public String toString() {
            return label;
        }
    }

    /** A super resolution factor in the drop-down. */
    private record Factor(int k) {
        @Override
        public String toString() {
            return Messages.t(k == 1 ? "crt.superres.native" : "crt.superres.factor", k);
        }
    }

    /**
     * Whether the popup shows the section: where the output can run, and where it cannot but
     * the user should be told why (a Wayland session).
     */
    static boolean applies() {
        CrtDisplays d = CrtDisplays.system();
        return d.available() || d.unavailableReason() != null;
    }

    static Built build(AmigaConfig config, CrtControl control,
                       Function<String, JComponent> section,
                       RemotePlaySection.Widgets widgets) {
        JComponent panel = section.apply(Messages.t("section.crt"));
        CrtDisplays displays = CrtDisplays.system();
        if (!displays.available()) {
            JTextField reason = widgets.readOnlyText(Messages.t(displays.unavailableReason()));
            widgets.addRow(panel, 0, "label.crt.status", reason, null);
            return new Built(panel, () -> { }, () -> { });
        }
        // Where AmiJa makes the modes for each session there is nothing to install, and the
        // texts that speak of installing and restarting have their own version.
        boolean installs = displays.installsModes();
        String sessionSuffix = installs ? "" : ".session";

        JComboBox<Monitor> monitorCombo = widgets.combo(monitors(displays,
                config.crtValue("display")));
        JLabel monitorLabel = widgets.addRow(panel, 0, "label.crt.display", monitorCombo, null);
        if (!installs) {
            widgets.tip("label.crt.display" + sessionSuffix, monitorLabel, monitorCombo);
        }

        List<Factor> factors = new ArrayList<>();
        for (int k : AmigaRaster.SUPER_RESOLUTION_FACTORS) {
            factors.add(new Factor(k));
        }
        JComboBox<Factor> factorCombo = widgets.combo(factors.toArray(new Factor[0]));
        factorCombo.setSelectedItem(new Factor(factor(config)));
        JLabel factorLabel = widgets.addRow(panel, 1, "label.crt.superres", factorCombo, null);
        if (!installs) {
            widgets.tip("label.crt.superres" + sessionSuffix, factorLabel, factorCombo);
        }

        JCheckBox laceCheck = widgets.check(Messages.t("crt.interlace.on"),
                !"false".equalsIgnoreCase(String.valueOf(config.crtValue("interlace"))));
        widgets.addRow(panel, 2, "label.crt.interlace", laceCheck, null);

        JTextField modesField = widgets.readOnlyText("");
        JButton installButton = widgets.button(Messages.t("button.crt.install"));
        JButton uninstallButton = widgets.button(Messages.t("button.crt.uninstall"));
        JButton exportButton = widgets.button(Messages.t("button.crt.export"));
        // The field and its three buttons share the field column, so together they are as wide
        // as the drop-downs of the other rows.
        modesField.setColumns(10);
        JPanel modesButtons = new JPanel(new java.awt.GridLayout(1, 3, 6, 0));
        modesButtons.setOpaque(false);
        modesButtons.add(installButton);
        modesButtons.add(uninstallButton);
        modesButtons.add(exportButton);
        JPanel modesPanel = new JPanel(new java.awt.BorderLayout(6, 0));
        modesPanel.setOpaque(false);
        modesPanel.add(modesField, java.awt.BorderLayout.CENTER);
        modesPanel.add(modesButtons, java.awt.BorderLayout.EAST);
        installButton.setVisible(installs);
        uninstallButton.setVisible(installs);
        JLabel modesLabel = widgets.addRow(panel, 3, "label.crt.modes", modesPanel, null);
        widgets.tip("label.crt.modes" + sessionSuffix, modesLabel, modesField);
        widgets.tip("button.crt.install", installButton);
        widgets.tip("button.crt.uninstall", uninstallButton);
        widgets.tip("button.crt.export", exportButton);

        JSpinner hShift = spinner(intValue(config, "hshift"), CrtOutput.H_SHIFT_MAX);
        JSpinner vShift = spinner(intValue(config, "vshift"), CrtOutput.V_SHIFT_MAX);
        JLabel hShiftName = new JLabel(Messages.t("mister.position.hshift"));
        JLabel vShiftName = new JLabel(Messages.t("mister.position.vshift"));
        JPanel positionPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        positionPanel.setOpaque(false);
        positionPanel.add(hShiftName);
        positionPanel.add(hShift);
        positionPanel.add(vShiftName);
        positionPanel.add(vShift);
        widgets.addRow(panel, 4, "label.crt.position", positionPanel, null);
        widgets.tip("label.mister.hshift", hShiftName, hShift);
        widgets.tip("label.mister.vshift", vShiftName, vShift);

        JTextField statusField = widgets.readOnlyText("");
        widgets.addRow(panel, 5, "label.crt.status", statusField, null);

        JButton startButton = widgets.button(Messages.t("button.crt.start"));
        widgets.addRow(panel, 6, "label.crt.output", startButton, null);

        List<JComponent> fixedWhileRunning = List.of(monitorCombo, factorCombo, laceCheck,
                installButton);

        Runnable applyToConfig = () -> {
            Monitor m = (Monitor) monitorCombo.getSelectedItem();
            config.setCrtValue("display", m == null ? "" : m.instance());
            config.setCrtValue("superres",
                    Integer.toString(((Factor) factorCombo.getSelectedItem()).k()));
            config.setCrtValue("interlace", Boolean.toString(laceCheck.isSelected()));
            config.setCrtValue("hshift", hShift.getValue().toString());
            config.setCrtValue("vshift", vShift.getValue().toString());
        };

        // The picture moves while the user watches the tube: each step reaches the running
        // output at once, and the configuration with it.
        ChangeListener geometry = e -> {
            config.setCrtValue("hshift", hShift.getValue().toString());
            config.setCrtValue("vshift", vShift.getValue().toString());
            control.setCrtGeometry((Integer) hShift.getValue(), (Integer) vShift.getValue());
        };
        hShift.addChangeListener(geometry);
        vShift.addChangeListener(geometry);

        boolean[] busy = {false};
        // Uninstall is offered only when there is something of AmiJa's to take away.
        boolean[] removable = {false};
        Runnable sync = () -> {
            boolean running = control.isCrtRunning();
            startButton.setText(Messages.t(running ? "button.crt.stop" : "button.crt.start"));
            for (JComponent c : fixedWhileRunning) {
                c.setEnabled(!running && !busy[0]);
            }
            uninstallButton.setEnabled(!running && !busy[0] && removable[0]);
            startButton.setEnabled(!busy[0]);
            statusField.setText(control.crtStatus());
        };

        Runnable readModes = () -> {
            Monitor m = (Monitor) monitorCombo.getSelectedItem();
            removable[0] = false;
            sync.run();
            if (m == null) {
                modesField.setText(Messages.t("msg.crt.nomonitor"));
                return;
            }
            if (!installs) {
                modesField.setText(Messages.t("msg.crt.modes.session"));
                return;
            }
            modesField.setText(Messages.t("msg.crt.modes.reading"));
            new SwingWorker<String, Void>() {
                private volatile boolean found;

                @Override
                protected String doInBackground() throws Exception {
                    WindowsCrtInstall.State s = WindowsCrtInstall.read(m.instance());
                    found = s.removable();
                    CrtDisplays.Output o = displays.outputOf(m.instance());
                    return modesText(s, o == null ? null
                            : WindowsDisplays.adapterId(o.deviceName()));
                }

                @Override
                protected void done() {
                    if (monitorCombo.getSelectedItem() != m) {
                        return;   // another monitor was chosen meanwhile, with a read of its own
                    }
                    try {
                        modesField.setText(get());
                        removable[0] = found;
                    } catch (Exception e) {
                        modesField.setText(Messages.t("msg.crt.modes.unknown"));
                        removable[0] = true;   // not known: the script checks by itself
                    }
                    sync.run();
                }
            }.execute();
        };

        monitorCombo.addActionListener(e -> readModes.run());

        installButton.addActionListener(e -> elevate(panel, monitorCombo, widgets, busy, sync,
                readModes, true, ((Factor) factorCombo.getSelectedItem()).k()));
        uninstallButton.addActionListener(e -> elevate(panel, monitorCombo, widgets, busy, sync,
                readModes, false, 1));

        exportButton.addActionListener(e -> {
            java.nio.file.Path dir = AppHome.resolve(EXPORT_DIR);
            try {
                CrtModeExport.export(dir, ((Factor) factorCombo.getSelectedItem()).k());
                JOptionPane.showMessageDialog(panel, Messages.t("msg.crt.exported", dir),
                        Messages.t("section.crt"), JOptionPane.INFORMATION_MESSAGE);
            } catch (java.io.IOException ex) {
                widgets.error(Messages.t("msg.crt.export.failed", dir, ex.getMessage()));
            }
        });

        startButton.addActionListener(e -> {
            if (control.isCrtRunning()) {
                control.stopCrt();
            } else {
                applyToConfig.run();
                String error = control.startCrt();
                if (error != null) {
                    widgets.error(error);
                }
            }
            sync.run();
        });

        Timer timer = new Timer(REFRESH_MS, e -> sync.run());
        timer.start();
        sync.run();
        readModes.run();
        return new Built(panel, applyToConfig, timer::stop);
    }

    /**
     * What the modes field says for the state read: installed or not, whose EDID, which
     * adapter the monitor hangs on (the one Install writes for, on a PC with two graphics
     * chips), and a warning when Windows shows the output on another adapter.
     *
     * @param adapterId the device ID of the adapter Windows shows the output on, or null
     */
    static String modesText(WindowsCrtInstall.State s, String adapterId) {
        String text;
        if (s.edidInstalled()) {
            text = Messages.t(s.emudriver() ? "msg.crt.modes.installed.emudriver"
                    : s.intelInstalled() ? "msg.crt.modes.installed.intel"
                    : "msg.crt.modes.installed");
            if (s.foreignEdidKept()) {
                text += " " + Messages.t("msg.crt.modes.kept");
            }
        } else {
            text = Messages.t(s.foreignEdid() ? "msg.crt.modes.foreign" : "msg.crt.modes.none");
        }
        if (s.adapterName() != null && !s.adapterName().isBlank()) {
            text += " " + Messages.t("msg.crt.modes.adapter", s.adapterName().trim());
        }
        if (!s.sameAdapter(adapterId)) {
            text += " " + Messages.t("msg.crt.modes.otheradapter");
        }
        return text;
    }

    /** Installs or removes the modes for the chosen monitor, off the event thread. */
    private static void elevate(JComponent panel, JComboBox<Monitor> monitorCombo,
                                RemotePlaySection.Widgets widgets, boolean[] busy,
                                Runnable sync, Runnable readModes, boolean install, int k) {
        Monitor m = (Monitor) monitorCombo.getSelectedItem();
        if (m == null) {
            widgets.error(Messages.t("msg.crt.nomonitor"));
            return;
        }
        busy[0] = true;
        sync.run();
        new SwingWorker<Boolean, Void>() {
            @Override
            protected Boolean doInBackground() throws Exception {
                return install
                        ? WindowsCrtInstall.install(m.instance(), WindowsCrtInstall.modes(k))
                        : WindowsCrtInstall.uninstall(m.instance());
            }

            @Override
            protected void done() {
                busy[0] = false;
                sync.run();
                boolean ok;
                try {
                    ok = get();
                } catch (Exception e) {
                    ok = false;
                }
                if (ok) {
                    JOptionPane.showMessageDialog(panel, Messages.t(install
                                    ? "msg.crt.installed" : "msg.crt.uninstalled"),
                            Messages.t("section.crt"), JOptionPane.INFORMATION_MESSAGE);
                } else {
                    widgets.error(Messages.t("msg.crt.elevation.failed"));
                }
                readModes.run();
            }
        }.execute();
    }

    /** The monitors that can be the CRT: every one but the primary, the configured one first. */
    private static Monitor[] monitors(CrtDisplays displays, String configured) {
        List<Monitor> out = new ArrayList<>();
        Monitor chosen = null;
        String suffix = displays.installsModes() ? "" : ".session";
        for (CrtDisplays.Output o : displays.outputs()) {
            if (o.primary()) {
                continue;
            }
            String label = Messages.t((o.attached() ? "crt.monitor.item" : "crt.monitor.inactive")
                            + suffix, o.monitorName(), o.adapter(),
                    o.deviceName().replace("\\\\.\\", ""));
            Monitor m = new Monitor(o.monitorInstance(), label);
            if (o.monitorInstance().equalsIgnoreCase(String.valueOf(configured))) {
                chosen = m;
            } else {
                out.add(m);
            }
        }
        if (chosen == null && configured != null && !configured.isBlank()) {
            chosen = new Monitor(configured, Messages.t("crt.monitor.absent", configured));
        }
        if (chosen != null) {
            out.add(0, chosen);
        }
        return out.toArray(new Monitor[0]);
    }

    private static int intValue(AmigaConfig config, String key) {
        try {
            return Integer.parseInt(String.valueOf(config.crtValue(key)));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static JSpinner spinner(int value, int max) {
        JSpinner s = new JSpinner(new SpinnerNumberModel(
                Math.max(-max, Math.min(max, value)), -max, max, 1));
        ((JSpinner.DefaultEditor) s.getEditor()).getTextField().setColumns(3);
        return s;
    }

    private static int factor(AmigaConfig config) {
        try {
            int k = Integer.parseInt(String.valueOf(config.crtValue("superres")));
            return AmigaRaster.SUPER_RESOLUTION_FACTORS.contains(k) ? k
                    : AmigaRaster.DEFAULT_SUPER_RESOLUTION;
        } catch (NumberFormatException e) {
            return AmigaRaster.DEFAULT_SUPER_RESOLUTION;
        }
    }
}
