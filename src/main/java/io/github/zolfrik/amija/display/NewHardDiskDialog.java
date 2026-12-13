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
import static io.github.zolfrik.amija.display.UiScaling.pad;
import static io.github.zolfrik.amija.display.UiScaling.px;

import io.github.zolfrik.amija.config.AmigaConfig;
import io.github.zolfrik.amija.i18n.Messages;
import io.github.zolfrik.amija.memory.HdfCreator;
import io.github.zolfrik.amija.memory.HdfCreator.FileSystem;
import io.github.zolfrik.amija.memory.HdfCreator.Layout;
import io.github.zolfrik.amija.memory.HdfCreator.Part;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SpinnerNumberModel;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dialog;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * The popup that creates a new, empty hard disk image: its size, how it is prepared
 * (partitioned and formatted, one formatted volume, or left for the Amiga to format), the
 * file system and the volumes. Then it asks where to save the file, writes it and returns
 * it.
 */
public final class NewHardDiskDialog {

    private static final Color BG       = new Color(0x2B, 0x2D, 0x31);
    private static final Color PANEL_BG = new Color(0x33, 0x36, 0x3B);
    private static final Color FG       = new Color(0xE6, 0xE6, 0xE8);
    private static final Color SUBFG    = new Color(0xA8, 0xAC, 0xB3);
    private static final Color ACCENT   = new Color(0x4D, 0x9D, 0xE0);
    private static final Color BORDER   = new Color(0x45, 0x49, 0x50);

    private static final int MB = 1 << 20;
    private static final int DEFAULT_SIZE_MB = 500;
    private static final int DEFAULT_SYSTEM_MB = 200;

    private NewHardDiskDialog() { }

    /**
     * Shows the (modal) popup; returns the image created, or {@code null} if the user gave
     * up. {@code config} supplies the folder the file browser opens in, and remembers the
     * one chosen.
     */
    public static File show(Window parent, AmigaConfig config) {
        return new Editor(parent, config).open();
    }

    private static final class Editor {

        private final AmigaConfig config;
        private final JDialog dialog;
        private final JSpinner size = spinner(DEFAULT_SIZE_MB, 10, (int) (HdfCreator.MAX_BYTES / MB), 50);
        private final JComboBox<String> layout = new JComboBox<>(new String[] {
                Messages.t("newhd.layout.partitioned"), Messages.t("newhd.layout.single"),
                Messages.t("newhd.layout.empty") });
        private final JComboBox<String> fs = new JComboBox<>(new String[] {
                Messages.t("newhd.fs.ffs"), Messages.t("newhd.fs.ffsintl"), Messages.t("newhd.fs.ofs") });
        private final JTextField systemName = field("System");
        private final JSpinner systemSize = spinner(DEFAULT_SYSTEM_MB, 10,
                (int) (HdfCreator.MAX_PARTITION_BYTES / MB), 10);
        private final JTextField workName = field("Work");
        private final JLabel summary = new JLabel(" ");
        private File created;

        Editor(Window parent, AmigaConfig config) {
            this.config = config;
            this.dialog = new JDialog(parent, Messages.t("newhd.title"), Dialog.ModalityType.APPLICATION_MODAL);
        }

        File open() {
            dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
            JPanel content = new JPanel(new BorderLayout());
            content.setBackground(BG);
            content.add(header(), BorderLayout.NORTH);
            content.add(rows(), BorderLayout.CENTER);
            dialog.getContentPane().setBackground(BG);
            dialog.getContentPane().setLayout(new BorderLayout());
            dialog.getContentPane().add(content, BorderLayout.CENTER);
            dialog.getContentPane().add(buttonBar(), BorderLayout.SOUTH);
            dialog.getRootPane().registerKeyboardAction(e -> dialog.dispose(),
                    KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);

            layout.addActionListener(e -> sync());
            size.addChangeListener(e -> sync());
            systemSize.addChangeListener(e -> sync());
            javax.swing.event.DocumentListener names = new javax.swing.event.DocumentListener() {
                @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { sync(); }
                @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { sync(); }
                @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { sync(); }
            };
            systemName.getDocument().addDocumentListener(names);
            workName.getDocument().addDocumentListener(names);
            sync();

            dialog.pack();
            dialog.setResizable(false);
            dialog.setLocationRelativeTo(dialog.getOwner());
            dialog.setVisible(true);
            return created;
        }

