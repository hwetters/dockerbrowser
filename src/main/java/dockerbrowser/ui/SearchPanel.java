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

import dockerbrowser.vfs.Entry;
import dockerbrowser.vfs.FileSearch;
import dockerbrowser.vfs.FileSource;

import javax.swing.Action;
import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.JToolBar;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.PatternSyntaxException;

/** Finds files by name in what a panel shows. */
final class SearchPanel extends JPanel {

    private static final String[] COLUMNS = {"Path", "Size", "Modified"};
    private static final int[] WIDTHS = {760, 100, 140};
    private static final int LIMIT = 50_000;
    private static final long UPDATE_NANOS = 100_000_000;

    private final MainPanel main;
    private final FilePanel panel;
    private final FileSource source;
    private final JTextField name = new JTextField(30);
    private final JTextField root = new JTextField(30);
    private final JRadioButton wildcards = new JRadioButton("Wildcards", true);
    private final JRadioButton regex = new JRadioButton("Regular expression");
    private final JCheckBox caseSensitive = new JCheckBox("Case sensitive");
    private final JCheckBox wholePath = new JCheckBox("Match the full path");
    private final JButton search = new JButton("Search");
    private final Model model = new Model();
    private final JTable table = new JTable(model);
    private final JLabel status = new JLabel(" ");
    private final Action show = Ui.action("Show in panel", this::reveal);
    private final Action view = Ui.action("View", () -> view(ViewerPanel.Mode.AUTO));
    private final Action hex = Ui.action("View as hex", () -> view(ViewerPanel.Mode.HEX));
    private final Action openWith = Ui.action("Open with…", this::openWith);
    private final List<Entry> found = new ArrayList<>();
    /** Null when not searching. */
    private Ui.Task task;
    /** Identifies the current search, as updates from a stopped one may still arrive. */
    private int run;

    /** @param dir where to search, unless changed by the user */
    SearchPanel(MainPanel main, FilePanel panel, String dir) {
        super(new BorderLayout());
        this.main = main;
        this.panel = panel;
        this.source = panel.source();
        root.setText(dir);
        name.setToolTipText("<html>Wildcards: * is any text and ? one character, as in *.conf; "
                + "without these, names containing the text are found.<br>"
                + "Regular expression: found anywhere in the name, unless limited with ^ and $.</html>");
        wholePath.setToolTipText("Compare with /etc/nginx/nginx.conf rather than nginx.conf");
        ButtonGroup kinds = new ButtonGroup();
        kinds.add(wildcards);
        kinds.add(regex);

        JPanel options = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
        for (Component c : new Component[]{wildcards, regex, caseSensitive, wholePath}) {
            options.add(c);
            options.add(javax.swing.Box.createHorizontalStrut(Ui.scale(12)));
        }
        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(8, 8, 4, 8));
        addRow(form, 0, "Name:", name);
        addRow(form, 1, "", options);
        addRow(form, 2, "Search in:", root);
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 2;
        c.gridy = 0;
        c.insets = new Insets(2, 8, 2, 0);
        form.add(search, c);
        search.addActionListener(e -> {
            if (task == null) {
                start();
            } else {
                stop("Stopped; " + count());
            }
        });
        name.addActionListener(e -> start());
        root.addActionListener(e -> start());

