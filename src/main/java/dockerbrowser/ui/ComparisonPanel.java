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

import dockerbrowser.compare.Comparison;
import dockerbrowser.compare.Comparison.Difference;
import dockerbrowser.compare.Comparison.Status;
import dockerbrowser.vfs.Entry;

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
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** The list of differences between two trees. */
final class ComparisonPanel extends JPanel {

    private static final String[] COLUMNS = {"Difference", "Path", "Left size", "Right size", "Details"};
    private static final int[] WIDTHS = {130, 420, 90, 90, 330};

    private final MainPanel main;
    private final Comparison comparison;
    private final List<Difference> rows;
    private final Set<Status> shown = EnumSet.noneOf(Status.class);
    private final Model model;
    private final JTable table;
    private final TableRowSorter<Model> sorter;
    private final JTextField filter = new JTextField(20);
    private final JLabel status = new JLabel();

    ComparisonPanel(MainPanel main, Comparison comparison) {
        super(new BorderLayout());
        this.main = main;
        this.comparison = comparison;
        shown.addAll(main.settings().differences());
        this.rows = comparison.differences();
        // Not field initializers: the sorter asks for the row count right away
        this.model = new Model();
        this.table = new JTable(model);
        this.sorter = new TableRowSorter<>(model);

        JToolBar bar = new JToolBar();
        bar.setFloatable(false);
        bar.add(Ui.action("Show difference", this::open)).setToolTipText("Enter or double-click");
        bar.add(Ui.action("Show in panels", this::reveal));
        if (comparison.left.isImage() && comparison.right.isImage()) {
            bar.add(Ui.action("Compare image configuration",
                    () -> main.compareConfig(comparison.left, comparison.right)));
        }
        bar.addSeparator();
        for (Status s : Status.values()) {
            long count = rows.stream().filter(d -> d.status() == s).count();
            if (count > 0) {
                JCheckBox box = new JCheckBox(s + " (" + count + ")", shown.contains(s));
                box.addActionListener(e -> {
                    if (box.isSelected()) {
                        shown.add(s);
                    } else {
                        shown.remove(s);
                    }
                    applyFilter();
                });
                bar.add(box);
            }
        }
        bar.addSeparator();
        bar.add(new JLabel("Path contains: "));
        bar.add(filter);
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

        JLabel header = new JLabel("<html><b>Left:</b> " + escape(main.describe(comparison.left, comparison.leftRoot))
                + "<br><b>Right:</b> " + escape(main.describe(comparison.right, comparison.rightRoot)) + "</html>");
        header.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        JPanel top = new JPanel(new BorderLayout());
        top.add(header, BorderLayout.PAGE_START);
        top.add(bar);

        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setShowGrid(false);
        table.setRowSorter(sorter);
        Renderer renderer = new Renderer();
        table.setDefaultRenderer(Object.class, renderer);
        table.setDefaultRenderer(Long.class, renderer);
        for (int i = 0; i < WIDTHS.length; i++) {
            table.getColumnModel().getColumn(i).setPreferredWidth(Ui.scale(WIDTHS[i]));
        }
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e)) {
                    open();
                }
            }
        });
        Ui.bind(table, WHEN_FOCUSED, "ENTER", this::open);
        status.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
        add(top, BorderLayout.PAGE_START);
        add(new JScrollPane(table));
        add(status, BorderLayout.PAGE_END);
        applyFilter();
        if (table.getRowCount() > 0) {
            table.setRowSelectionInterval(0, 0);
        }
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;");
    }

    private void applyFilter() {
        String text = filter.getText().strip().toLowerCase(Locale.ROOT);
        sorter.setRowFilter(new RowFilter<>() {
            @Override
            public boolean include(Entry<? extends Model, ? extends Integer> row) {
                Difference d = rows.get(row.getIdentifier());
                return shown.contains(d.status()) && d.path().toLowerCase(Locale.ROOT).contains(text);
            }
        });
        status.setText(rows.isEmpty()
                ? String.format("No differences; %,d identical files", comparison.identical())
                : String.format("%,d of %,d differences shown; %,d identical files. Timestamps are ignored.",
                table.getRowCount(), rows.size(), comparison.identical()));
    }

    private Difference selected() {
        int row = table.getSelectedRow();
        return row < 0 ? null : rows.get(table.convertRowIndexToModel(row));
    }

    private void open() {
        Difference d = selected();
        if (d == null) {
            return;
        }
        if (d.left() != null && d.right() != null && d.left().isFile() && d.right().isFile()) {
            main.diff(comparison.left, d.left(), comparison.right, d.right());
        } else if (d.right() == null && d.left().isFile()) {
            main.view(comparison.left, d.left(), ViewerPanel.Mode.AUTO);
        } else if (d.left() == null && d.right().isFile()) {
            main.view(comparison.right, d.right(), ViewerPanel.Mode.AUTO);
        } else {
            reveal();
        }
    }

    private void reveal() {
        Difference d = selected();
        if (d != null && !main.reveal(comparison, d)) {
            status.setText("The panels now show something else; compare again to use this");
        }
    }

    private final class Model extends AbstractTableModel {
        @Override
        public int getRowCount() {
            return rows.size();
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
            return column == 2 || column == 3 ? Long.class : String.class;
        }

        @Override
        public Object getValueAt(int row, int column) {
            Difference d = rows.get(row);
            return switch (column) {
                case 0 -> d.status().toString();
                case 1 -> d.path();
                case 2 -> size(d.left());
                case 3 -> size(d.right());
                default -> d.detail();
            };
        }

        private Long size(Entry e) {
            return e == null || !e.isFile() ? null : e.size();
        }
    }

    private final class Renderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable t, Object value, boolean selected, boolean focus,
                                                       int row, int column) {
            Object text = value instanceof Long n ? String.format("%,d", n) : value;
            super.getTableCellRendererComponent(t, text, selected, false, row, column);
            setHorizontalAlignment(column == 2 || column == 3 ? SwingConstants.RIGHT : SwingConstants.LEFT);
            if (!selected) {
                setForeground(column == 0 ? Ui.color(rows.get(t.convertRowIndexToModel(row)).status())
                        : t.getForeground());
            }
            return this;
        }
    }
}