        private JPanel header() {
            JPanel header = new JPanel();
            header.setOpaque(false);
            header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
            header.setBorder(pad(14, 18, 6, 18));
            JLabel title = new JLabel(Messages.t("newhd.header"));
            title.setForeground(FG);
            title.setFont(derive(title.getFont(), Font.BOLD, 15f));
            title.setAlignmentX(Component.LEFT_ALIGNMENT);
            JLabel sub = new JLabel("<html><body style='width: 340px'>"
                    + Messages.t("newhd.subtitle") + "</body></html>");
            sub.setForeground(SUBFG);
            sub.setFont(derive(sub.getFont(), Font.PLAIN, 11f));
            sub.setAlignmentX(Component.LEFT_ALIGNMENT);
            header.add(title);
            header.add(Box.createVerticalStrut(3));
            header.add(sub);
            return header;
        }

        private JPanel rows() {
            JPanel panel = new JPanel(new GridBagLayout());
            panel.setBackground(PANEL_BG);
            panel.setBorder(BorderFactory.createCompoundBorder(pad(6, 18, 12, 18),
                    BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(BORDER, px(1)),
                            pad(10, 12, 10, 12))));
            int row = 0;
            row = add(panel, row, "newhd.size", size);
            row = add(panel, row, "newhd.layout", layout);
            row = add(panel, row, "newhd.fs", fs);
            row = add(panel, row, "newhd.system", systemName);
            row = add(panel, row, "newhd.systemsize", systemSize);
            row = add(panel, row, "newhd.work", workName);
            summary.setForeground(ACCENT);
            summary.setFont(derive(summary.getFont(), Font.PLAIN, 11f));
            GridBagConstraints gc = new GridBagConstraints();
            gc.gridy = row;
            gc.gridx = 0;
            gc.gridwidth = 2;
            gc.anchor = GridBagConstraints.WEST;
            gc.insets = new Insets(px(8), px(4), px(2), px(4));
            panel.add(summary, gc);
            return panel;
        }

        private int add(JPanel panel, int row, String key, JComponent field) {
            JLabel label = new JLabel(Messages.t(key));
            label.setForeground(FG);
            String tip = Messages.tOrNull(key + ".tip");
            if (tip != null) {
                String html = "<html><body style='width: 260px'>" + tip + "</body></html>";
                label.setToolTipText(html);
                field.setToolTipText(html);
            }
            GridBagConstraints gc = new GridBagConstraints();
            gc.gridy = row;
            gc.insets = new Insets(px(4), px(4), px(4), px(4));
            gc.anchor = GridBagConstraints.WEST;
            gc.gridx = 0;
            panel.add(label, gc);
            gc.gridx = 1;
            gc.weightx = 1;
            gc.fill = GridBagConstraints.HORIZONTAL;
            panel.add(field, gc);
            return row + 1;
        }

        private JPanel buttonBar() {
            JButton cancel = new JButton(Messages.t("button.cancel"));
            JButton create = new JButton(Messages.t("newhd.create"));
            cancel.setFocusPainted(false);
            create.setFocusPainted(false);
            create.setBackground(ACCENT);
            create.setForeground(Color.BLACK);
            create.setFont(create.getFont().deriveFont(Font.BOLD));
            cancel.addActionListener(e -> dialog.dispose());
            create.addActionListener(e -> create());
            JPanel bar = new JPanel(new BorderLayout());
            bar.setBackground(PANEL_BG);
            bar.setBorder(pad(10, 16, 10, 16));
            JPanel right = new JPanel();
            right.setOpaque(false);
            right.add(cancel);
            right.add(create);
            bar.add(right, BorderLayout.EAST);
            dialog.getRootPane().setDefaultButton(create);
            return bar;
        }

        private Layout chosenLayout() {
            return Layout.values()[layout.getSelectedIndex()];
        }

        private FileSystem chosenFs() {
            return FileSystem.values()[fs.getSelectedIndex()];
        }

        private long totalBytes() {
            return (long) (Integer) size.getValue() * MB;
        }

        private List<Part> parts() {
            String sys = name(systemName, "System");
            if (chosenLayout() != Layout.PARTITIONED) return List.of(new Part(sys, totalBytes()));
            return HdfCreator.defaultParts(totalBytes(), sys,
                    (long) (Integer) systemSize.getValue() * MB, name(workName, "Work"));
        }

