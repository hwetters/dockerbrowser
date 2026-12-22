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

import dockerbrowser.vfs.ContainerEngine;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.RowFilter;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableRowSorter;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Lists the images of an engine and lets the user pick one. */
final class ImageChooser extends JPanel {

    private final DefaultTableModel model = new DefaultTableModel(
            new Object[]{"Repository", "Tag", "Image ID", "Size", "Created"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JTable table = new JTable(model);
    private final TableRowSorter<DefaultTableModel> sorter = new TableRowSorter<>(model);
    private final JTextField filter = new JTextField();
    private final JLabel status = new JLabel("Loading…");
    private final JButton open = new JButton("Open");
    private final Consumer<String> chosen;
    private List<ContainerEngine.Image> images = List.of();

    /** @param chosen receives the image reference, or null on cancel */
    ImageChooser(ContainerEngine engine, Consumer<String> chosen) {
        super(new BorderLayout(8, 8));
        this.chosen = chosen;
        setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowSorter(sorter);
        sorter.setSortable(3, false); // Preformatted by the engine, so not sortable as text
        sorter.setSortable(4, false);
        int[] widths = {330, 130, 110, 80, 120};
        for (int i = 0; i < widths.length; i++) {
            table.getColumnModel().getColumn(i).setPreferredWidth(Ui.scale(widths[i]));
        }
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e)) {
                    choose();
                }
            }
        });
        Ui.bind(table, WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, "ENTER", this::choose);
        Ui.bind(filter, WHEN_FOCUSED, "DOWN", table::requestFocusInWindow);
        filter.addActionListener(e -> choose());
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
        open.addActionListener(e -> choose());
        open.setEnabled(false);

        JPanel top = new JPanel(new BorderLayout(8, 0));
        top.add(new JLabel("Filter:"), BorderLayout.LINE_START);
        top.add(filter);
        JPanel buttons = new JPanel();
        buttons.setLayout(new BoxLayout(buttons, BoxLayout.LINE_AXIS));
        buttons.add(status);
        buttons.add(Box.createHorizontalGlue());
        buttons.add(open);
        buttons.add(Box.createHorizontalStrut(8));
        buttons.add(new JButton(Ui.action("Cancel", () -> chosen.accept(null))));
        add(top, BorderLayout.PAGE_START);
        add(new JScrollPane(table));
        add(buttons, BorderLayout.PAGE_END);

        Ui.run(engine::images, this::setImages, e -> {
            status.setText("Could not list images");
            Ui.error(this, engine.title(), e);
        });
    }

    static void show(Component parent, ContainerEngine engine, Consumer<String> chosen) {
        JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(parent), "Open " + engine.title() + " image",
                Dialog.ModalityType.APPLICATION_MODAL);
        String[] result = new String[1];
        dialog.setContentPane(new ImageChooser(engine, ref -> {
            result[0] = ref;
            dialog.dispose();
        }));
        Ui.bind(dialog.getRootPane(), WHEN_IN_FOCUSED_WINDOW, "ESCAPE", dialog::dispose);
        dialog.setSize(Ui.scale(820), Ui.scale(460));
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
        if (result[0] != null) {
            chosen.accept(result[0]);
        }
    }

    private void setImages(List<ContainerEngine.Image> list) {
        images = list;
        for (ContainerEngine.Image i : list) {
            model.addRow(new Object[]{i.repository(), i.tag(), i.shortId(), i.size(), i.created()});
        }
        status.setText(list.isEmpty() ? "No local images" : list.size() + " images");
        applyFilter();
    }

    private void applyFilter() {
        String text = filter.getText().strip();
        sorter.setRowFilter(text.isEmpty() ? null : RowFilter.regexFilter("(?i)" + Pattern.quote(text), 0, 1, 2));
        if (table.getSelectedRow() < 0 && table.getRowCount() > 0) {
            table.setRowSelectionInterval(0, 0);
        }
        open.setEnabled(table.getRowCount() > 0);
    }

    private void choose() {
        int row = table.getSelectedRow();
        if (row >= 0) {
            chosen.accept(images.get(table.convertRowIndexToModel(row)).reference());
        }
    }
}
