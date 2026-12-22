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
import dockerbrowser.registry.Images;
import dockerbrowser.vfs.ContainerEngine;
import dockerbrowser.vfs.Entry;
import dockerbrowser.vfs.FileSource;
import dockerbrowser.vfs.ImageSource;
import dockerbrowser.vfs.LocalSource;

import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.JToolBar;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableColumn;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Insets;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.Predicate;

/** One side of the file manager. */
public final class FilePanel extends JPanel {

    static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());
    private static final long TYPE_AHEAD_MILLIS = 1000;

    enum Column {
        NAME("Name", 220), SIZE("Size", 85), MODIFIED("Modified", 125), MODE("Mode", 105),
        OWNER("Owner", 80), LAYER("Layer", 50);

        final String title;
        final int width;

        Column(String title, int width) {
            this.title = title;
            this.width = width;
        }

        @Override
        public String toString() {
            return title;
        }
    }

    private final MainPanel main;
    private final Model model = new Model();
    private final JTable table = new JTable(model);
    private final JLabel title = new JLabel();
    private final JTextField pathField = new JTextField();
    private final JLabel status = new JLabel(" ");
    private final JProgressBar progress = new JProgressBar();
    private final JPanel busy = new JPanel(new BorderLayout(8, 0));
    private final JToolBar info = new JToolBar();
    private final JComboBox<String> layers = new JComboBox<>();
    private boolean fillingLayers;

    private FileSource source = new LocalSource();
    private String dir = "/";
    /** False from opening a source until its first directory is shown. */
    private boolean listed;
    private Predicate<String> nameFilter;
    /** Null when nothing is compared. */
    private Function<String, Comparison.Status> marker;
    private Column sortColumn;
    private boolean ascending;
    private Ui.Task loading;
    private Ui.Task listing;
    private String typed = "";
    private long typedAt;

    FilePanel(MainPanel main) {
        super(new BorderLayout());
        this.main = main;
        nameFilter = main.settings().nameFilter();
        sortColumn = main.settings().sortColumn();
        ascending = main.settings().ascending();

        JToolBar bar = new JToolBar();
        bar.setFloatable(false);
        bar.add(Ui.action("Local", this::openLocal)).setToolTipText("Browse the local filesystem");
        for (ContainerEngine e : ContainerEngine.values()) {
            bar.add(Ui.action(e.title(), () -> chooseImage(e))).setToolTipText("Open a " + e.title() + " image");
        }
        bar.add(Ui.action("Registry", this::chooseFromRegistry))
                .setToolTipText("Search Docker Hub, Quay or your own registry");
        info.setFloatable(false);
        info.add(Ui.action("Image info", () -> main.showInfo(this)));
        JPanel name = rowFitting(info);
        name.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 4));
        name.add(title);
        name.add(info, BorderLayout.LINE_END);
        title.addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                fitTitle();
            }
        });

        JButton up = new JButton(Ui.action("↑", this::goUp));
        up.setToolTipText("Parent directory (Backspace)");
        up.setFocusable(false);
        pathField.addActionListener(e -> {
            navigate(pathField.getText().strip(), null, true);
            focusTable();
        });
        JPanel path = rowFitting(layers);
        path.setBorder(BorderFactory.createEmptyBorder(2, 4, 4, 4));
        path.add(up, BorderLayout.LINE_START);
        path.add(pathField);
        path.add(layers, BorderLayout.LINE_END);
        layers.setPrototypeDisplayValue("Layer 10: 100.0 MiB");
        layers.setFocusable(false);
        layers.setToolTipText("Show only what comes from one layer. "
                + "Files that a later layer replaced or removed are not included.");
        layers.addActionListener(e -> {
            if (!fillingLayers) {
                applyFilter();
                focusTable();
            }
        });
        JPanel top = new JPanel(new BorderLayout());
        top.add(bar, BorderLayout.PAGE_START);
        top.add(name);
        top.add(path, BorderLayout.PAGE_END);

        progress.setIndeterminate(true);
        progress.setStringPainted(true);
        busy.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
        busy.add(progress);
        busy.add(new JButton(Ui.action("Cancel", this::cancelLoading)), BorderLayout.LINE_END);
        busy.setVisible(false);
        status.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
        JPanel bottom = new JPanel(new BorderLayout());
        bottom.add(status);
        bottom.add(busy, BorderLayout.PAGE_END);

        createTable();
        add(top, BorderLayout.PAGE_START);
        add(new JScrollPane(table));
        add(bottom, BorderLayout.PAGE_END);
        sourceChanged();
    }

    /** A row with room for a component even while that is hidden, to keep the two panels aligned. */
    private static JPanel rowFitting(JComponent c) {
        return new JPanel(new BorderLayout(4, 0)) {
            @Override
            public Dimension getPreferredSize() {
                Dimension d = super.getPreferredSize();
                Insets i = getInsets();
                d.height = Math.max(d.height, c.getPreferredSize().height + i.top + i.bottom);
                return d;
            }
        };
    }

    private void createTable() {
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setShowGrid(false);
        table.getTableHeader().setReorderingAllowed(false);
        table.setDefaultRenderer(Object.class, new Renderer());
        table.putClientProperty("JTable.autoStartsEdit", false);
        // Tab switches panels; F8 must reach the menu instead of moving focus to the header
        table.setFocusTraversalKeysEnabled(false);
        table.getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke("F8"), "none");
        Ui.bind(table, WHEN_FOCUSED, "TAB", main::switchPanel);
        Ui.bind(table, WHEN_FOCUSED, "ENTER", this::openSelected);
        Ui.bind(table, WHEN_FOCUSED, "BACK_SPACE", this::goUp);
        Ui.bind(table, WHEN_FOCUSED, "HOME", () -> select(0));
        Ui.bind(table, WHEN_FOCUSED, "END", () -> select(table.getRowCount() - 1));
        table.getSelectionModel().addListSelectionListener(e -> updateStatus());
        Ui.bind(table, WHEN_FOCUSED, "shift F10", this::popupAtSelection);
        Ui.bind(table, WHEN_FOCUSED, "CONTEXT_MENU", this::popupAtSelection);
        table.setFillsViewportHeight(true); // Also react to clicks below the last row
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                popup(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                popup(e);
            }

            private void popup(MouseEvent e) {
                if (e.isPopupTrigger()) {
                    focusTable();
                    main.activated(FilePanel.this);
                    int row = table.rowAtPoint(e.getPoint());
                    if (row < 0) {
                        table.clearSelection();
                    } else {
                        table.setRowSelectionInterval(row, row);
                    }
                    main.popup(FilePanel.this).show(table, e.getX(), e.getY());
                }
            }

            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e)
                        && table.rowAtPoint(e.getPoint()) >= 0) {
                    openSelected();
                }
            }
        });
        table.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) {
                main.activated(FilePanel.this);
            }
        });
        table.addKeyListener(new KeyAdapter() {
            @Override
            public void keyTyped(KeyEvent e) {
                if (e.getKeyChar() > ' ' && e.getKeyChar() != KeyEvent.VK_DELETE
                        && !e.isControlDown() && !e.isAltDown() && !e.isMetaDown()) {
                    typeAhead(e.getKeyChar());
                }
            }
        });
        table.getTableHeader().addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                int i = table.columnAtPoint(e.getPoint());
                if (i >= 0) {
                    Column c = model.columns.get(i);
                    ascending = c != sortColumn || !ascending;
                    sortColumn = c;
                    Entry selected = selected();
                    model.sort();
                    selectName(selected == null ? null : selected.name());
                }
            }
        });
    }

    private void popupAtSelection() {
        java.awt.Rectangle r = table.getCellRect(Math.max(0, table.getSelectedRow()), 0, true);
        main.popup(this).show(table, r.x + Ui.scale(24), r.y + r.height);
    }

    // ---- State used by MainPanel ----

    FileSource source() {
        return source;
    }

    String dir() {
        return dir;
    }

    /** The selected entry, or null if there is none or it is "..". */
    Entry selected() {
        int row = table.getSelectedRow();
        return row < 0 ? null : model.at(row);
    }

    public void focusTable() {
        table.requestFocusInWindow();
    }

    /** Also needed after a theme change, for the title's font and colour. */
    void setActive(boolean active) {
        title.setFont(new JLabel().getFont().deriveFont(Font.BOLD));
        title.setForeground(active
                ? Ui.readable(Ui.accent(), table.getForeground(), UIManager.getColor("Panel.background")) : Ui.muted());
        fitTitle();
    }

    /** Shortens the title in the middle, to keep an image's tag. JLabel miscalculates this for bold text. */
    private void fitTitle() {
        title.setText(shorten(source.label(), title.getFontMetrics(title.getFont()), title.getWidth()));
    }

    static String shorten(String s, FontMetrics fm, int width) {
        if (width <= 0 || fm.stringWidth(s) <= width) {
            return s;
        }
        for (int keep = s.length() - 1; keep > 1; keep--) {
            String t = s.substring(0, keep / 2) + "…" + s.substring(s.length() - (keep - keep / 2));
            if (fm.stringWidth(t) <= width) {
                return t;
            }
        }
        return "…";
    }

    void setMarker(Function<String, Comparison.Status> marker) {
        this.marker = marker;
        table.repaint();
    }

    /** Path of the selected entry; the current directory if nothing or ".." is selected. */
    String selectedPath() {
        Entry e = selected();
        return e == null ? dir : e.path();
    }

    void settingsChanged(Settings old) {
        Settings s = main.settings();
        nameFilter = s.nameFilter();
        if (s.sortColumn() != old.sortColumn() || s.ascending() != old.ascending()) {
            sortColumn = s.sortColumn();
            ascending = s.ascending();
        }
        if (s.zoom() != old.zoom()) {
            setColumnWidths();
        }
        applyFilter();
    }

    /** Shows only what comes from a 1-based layer, or everything for 0. */
    void setLayer(int layer) {
        layers.setSelectedIndex(layer);
    }

    private boolean isShown(Entry e) {
        int layer = layers.getSelectedIndex();
        return nameFilter.test(e.name())
                && (layer <= 0 || !(source instanceof ImageSource image) || image.isFromLayer(e, layer));
    }

    private void applyFilter() {
        Entry e = selected();
        model.filter(null);
        selectName(e == null ? null : e.name());
        updateStatus();
    }

    void refresh() {
        Entry e = selected();
        navigate(dir, e == null ? null : e.name(), false);
    }

    // ---- Choosing what to browse ----

    /** Opens a directory path or an image location as understood by {@link Images}. */
    public void openLocation(String location) {
        if (Images.isImage(location)) {
            openImage(location, () -> navigate("/", null, false));
            return;
        }
        navigate(java.nio.file.Path.of(location).toAbsolutePath().toString(), null, false);
    }

    private void openLocal() {
        if (source.isImage()) {
            cancelLoading();
            setSource(new LocalSource(), () -> navigate(System.getProperty("user.home"), null, false));
        }
        focusTable();
    }

    private void chooseImage(ContainerEngine engine) {
        ImageChooser.show(this, engine, ref -> openLocation(engine.command() + ":" + ref));
        focusTable();
    }

    private void chooseFromRegistry() {
        RegistryChooser.show(this, ref -> openLocation(Images.REGISTRY + ref));
        focusTable();
    }

    private void openImage(String location, Runnable then) {
        cancelLoading();
        progress.setString("Reading " + location + "…");
        busy.setVisible(true);
        loading = Ui.run(() -> Images.open(location, bytes -> SwingUtilities.invokeLater(() ->
                progress.setString("Reading " + location + ": " + Ui.humanSize(bytes)))), image -> {
            loading = null;
            busy.setVisible(false);
            setSource(image, then);
        }, e -> {
            loading = null;
            busy.setVisible(false);
            Ui.error(this, "Could not open " + location, e);
        }, FileSource::release);
    }

    void openBookmark(Bookmarks.Bookmark b) {
        Runnable go = () -> {
            if (b.directory()) {
                navigate(b.path(), null, false);
            } else {
                reveal(b.path());
            }
        };
        if (Bookmarks.sourceOf(source).equals(b.source())) {
            go.run();
            return;
        }
        if (b.source().equals(Bookmarks.LOCAL)) {
            cancelLoading();
            setSource(new LocalSource(), go);
            return;
        }
        FileSource other = main.other(this).source();
        if (Bookmarks.sourceOf(other).equals(b.source())) {
            // Already unpacked for the other panel, so share it
            cancelLoading();
            other.retain();
            setSource(other, go);
            return;
        }
        openImage(b.source(), go);
    }

    private void cancelLoading() {
        if (loading != null) {
            loading.cancel();
            loading = null;
            busy.setVisible(false);
        }
    }

    /** @param then must open a directory in the new source */
    void setSource(FileSource newSource, Runnable then) {
        if (listing != null) {
            listing.cancel();
        }
        source.release();
        source = newSource;
        dir = "/";
        listed = false;
        model.set(List.of(), true, null);
        sourceChanged();
        then.run();
    }

    private void sourceChanged() {
        fitTitle();
        title.setToolTipText(source.label());
        info.setVisible(source.isImage());
        layers.setVisible(source.isImage());
        fillingLayers = true;
        layers.removeAllItems();
        layers.addItem("All layers");
        if (source instanceof ImageSource image) {
            for (ImageSource.LayerInfo l : image.layers()) {
                String command = l.shortCommand();
                layers.addItem("Layer " + l.number() + ": " + Ui.humanSize(l.size()) + "  "
                        + (command.length() > 80 ? command.substring(0, 80) + "…" : command));
            }
        }
        fillingLayers = false;
        model.setLayers(source.isImage());
        setColumnWidths();
        main.sourceChanged();
    }

    private void setColumnWidths() {
        for (int i = 0; i < model.columns.size(); i++) {
            TableColumn c = table.getColumnModel().getColumn(i);
            c.setPreferredWidth(Ui.scale(model.columns.get(i).width));
        }
    }

    // ---- Navigation ----

    /**
     * @param select name to select afterwards, or null for the first row
     * @param sync   whether the other panel may follow
     */
    void navigate(String path, String select, boolean sync) {
        if (listing != null) {
            listing.cancel();
        }
        FileSource from = source;
        listing = Ui.run(() -> {
            String real = from.resolve(path).path();
            return new Listing(real, from.list(real));
        }, l -> {
            show(l, select);
            if (sync) {
                main.navigated(this, path);
            }
        }, e -> {
            navigationFailed(Ui.message(e));
        });
    }

    private record Listing(String dir, List<Entry> entries) {
    }

    private void show(Listing l, String select) {
        listed = true;
        dir = l.dir;
        pathField.setText(dir);
        model.set(l.entries, dir.equals("/"), select);
        selectName(select);
        updateStatus();
    }

    private void navigationFailed(String message) {
        pathField.setText(dir);
        status.setText(message);
        main.message(message);
        if (!listed && !dir.isEmpty()) {
            listed = true; // Only one attempt
            navigate("/", null, false);
        }
    }

    /** Selects a file or directory in its parent directory, or stays put if it does not exist. */
    void reveal(String path) {
        if (path.equals("/")) {
            navigate(path, null, false);
            return;
        }
        if (listing != null) {
            listing.cancel();
        }
        FileSource from = source;
        String name = path.substring(path.lastIndexOf('/') + 1);
        listing = Ui.run(() -> {
            String real;
            try {
                real = from.resolve(Entry.parentOf(path)).path();
            } catch (IOException e) {
                throw new IOException("Not found in " + from.label() + ": " + path, e);
            }
            List<Entry> entries = from.list(real);
            if (entries.stream().noneMatch(e -> e.name().equals(name))) {
                throw new IOException("Not found in " + from.label() + ": " + path);
            }
            return new Listing(real, entries);
        }, l -> {
            show(l, name);
            main.message(" ");
        }, e -> navigationFailed(Ui.message(e)));
    }

    private void goUp() {
        if (!dir.equals("/")) {
            navigate(Entry.parentOf(dir), dir.substring(dir.lastIndexOf('/') + 1), true);
        }
    }

    private void openSelected() {
        Entry e = selected();
        if (e == null) {
            goUp();
        } else if (e.isDirectory()) {
            navigate(e.path(), null, true);
        } else if (e.isSymlink()) {
            FileSource from = source;
            Ui.run(() -> from.resolve(e.path()), target -> {
                if (target.isDirectory()) {
                    navigate(e.path(), null, true);
                } else {
                    main.view(from, e, ViewerPanel.Mode.AUTO);
                }
            }, x -> status.setText("Broken link: " + e.linkTarget()));
        } else {
            main.view(source, e, ViewerPanel.Mode.AUTO);
        }
    }

    private void typeAhead(char c) {
        long now = System.currentTimeMillis();
        typed = (now - typedAt < TYPE_AHEAD_MILLIS ? typed : "") + Character.toLowerCase(c);
        typedAt = now;
        for (int i = 0; i < model.getRowCount(); i++) {
            Entry e = model.at(i);
            if (e != null && e.name().toLowerCase(Locale.ROOT).startsWith(typed)) {
                select(i);
                return;
            }
        }
    }

    private void selectName(String name) {
        for (int i = 0; name != null && i < model.getRowCount(); i++) {
            Entry e = model.at(i);
            if (e != null && e.name().equals(name)) {
                select(i);
                return;
            }
        }
        select(0);
    }

    private void select(int row) {
        if (row >= 0 && row < table.getRowCount()) {
            table.setRowSelectionInterval(row, row);
            table.scrollRectToVisible(table.getCellRect(row, 0, true));
        }
    }

    private void updateStatus() {
        Entry e = selected();
        if (e == null) {
            long files = model.entries.stream().filter(x -> !x.isDirectory()).count();
            long size = model.entries.stream().filter(Entry::isFile).mapToLong(Entry::size).sum();
            status.setText(String.format("%,d directories, %,d files, %s",
                    model.entries.size() - files, files, Ui.humanSize(size))
                    + (model.hidden() == 0 ? "" : String.format(" (%,d hidden)", model.hidden())));
            return;
        }
        String text = e.name();
        if (e.isSymlink()) {
            text += " → " + e.linkTarget();
        } else if (e.isFile()) {
            text += String.format("   %,d bytes", e.size());
        }
        if (source instanceof ImageSource image && e.layer() > 0) {
            text += "   layer " + e.layer() + "/" + image.layerCount() + ": " + image.layerCommand(e.layer());
        }
        status.setText(text);
        status.setToolTipText(text);
    }

    // ---- Table ----

    private final class Model extends AbstractTableModel {
        private List<Column> columns = List.of(Column.values());
        private List<Entry> all = List.of();
        private List<Entry> entries = new ArrayList<>();
        private boolean root = true;

        void setLayers(boolean layers) {
            columns = layers ? List.of(Column.values())
                    : List.of(Column.NAME, Column.SIZE, Column.MODIFIED, Column.MODE, Column.OWNER);
            if (!columns.contains(sortColumn)) {
                sortColumn = Column.NAME;
            }
            fireTableStructureChanged();
        }

        void set(List<Entry> list, boolean isRoot, String keep) {
            all = list;
            root = isRoot;
            filter(keep);
        }

        /** @param keep name that was asked for explicitly, shown even if filtered out; may be null */
        void filter(String keep) {
            entries = new ArrayList<>(all.stream()
                    .filter(e -> isShown(e) || e.name().equals(keep)).toList());
            sort();
        }

        int hidden() {
            return all.size() - entries.size();
        }

        void sort() {
            Comparator<Entry> byName = Comparator.comparing(Entry::name, String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(Entry::name);
            Comparator<Entry> c = switch (sortColumn) {
                case NAME -> byName;
                case SIZE -> Comparator.comparingLong(Entry::size);
                case MODIFIED -> Comparator.comparing(Entry::modified);
                case MODE -> Comparator.comparing(Entry::modeString);
                case OWNER -> Comparator.comparing(Entry::owner);
                case LAYER -> Comparator.comparingInt(Entry::layer);
            };
            entries.sort(Comparator.comparing((Entry e) -> main.settings().directoriesFirst() && !e.isDirectory())
                    .thenComparing(ascending ? c : c.reversed()).thenComparing(byName));
            fireTableDataChanged();
            table.getTableHeader().repaint();
        }

        /** Returns null for the ".." row. */
        Entry at(int row) {
            return root ? entries.get(row) : row == 0 ? null : entries.get(row - 1);
        }

        @Override
        public int getRowCount() {
            return entries.size() + (root ? 0 : 1);
        }

        @Override
        public int getColumnCount() {
            return columns.size();
        }

        @Override
        public String getColumnName(int i) {
            Column c = columns.get(i);
            return c.title + (c != sortColumn ? "" : ascending ? " ▲" : " ▼");
        }

        @Override
        public Object getValueAt(int row, int i) {
            Entry e = at(row);
            Column c = columns.get(i);
            if (e == null) {
                return c == Column.NAME ? ".." : "";
            }
            return switch (c) {
                case NAME -> (main.isBookmarked(source, e.path()) ? "★ " : "")
                        + (e.isSymlink() ? e.name() + " → " + e.linkTarget() : e.name());
                case SIZE -> e.isDirectory() ? "" : String.format("%,d", e.size());
                case MODIFIED -> e.modified().equals(Instant.EPOCH) ? "" : TIME.format(e.modified());
                case MODE -> e.modeString();
                case OWNER -> e.owner();
                case LAYER -> e.layer() == 0 ? "" : String.valueOf(e.layer());
            };
        }
    }

    private final class Renderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable t, Object value, boolean selected, boolean focus,
                                                       int row, int column) {
            super.getTableCellRendererComponent(t, value, selected, false, row, column);
            Entry e = model.at(row);
            Column c = model.columns.get(column);
            setHorizontalAlignment(c == Column.SIZE || c == Column.LAYER ? SwingConstants.RIGHT : SwingConstants.LEFT);
            setIcon(c != Column.NAME ? null : icon(e));
            boolean directory = e == null || e.isDirectory();
            setFont(c == Column.MODE ? Ui.mono()
                    : c == Column.NAME && directory ? t.getFont().deriveFont(Font.BOLD) : t.getFont());
            if (!selected) {
                setForeground(color(t, e, directory));
            }
            setToolTipText(c == Column.LAYER && e != null && source instanceof ImageSource image
                    ? image.layerCommand(e.layer()) : null);
            return this;
        }

        private Color color(JTable t, Entry e, boolean directory) {
            Color text = t.getForeground();
            if (marker != null) {
                // Only the comparison's colours, as theirs have a meaning that an accent could be mistaken for
                Color status = e == null ? null : Ui.color(marker.apply(e.path()));
                return status == null ? text : status;
            }
            if (directory) {
                return Ui.readable(Ui.accent(), text, t.getBackground());
            }
            return main.settings().accent() == Settings.Accent.DEFAULT ? text
                    : Ui.readable(Ui.mix(text, Ui.accent(), 0.2), text, t.getBackground());
        }

        private Icon icon(Entry e) {
            return UIManager.getIcon(e == null || e.isDirectory() ? "FileView.directoryIcon" : "FileView.fileIcon");
        }
    }
}