        JToolBar bar = new JToolBar();
        bar.setFloatable(false);
        bar.add(show).setToolTipText("Enter or double-click");
        bar.add(view).setToolTipText("F3");
        bar.add(hex).setToolTipText("F4");
        bar.add(openWith).setToolTipText("Ctrl+O");
        JPanel top = new JPanel(new BorderLayout());
        top.add(form);
        top.add(bar, BorderLayout.PAGE_END);

        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setShowGrid(false);
        table.setAutoCreateRowSorter(true);
        Renderer renderer = new Renderer();
        table.setDefaultRenderer(Object.class, renderer);
        table.setDefaultRenderer(Long.class, renderer);
        for (int i = 0; i < WIDTHS.length; i++) {
            table.getColumnModel().getColumn(i).setPreferredWidth(Ui.scale(WIDTHS[i]));
        }
        table.getSelectionModel().addListSelectionListener(e -> updateActions());
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e)) {
                    reveal();
                }
            }
        });
        Ui.bind(table, WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, "ENTER", this::reveal);
        Ui.bind(table, WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, "F3", () -> view(ViewerPanel.Mode.AUTO));
        Ui.bind(table, WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, "F4", () -> view(ViewerPanel.Mode.HEX));
        Ui.bind(this, WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, "ctrl O", this::openWith);
        Ui.bind(this, WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, "ctrl F", this::focusName);

        status.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
        add(top, BorderLayout.PAGE_START);
        add(new JScrollPane(table));
        add(status, BorderLayout.PAGE_END);
        updateActions();
    }

    private static void addRow(JPanel form, int row, String text, Component field) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridy = row;
        c.anchor = GridBagConstraints.LINE_START;
        c.insets = new Insets(2, 0, 2, 8);
        form.add(new JLabel(text), c);
        c.gridx = 1;
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(2, 0, 2, 0);
        form.add(field, c);
    }

    void focusName() {
        name.requestFocusInWindow();
        name.selectAll();
    }

    /** To be called when the window closes. */
    void close() {
        stop(" ");
        source.release();
    }

    // ---- Searching ----

    void start() {
        String pattern = regex.isSelected() ? name.getText() : name.getText().strip();
        if (pattern.isEmpty()) {
            status.setText("Enter a name to search for");
            focusName();
            return;
        }
        Predicate<String> matcher;
        try {
            matcher = FileSearch.matcher(pattern, regex.isSelected(), caseSensitive.isSelected());
        } catch (PatternSyntaxException e) {
            status.setText("Not a valid regular expression: " + e.getDescription()
                    + (e.getIndex() < 0 ? "" : " at position " + (e.getIndex() + 1)));
            name.requestFocusInWindow();
            return;
        }
        boolean path = wholePath.isSelected();
        String dir = root.getText().strip().isEmpty() ? "/" : root.getText().strip();
        stop("Searching…");
        found.clear();
        model.fireTableDataChanged();
        updateActions();
        search.setText("Stop");
        int id = run;
        source.retain();
        task = Ui.run(() -> {
            try {
                Updates updates = new Updates(id);
                FileSearch.Result r = FileSearch.run(source, dir, e -> matcher.test(path ? e.path() : e.name()),
                        LIMIT, updates::found, updates::searching);
                updates.send();
                return r;
            } finally {
                SwingUtilities.invokeLater(source::release);
            }
        }, r -> stop(count() + (r.limited() ? "; stopped there, as there are more" : "")
                + String.format(". Searched %,d files and directories", r.searched())
                + (r.unreadable() == 0 ? "" : String.format("; %,d directories could not be read", r.unreadable()))),
                e -> stop(Ui.message(e)));
    }

    private void stop(String message) {
        run++;
        if (task != null) {
            task.cancel();
            task = null;
        }
        search.setText("Search");
        status.setText(message);
    }

    private String count() {
        return String.format("%,d found", found.size());
    }

    /** Collects what the search finds, to update the window only a few times a second. */
    private final class Updates {
        private final int id;
        private List<Entry> batch = new ArrayList<>();
        private String dir = "";
        private long sent = System.nanoTime();

        Updates(int id) {
            this.id = id;
        }

        void found(Entry e) {
            batch.add(e);
            sendIfDue();
        }

        void searching(String dir) {
            this.dir = dir;
            sendIfDue();
        }

        private void sendIfDue() {
            if (System.nanoTime() - sent > UPDATE_NANOS) {
                send();
            }
        }

        void send() {
            List<Entry> entries = batch;
            String at = dir;
            batch = new ArrayList<>();
            sent = System.nanoTime();
            SwingUtilities.invokeLater(() -> {
                if (id == run) {
                    add(entries);
                    status.setText(count() + "; searching " + at);
                }
            });
        }
    }

    private void add(List<Entry> entries) {
        if (entries.isEmpty()) {
            return;
        }
        int first = found.size();
        found.addAll(entries);
        model.fireTableRowsInserted(first, found.size() - 1);
        if (first == 0) {
            table.setRowSelectionInterval(0, 0);
        }
    }

    // ---- Results ----

    private Entry selected() {
        int row = table.getSelectedRow();
        return row < 0 ? null : found.get(table.convertRowIndexToModel(row));
    }

    private void updateActions() {
        Entry e = selected();
        boolean viewable = e != null && (e.isFile() || e.isSymlink());
        show.setEnabled(e != null);
        view.setEnabled(viewable);
        hex.setEnabled(viewable);
        openWith.setEnabled(viewable);
    }

    private void view(ViewerPanel.Mode mode) {
        Entry e = selected();
        if (e != null && (e.isFile() || e.isSymlink())) {
            main.view(source, e, mode);
        }
    }

    private void openWith() {
        Entry e = selected();
        if (e != null && (e.isFile() || e.isSymlink())) {
            OpenWith.choose(this, source, e, status::setText);
        }
    }

    private void reveal() {
        Entry e = selected();
        if (e != null && !main.show(panel, source, e.path())) {
            status.setText("The panels no longer show " + source.label());
        }
    }

    private final class Model extends AbstractTableModel {
        @Override
        public int getRowCount() {
            return found.size();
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
            return column == 1 ? Long.class : String.class;
        }

        @Override
        public Object getValueAt(int row, int column) {
            Entry e = found.get(row);
            return switch (column) {
                case 0 -> e.path() + (e.isDirectory() ? "/" : e.isSymlink() ? " → " + e.linkTarget() : "");
                case 1 -> e.isFile() ? e.size() : null;
                default -> e.modified().equals(Instant.EPOCH) ? "" : FilePanel.TIME.format(e.modified());
            };
        }
    }

    private static final class Renderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable t, Object value, boolean selected, boolean focus,
                                                       int row, int column) {
            super.getTableCellRendererComponent(t, value instanceof Long n ? String.format("%,d", n) : value,
                    selected, false, row, column);
            setHorizontalAlignment(value instanceof Long ? SwingConstants.RIGHT : SwingConstants.LEFT);
            return this;
        }
    }
}
