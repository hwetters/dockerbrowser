/*
 * Docker Browser - browses and compares local files and container images
 * Copyright © 2026 Henrik Wetterström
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
package dockerbrowser.ui;

import dockerbrowser.compare.Comparison.Status;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** The settings dialog's content. */
final class SettingsPanel extends JPanel {

    private final JComboBox<Settings.Look> look = new JComboBox<>(
            Arrays.stream(Settings.Look.values()).filter(Settings.Look::isAvailable).toArray(Settings.Look[]::new));
    private final JLabel desktopNote = new JLabel("Light or dark mode and size follow the desktop's GTK theme.");
    private final JRadioButton light = new JRadioButton("Light");
    private final JRadioButton dark = new JRadioButton("Dark");
    private final JComboBox<Settings.Accent> accent = new JComboBox<>(Settings.Accent.values());
    private final JComboBox<Integer> zoom = new JComboBox<>(Settings.ZOOMS.toArray(new Integer[0]));

    private final JCheckBox showHidden = new JCheckBox("Show hidden files");
    private final JTextField hiddenNames = new JTextField(28);
    private final JComboBox<FilePanel.Column> sortColumn =
            new JComboBox<>(Settings.SORT_COLUMNS.toArray(new FilePanel.Column[0]));
    private final JComboBox<String> order = new JComboBox<>(new String[]{"Ascending", "Descending"});
    private final JCheckBox directoriesFirst = new JCheckBox("Directories before files");
    private final JCheckBox sync = new JCheckBox("Sync browsing");
    private final JTextField leftStart = new JTextField(28);
    private final JTextField rightStart = new JTextField(28);
    private final Map<Status, JCheckBox> differences = new EnumMap<>(Status.class);

