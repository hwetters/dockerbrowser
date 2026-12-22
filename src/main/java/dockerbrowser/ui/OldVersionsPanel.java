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
import dockerbrowser.vfs.ImageSource.OldVersion;

import javax.swing.Action;
import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.JToolBar;
import javax.swing.ListSelectionModel;
import javax.swing.RowFilter;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableRowSorter;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.Locale;

/** Files that a later layer replaced or deleted, but which are still in the image. */
final class OldVersionsPanel extends JPanel {

    private static final String[] COLUMNS = {"Path", "Size", "From layer", "What happened", "Mode", "Owner"};
    private static final int[] WIDTHS = {480, 90, 80, 160, 100, 80};

    private final MainPanel main;
    private final ImageSource image;
    private final List<OldVersion> versions;
    private final JTable table;
    private final TableRowSorter<Model> sorter;
    private final JTextField filter = new JTextField(20);
    private final JCheckBox deletedOnly = new JCheckBox("Deleted files only");
    private final JLabel status = new JLabel();
    private final Action text = Ui.action("View as text", () -> view(ViewerPanel.Mode.TEXT));
    private final Action hex = Ui.action("View as hex", () -> view(ViewerPanel.Mode.HEX));
    private final Action compare = Ui.action("Compare with replacement", this::compare);

    /** @param path file or directory to list the old versions of; "/" for everything */
    OldVersionsPanel(MainPanel main, ImageSource image, String path) {
        super(new BorderLayout());
        this.main = main;
        this.image = image;
        this.versions = image.oldVersions(path);
        Model model = new Model();
        table = new JTable(model);
        sorter = new TableRowSorter<>(model);

        JToolBar bar = new JToolBar();
        bar.setFloatable(false);
        bar.add(text);
        bar.add(hex);
        bar.add(compare).setToolTipText("Shows what the later layer changed");
        bar.addSeparator();
        bar.add(deletedOnly);
        bar.addSeparator();
        bar.add(new JLabel("Path contains: "));
        bar.add(filter);
        deletedOnly.addActionListener(e -> applyFilter());
        filter.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                applyFilter();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                applyFilter();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                applyFilter();
            }
        });

        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setShowGrid(false);
        table.setRowSorter(sorter);
        Renderer renderer = new Renderer();
        table.setDefaultRenderer(Object.class, renderer);
        table.setDefaultRenderer(Long.class, renderer);
        table.setDefaultRenderer(Integer.class, renderer);
        for (int i = 0; i < WIDTHS.length; i++) {
            table.getColumnModel().getColumn(i).setPreferredWidth(Ui.scale(WIDTHS[i]));
        }
        table.getSelectionModel().addListSelectionListener(e -> updateActions());
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e)) {
                    view(ViewerPanel.Mode.AUTO);
                }
            }
        });
        Ui.bind(table, WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, "ENTER", () -> view(ViewerPanel.Mode.AUTO));
        Ui.bind(table, WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, "F3", () -> view(ViewerPanel.Mode.AUTO));
        Ui.bind(table, WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, "F4", () -> view(ViewerPanel.Mode.HEX));

        status.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
        add(bar, BorderLayout.PAGE_START);
        add(new JScrollPane(table));
        add(status, BorderLayout.PAGE_END);
        applyFilter();
        if (!versions.isEmpty()) {
            table.setRowSelectionInterval(0, 0);
        }
        updateActions();
    }

    private void applyFilter() {
        String wanted = filter.getText().strip().toLowerCase(Locale.ROOT);
        sorter.setRowFilter(new RowFilter<>() {
            @Override
            public boolean include(Entry<? extends Model, ? extends Integer> row) {
                OldVersion v = versions.get(row.getIdentifier());
                return (v.deleted() || !deletedOnly.isSelected())
                        && v.entry().path().toLowerCase(Locale.ROOT).contains(wanted);
            }
        });
        status.setText(versions.isEmpty() ? "No file was replaced or deleted by a later layer"
                : String.format("%,d of %,d old versions shown. They take up %s in the image.",
                table.getRowCount(), versions.size(), Ui.humanSize(image.spaceOf(versions))));
    }

    private OldVersion selected() {
        int row = table.getSelectedRow();
        return row < 0 ? null : versions.get(table.convertRowIndexToModel(row));
    }

    private void updateActions() {
        OldVersion v = selected();
        boolean file = v != null && v.entry().isFile();
        text.setEnabled(file);
        hex.setEnabled(file);
        compare.setEnabled(file && !v.deleted());
    }

    private void view(ViewerPanel.Mode mode) {
        OldVersion v = selected();
        if (v != null && v.entry().isFile()) {
            main.viewOld(image, v, mode);
        }
    }

    private void compare() {
        OldVersion v = selected();
        if (v != null) {
            main.diffOld(image, v);
        }
    }

    private final class Model extends AbstractTableModel {
        @Override
        public int getRowCount() {
            return versions.size();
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
        public Class<?> getColumnClass(int column) {
            return column == 1 ? Long.class : column == 2 ? Integer.class : String.class;
        }

        @Override
        public Object getValueAt(int row, int column) {
            OldVersion v = versions.get(row);
            return switch (column) {
                case 0 -> v.entry().isSymlink() ? v.entry().path() + " → " + v.entry().linkTarget() : v.entry().path();
                case 1 -> v.entry().size();
                case 2 -> v.entry().layer();
                case 3 -> (v.deleted() ? "Deleted in layer " : "Replaced in layer ") + v.endedBy();
                case 4 -> v.entry().modeString();
                default -> v.entry().owner();
            };
        }
    }

    private static final class Renderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable t, Object value, boolean selected, boolean focus,
                                                       int row, int column) {
            super.getTableCellRendererComponent(t, value instanceof Long n ? String.format("%,d", n) : value,
                    selected, false, row, column);
            setHorizontalAlignment(value instanceof Number ? SwingConstants.RIGHT : SwingConstants.LEFT);
            setFont(column == 4 ? Ui.mono() : t.getFont());
            return this;
        }
    }
}
