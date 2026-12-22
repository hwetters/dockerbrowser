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

import dockerbrowser.vfs.ImageSource;
import dockerbrowser.vfs.ImageSource.LayerInfo;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.IntConsumer;

/** What an image consists of: a summary of its layers, what they hide, and its configuration. */
final class ImageInfoPanel extends JPanel {

    private static final String[] COLUMNS =
            {"Layer", "Layer size", "Image size", "Added", "Changed", "Removed", "Created", "Created by"};
    private static final int[] WIDTHS = {45, 80, 80, 60, 60, 60, 120, 560};
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    private final List<LayerInfo> layers;
    private final JTable table = new JTable();
    private final IntConsumer browse;

    /** @param browse receives the number of a layer to show in the file panel */
    ImageInfoPanel(ImageSource image, ViewerPanel configuration, OldVersionsPanel oldVersions, IntConsumer browse) {
        super(new BorderLayout());
        this.layers = image.layers();
        this.browse = browse;

        table.setModel(new Model());
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setDefaultRenderer(Object.class, new Renderer());
        for (int i = 0; i < WIDTHS.length; i++) {
            table.getColumnModel().getColumn(i).setPreferredWidth(Ui.scale(WIDTHS[i]));
        }
        JTextArea command = new JTextArea();
        command.setEditable(false);
        command.setLineWrap(true);
        command.setFont(Ui.mono());
        table.getSelectionModel().addListSelectionListener(e -> {
            int row = table.getSelectedRow();
            command.setText(row < 0 ? "" : layers.get(row).command());
            command.setCaretPosition(0);
        });
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e)) {
                    browseSelected();
                }
            }
        });
        Ui.bind(table, WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, "ENTER", this::browseSelected);

        JScrollPane commandPane = new JScrollPane(command);
        commandPane.setBorder(BorderFactory.createTitledBorder("Complete build step"));
        commandPane.setPreferredSize(new Dimension(Ui.scale(400), Ui.scale(150)));
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(table), commandPane);
        split.setResizeWeight(1);

        long total = layers.isEmpty() ? 0 : layers.getLast().imageSize();
        JLabel summary = new JLabel(String.format("%s   %s   %d layers, %s", image.label(), image.platform(),
                layers.size(), Ui.humanSize(total)));
        JPanel top = new JPanel(new BorderLayout(8, 0));
        top.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        top.add(summary);
        top.add(new JButton(Ui.action("Show only this layer", this::browseSelected)), BorderLayout.LINE_END);
        JLabel note = new JLabel("Image size is the total of all layers so far. Files that a later layer changes "
                + "or removes still count. Added, changed and removed are numbers of files.");
        note.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));

        JPanel layerTab = new JPanel(new BorderLayout());
        layerTab.add(top, BorderLayout.PAGE_START);
        layerTab.add(split);
        layerTab.add(note, BorderLayout.PAGE_END);
        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Layers", layerTab);
        tabs.addTab("Replaced and deleted files (" + image.oldVersions("/").size() + ")", oldVersions);
        tabs.addTab("Configuration", configuration);
        add(tabs);
        if (!layers.isEmpty()) {
            table.setRowSelectionInterval(0, 0);
        }
    }

    private void browseSelected() {
        int row = table.getSelectedRow();
        if (row >= 0) {
            browse.accept(layers.get(row).number());
        }
    }

    private final class Model extends AbstractTableModel {
        @Override
        public int getRowCount() {
            return layers.size();
        }

        @Override
        public int getColumnCount() {
            return COLUMNS.length;
        }

        @Override
        public String getColumnName(int column) {
            return COLUMNS[column];
        }

        @Override
        public Object getValueAt(int row, int column) {
            LayerInfo l = layers.get(row);
            return switch (column) {
                case 0 -> l.number();
                case 1 -> Ui.humanSize(l.size());
                case 2 -> Ui.humanSize(l.imageSize());
                case 3 -> count(l.added());
                case 4 -> count(l.changed());
                case 5 -> count(l.removed());
                case 6 -> l.created().equals(Instant.EPOCH) ? "" : TIME.format(l.created());
                default -> l.shortCommand();
            };
        }

        private String count(int n) {
            return n == 0 ? "" : String.format("%,d", n);
        }
    }

    private static final class Renderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable t, Object value, boolean selected, boolean focus,
                                                       int row, int column) {
            super.getTableCellRendererComponent(t, value, selected, false, row, column);
            setHorizontalAlignment(column < 6 ? SwingConstants.RIGHT : SwingConstants.LEFT);
            return this;
        }
    }
}