        /** Fields enabled for the layout, and the line saying what will be written. */
        private void sync() {
            Layout l = chosenLayout();
            fs.setEnabled(l != Layout.EMPTY);
            systemName.setEnabled(l != Layout.EMPTY);
            systemSize.setEnabled(l == Layout.PARTITIONED);
            workName.setEnabled(l == Layout.PARTITIONED);
            String text;
            if (l == Layout.EMPTY) {
                text = Messages.t("newhd.summary.empty");
            } else if (l == Layout.SINGLE_VOLUME && totalBytes() > HdfCreator.MAX_PARTITION_BYTES) {
                text = Messages.t("newhd.summary.toolarge", HdfCreator.MAX_PARTITION_BYTES / MB);
            } else {
                StringBuilder sb = new StringBuilder();
                List<Part> parts = parts();
                for (int i = 0; i < parts.size(); i++) {
                    if (i > 0) sb.append(", ");
                    long mb = i == parts.size() - 1 && l == Layout.PARTITIONED
                            ? lastPartMb(parts) : parts.get(i).bytes() / MB;
                    sb.append(parts.get(i).volumeName()).append(": ").append(mb).append(" MB");
                }
                text = Messages.t("newhd.summary", sb.toString());
            }
            if (totalBytes() >= AmigaConfig.LARGE_HARD_DISK_BYTES) {
                text += " " + Messages.t("newhd.summary.a1200");
            }
            summary.setText("<html><body style='width: 320px'>" + text + "</body></html>");
            dialog.pack();
        }

        /** The last partition takes every whole cylinder left. */
        private long lastPartMb(List<Part> parts) {
            long used = 0;
            for (int i = 0; i < parts.size() - 1; i++) used += parts.get(i).bytes();
            long disk = HdfCreator.roundToCylinders(totalBytes())
                    - (long) HdfCreator.HEADS * HdfCreator.SECTORS * 512;
            return (disk - used) / MB;
        }

        private void create() {
            Layout l = chosenLayout();
            if (l == Layout.SINGLE_VOLUME && totalBytes() > HdfCreator.MAX_PARTITION_BYTES) {
                JOptionPane.showMessageDialog(dialog,
                        Messages.t("newhd.summary.toolarge", HdfCreator.MAX_PARTITION_BYTES / MB),
                        Messages.t("newhd.title"), JOptionPane.WARNING_MESSAGE);
                return;
            }
            File target = chooseTarget(l == Layout.EMPTY ? "HardDisk" : name(systemName, "System"));
            if (target == null) return;
            dialog.setCursor(Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR));
            try {
                Path p = target.toPath();
                Files.deleteIfExists(p);
                HdfCreator.create(p, totalBytes(), l, chosenFs(), parts());
                created = target;
                dialog.dispose();
            } catch (IOException | RuntimeException ex) {
                JOptionPane.showMessageDialog(dialog, Messages.t("newhd.failed", ex.getMessage()),
                        Messages.t("newhd.title"), JOptionPane.ERROR_MESSAGE);
            } finally {
                dialog.setCursor(Cursor.getDefaultCursor());
            }
        }

        /** Asks where to save the image; confirms before replacing an existing file. */
        private File chooseTarget(String suggested) {
            JFileChooser fc = FastFileChooser.acquire();
            fc.setDialogTitle(Messages.t("newhd.save"));
            FileNameExtensionFilter filter = new FileNameExtensionFilter(Messages.t("chooser.hdf"), "hdf");
            fc.setFileFilter(filter);
            String last = config.lastHdfDirectory();
            if (!last.isEmpty() && new File(last).isDirectory()) fc.setCurrentDirectory(new File(last));
            fc.setSelectedFile(new File(fc.getCurrentDirectory(), suggested + ".hdf"));
            fc.rescanCurrentDirectory();
            while (true) {
                if (fc.showSaveDialog(dialog) != JFileChooser.APPROVE_OPTION) return null;
                File f = fc.getSelectedFile();
                if (!f.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".hdf")) {
                    f = new File(f.getParentFile(), f.getName() + ".hdf");
                }
                if (f.exists() && JOptionPane.showConfirmDialog(dialog,
                        Messages.t("newhd.overwrite", f.getName()), Messages.t("newhd.title"),
                        JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.YES_OPTION) {
                    continue;
                }
                if (f.getParentFile() != null) {
                    config.setLastHdfDirectory(f.getParentFile().getAbsolutePath());
                    try {
                        config.save();
                    } catch (IOException ex) {
                        System.err.println("[CONFIG] Cannot save the file browser's last folder: "
                                + ex.getMessage());
                    }
                }
                return f;
            }
        }

        private static String name(JTextField f, String fallback) {
            String s = f.getText().trim().replace(":", "").replace("/", "");
            return s.isEmpty() ? fallback : s.length() > 30 ? s.substring(0, 30) : s;
        }

        private static JTextField field(String text) {
            JTextField f = new JTextField(text, 16);
            return f;
        }

        private static JSpinner spinner(int value, int min, int max, int step) {
            return new JSpinner(new SpinnerNumberModel(value, min, max, step));
        }
    }
}