    SettingsPanel(Settings current) {
        super(new BorderLayout());
        ButtonGroup modes = new ButtonGroup();
        modes.add(light);
        modes.add(dark);
        zoom.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                          boolean selected, boolean focus) {
                return super.getListCellRendererComponent(list, value + " %", index, selected, focus);
            }
        });
        hiddenNames.setToolTipText("Separated by commas; * stands for any text and ? for one character. "
                + "Like dot files, these are shown when \"Show hidden files\" is on.");
        hiddenNames.putClientProperty("JTextField.placeholderText", "*.pyc, __pycache__");
        String location = "A directory, podman:IMAGE, docker:IMAGE or registry:HOST/IMAGE";
        for (JTextField f : new JTextField[]{leftStart, rightStart}) {
            f.setToolTipText(location);
            f.putClientProperty("JTextField.placeholderText", "Home directory");
        }

        Form appearance = new Form();
        appearance.row("Look and feel:", look);
        appearance.row("Mode:", line(light, dark));
        appearance.row("Accent colour:", accent);
        appearance.row("Size:", zoom);
        appearance.row("", desktopNote);
        look.addActionListener(e -> lookChosen());

        Form files = new Form();
        files.row("Filter:", showHidden);
        files.row("Also treat as hidden:", hiddenNames);
        files.row("Sort by:", line(sortColumn, order));
        files.row("", directoriesFirst);

        Form start = new Form();
        start.row("Left panel:", leftStart);
        start.row("Right panel:", rightStart);
        start.row("", sync);

        JPanel kinds = new JPanel();
        kinds.setLayout(new BoxLayout(kinds, BoxLayout.PAGE_AXIS));
        for (Status s : Status.values()) {
            if (Settings.LISTED.contains(s)) {
                JCheckBox box = new JCheckBox(s.toString());
                differences.put(s, box);
                kinds.add(box);
            }
        }
        Form comparison = new Form();
        comparison.row("Differences shown at first:", kinds);

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Appearance", appearance.atTop());
        tabs.addTab("Files", files.atTop());
        tabs.addTab("Startup", start.atTop());
        tabs.addTab("Comparison", comparison.atTop());
        add(tabs);
        fill(current);
    }

    private static JPanel line(JComponent... parts) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
        for (JComponent c : parts) {
            if (p.getComponentCount() > 0) {
                p.add(Box.createHorizontalStrut(Ui.scale(8)));
            }
            p.add(c);
        }
        return p;
    }

    /** Labels on the left, fields on the right. */
    private static final class Form extends JPanel {
        private int rows;

        Form() {
            super(new GridBagLayout());
            setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        }

        void row(String text, JComponent field) {
            GridBagConstraints c = new GridBagConstraints();
            c.gridy = rows++;
            c.insets = new Insets(4, 0, 4, 12);
            c.anchor = GridBagConstraints.FIRST_LINE_START;
            JLabel label = new JLabel(text);
            label.setLabelFor(field);
            label.setBorder(BorderFactory.createEmptyBorder(3, 0, 0, 0));
            add(label, c);
            c.gridx = 1;
            c.weightx = 1;
            c.insets = new Insets(4, 0, 4, 0);
            if (field instanceof JTextField) {
                c.fill = GridBagConstraints.HORIZONTAL;
            }
            add(field, c);
        }

        JPanel atTop() {
            JPanel p = new JPanel(new BorderLayout());
            p.add(this, BorderLayout.PAGE_START);
            return p;
        }
    }

    private void lookChosen() {
        boolean desktop = ((Settings.Look) look.getSelectedItem()).followsDesktop();
        light.setEnabled(!desktop);
        dark.setEnabled(!desktop);
        zoom.setEnabled(!desktop);
        desktopNote.setVisible(desktop);
    }

    void fill(Settings s) {
        look.setSelectedItem(s.look());
        lookChosen();
        (s.dark() ? dark : light).setSelected(true);
        accent.setSelectedItem(s.accent());
        zoom.setSelectedItem(s.zoom());
        showHidden.setSelected(s.showHidden());
        hiddenNames.setText(s.hiddenNames());
        sortColumn.setSelectedItem(s.sortColumn());
        order.setSelectedIndex(s.ascending() ? 0 : 1);
        directoriesFirst.setSelected(s.directoriesFirst());
        sync.setSelected(s.sync());
        leftStart.setText(s.leftStart());
        rightStart.setText(s.rightStart());
        differences.forEach((status, box) -> box.setSelected(s.differences().contains(status)));
    }

    Settings settings() {
        return new Settings((Settings.Look) look.getSelectedItem(), dark.isSelected(),
                (Settings.Accent) accent.getSelectedItem(), (Integer) zoom.getSelectedItem(),
                showHidden.isSelected(), hiddenNames.getText().strip(),
                (FilePanel.Column) sortColumn.getSelectedItem(), order.getSelectedIndex() == 0,
                directoriesFirst.isSelected(), sync.isSelected(),
                leftStart.getText().strip(), rightStart.getText().strip(),
                differences.keySet().stream().filter(s -> differences.get(s).isSelected())
                        .collect(Collectors.toSet()));
    }

    /** @param apply called for each OK or Apply */
    static void show(Component parent, Settings current, Consumer<Settings> apply) {
        JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(parent), "Settings",
                Dialog.ModalityType.APPLICATION_MODAL);
        SettingsPanel panel = new SettingsPanel(current);
        JButton ok = new JButton(Ui.action("OK", () -> {
            apply.accept(panel.settings());
            dialog.dispose();
        }));
        JPanel right = new JPanel(new FlowLayout(FlowLayout.TRAILING, 6, 0));
        right.add(ok);
        right.add(new JButton(Ui.action("Cancel", dialog::dispose)));
        right.add(new JButton(Ui.action("Apply", () -> {
            apply.accept(panel.settings());
            dialog.pack(); // The size of text and controls may have changed
        })));
        JPanel buttons = new JPanel(new BorderLayout(24, 0));
        buttons.setBorder(BorderFactory.createEmptyBorder(8, 12, 12, 6));
        buttons.add(new JButton(Ui.action("Restore defaults", () -> panel.fill(Settings.DEFAULTS))),
                BorderLayout.LINE_START);
        buttons.add(right);
        JPanel content = new JPanel(new BorderLayout());
        content.add(panel);
        content.add(buttons, BorderLayout.PAGE_END);
        dialog.setContentPane(content);
        dialog.getRootPane().setDefaultButton(ok);
        Ui.bind(dialog.getRootPane(), WHEN_IN_FOCUSED_WINDOW, "ESCAPE", dialog::dispose);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        dialog.pack();
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
    }
}
