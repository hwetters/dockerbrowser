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
import dockerbrowser.ui.Bookmarks.Bookmark;
import dockerbrowser.vfs.Content;
import dockerbrowser.vfs.Entry;
import dockerbrowser.vfs.FileSource;
import dockerbrowser.rebuild.Rebuild;
import dockerbrowser.vfs.ImageSource;
import dockerbrowser.vfs.ImageSource.OldVersion;

import javax.swing.Action;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.MenuEvent;
import javax.swing.event.MenuListener;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** The two panels and the actions that work on them. */
public final class MainPanel extends JPanel {

    private final Action view = key("View", "F3", () -> viewSelected(ViewerPanel.Mode.AUTO));
    private final Action viewHex = key("View as hex", "F4", () -> viewSelected(ViewerPanel.Mode.HEX));
    private final Action openWith = key("Open with…", "ctrl O", this::openSelectedWith);
    private final Action search = key("Find files…", "ctrl F", () -> search(active(), active().dir()));
    private final Action rebuild = Ui.action("Create Dockerfile…", this::rebuild);
    private final Action refresh = key("Refresh", "F5", () -> {
        left().refresh();
        right().refresh();
    });
    private final Action diffFiles = key("Compare selected files", "F7", this::diffSelected);
    private final Action compareImages = key("Compare images", "F8", () -> compare("/", "/"));
    private final Action compareDirs = key("Compare directories", "shift F8",
            () -> compare(left().dir(), right().dir()));
    private final Action findInOther = key("Find in other panel", "F6", this::findInOther);
    private final Action toggleBookmark = key("Add or remove bookmark", "ctrl D", this::toggleBookmark);
    private final Bookmarks bookmarks = new Bookmarks(Bookmarks.defaultFile());
    private final JCheckBoxMenuItem hiddenItem = new JCheckBoxMenuItem("Show hidden files");
    private final JCheckBoxMenuItem darkItem = new JCheckBoxMenuItem("Dark theme");
    private final JCheckBox sync = new JCheckBox("Sync browsing");
    private final JLabel status = new JLabel();
    private final JButton cancel = new JButton("Cancel");
    private final FilePanel left;
    private final FilePanel right;
    private Settings settings;
    private FilePanel active;
    private Comparison comparison;
    private Ui.Task comparing;

    /** Creates the panel with the saved settings, after installing their theme. */
    public static MainPanel create() {
        Settings s = Settings.load(Ui.PREFS);
        Ui.installTheme(s);
        return new MainPanel(s);
    }

    MainPanel(Settings settings) {
        super(new BorderLayout());
        this.settings = settings;
        sync.setSelected(settings.sync());
        hiddenItem.setSelected(settings.showHidden());
        darkItem.setSelected(settings.dark());
        darkItem.setEnabled(!settings.look().followsDesktop());
        left = new FilePanel(this);
        right = new FilePanel(this);
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, right);
        split.setResizeWeight(0.5);
        for (FilePanel p : new FilePanel[]{left, right}) {
            p.setPreferredSize(new Dimension(Ui.scale(500), Ui.scale(500)));
            p.setMinimumSize(new Dimension(Ui.scale(100), 0));
        }
        // The split pane would otherwise use these for focus and keyboard resizing
        for (String k : new String[]{"F6", "F8"}) {
            split.getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(k), "none");
        }

        JPanel buttons = new JPanel(new GridLayout(1, 0, 4, 0));
        for (Action a : new Action[]{view, viewHex, refresh, diffFiles, compareImages, compareDirs}) {
            KeyStroke k = (KeyStroke) a.getValue(Action.ACCELERATOR_KEY);
            JButton b = new JButton(a);
            b.setText((k.getModifiers() != 0 ? "⇧" : "") + java.awt.event.KeyEvent.getKeyText(k.getKeyCode())
                    + "  " + a.getValue(Action.NAME));
            b.setFocusable(false);
            buttons.add(b);
        }
        sync.setToolTipText("Open the same directory in the other panel");
        sync.setFocusable(false);
        cancel.setVisible(false);
        cancel.setFocusable(false);
        cancel.addActionListener(e -> endComparing("Comparison cancelled"));
        JPanel line = new JPanel(new BorderLayout(8, 0));
        line.add(status);
        line.add(cancel, BorderLayout.LINE_END);
        JPanel bottom = new JPanel(new BorderLayout(8, 4));
        bottom.setBorder(BorderFactory.createEmptyBorder(4, 6, 6, 6));
        bottom.add(sync, BorderLayout.LINE_START);
        bottom.add(line);
        bottom.add(buttons, BorderLayout.PAGE_END);
        add(split);
        add(bottom, BorderLayout.PAGE_END);
        activated(left);
        sourceChanged();
    }

    /** Opens the given locations, or else those from the settings. */
    public void start(String[] args) {
        left.openLocation(args.length > 0 ? args[0] : startLocation(settings.leftStart()));
        right.openLocation(args.length > 1 ? args[1] : startLocation(settings.rightStart()));
        left.focusTable();
    }

    private static String startLocation(String s) {
        String home = System.getProperty("user.home");
        return s.isEmpty() || s.equals("~") ? home : s.startsWith("~/") ? home + s.substring(1) : s;
    }

    private static Action key(String name, String key, Runnable r) {
        Action a = Ui.action(name, r);
        a.putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(key));
        return a;
    }

    public JMenuBar createMenuBar() {
        JMenu file = new JMenu("File");
        file.add(view);
        file.add(viewHex);
        file.add(openWith);
        file.add(search);
        file.addSeparator();
        file.add(rebuild);
        file.addSeparator();
        file.add(Ui.action("Settings…", () -> SettingsPanel.show(this, settings, this::change)))
                .setAccelerator(KeyStroke.getKeyStroke("ctrl COMMA"));
        file.addSeparator();
        file.add(Ui.action("Quit", () -> System.exit(0)))
                .setAccelerator(KeyStroke.getKeyStroke("ctrl Q"));
        JMenu compare = new JMenu("Compare");
        compare.add(compareImages);
        compare.add(compareDirs);
        compare.add(diffFiles);
        compare.addSeparator();
        compare.add(Ui.action("Clear comparison colours", this::clearComparison));
        JMenu viewMenu = new JMenu("View");
        viewMenu.add(refresh);
        viewMenu.add(findInOther);
        viewMenu.addSeparator();
        hiddenItem.setAccelerator(KeyStroke.getKeyStroke("ctrl H"));
        hiddenItem.addActionListener(e -> change(settings.withShowHidden(hiddenItem.isSelected())));
        viewMenu.add(hiddenItem);
        darkItem.addActionListener(e -> change(settings.withDark(darkItem.isSelected())));
        viewMenu.add(darkItem);
        JMenuBar bar = new JMenuBar();
        bar.add(file);
        bar.add(viewMenu);
        bar.add(compare);
        bar.add(createBookmarksMenu());
        JMenu help = new JMenu("Help");
        help.add(Ui.action("About Docker Browser", this::about));
        bar.add(help);
        return bar;
    }

    private void about() {
        String version = MainPanel.class.getPackage().getImplementationVersion(); // Only known in the jar
        String text = "<html><h2>Docker Browser " + (version == null ? "" : version) + "</h2>"
                + "Browses and compares local files and Docker and Podman images.<br>"
                + "It never changes any of them itself.<br><br>"
                + "Copyright © 2026 Henrik Wetterström<br><br>"
                + "This program is free software: you can redistribute it and/or modify it<br>"
                + "under the terms of the GNU General Public License, version 3 or later.<br>"
                + "It comes with ABSOLUTELY NO WARRANTY; see the license for details.<br><br>"
                + "Java " + System.getProperty("java.version") + ", " + System.getProperty("java.vendor") + "<br>"
                + System.getProperty("os.name") + " " + System.getProperty("os.version") + ", "
                + System.getProperty("os.arch") + "</html>";
        String[] buttons = {"License", "Close"};
        if (JOptionPane.showOptionDialog(this, text, "About Docker Browser", JOptionPane.DEFAULT_OPTION,
                JOptionPane.INFORMATION_MESSAGE, null, buttons, buttons[1]) == 0) {
            showLicense();
        }
    }

    private void showLicense() {
        try (InputStream in = MainPanel.class.getResourceAsStream("/dockerbrowser/LICENSE")) {
            if (in == null) {
                throw new IOException("The license is missing; see https://www.gnu.org/licenses/");
            }
            TextArea text = new TextArea(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            Ui.window(this, "GNU General Public License", new JScrollPane(text), () -> { });
        } catch (IOException e) {
            Ui.error(this, "License", e);
        }
    }


    /** Saves and applies settings. What was changed in the window itself stays, unless its default changes. */
    void change(Settings s) {
        Settings old = settings;
        settings = s;
        s.save(Ui.PREFS);
        hiddenItem.setSelected(s.showHidden());
        darkItem.setSelected(s.dark());
        darkItem.setEnabled(!s.look().followsDesktop());
        if (s.sync() != old.sync()) {
            sync.setSelected(s.sync());
        }
        if (!s.sameTheme(old)) {
            Ui.installTheme(s);
            activated(active);
        }
        left.settingsChanged(old);
        right.settingsChanged(old);
    }

    private JMenu createBookmarksMenu() {
        JMenu menu = new JMenu("Bookmarks");
        menu.add(toggleBookmark); // Here from the start, so that its key works before the menu is opened
        menu.addMenuListener(new MenuListener() {
            @Override
            public void menuSelected(MenuEvent e) {
                while (menu.getItemCount() > 1) {
                    menu.remove(1);
                }
                if (bookmarks.all().isEmpty()) {
                    return;
                }
                JMenu remove = new JMenu("Remove");
                menu.add(remove);
                menu.addSeparator();
                for (Bookmark b : bookmarks.all()) {
                    menu.add(Ui.action(b.toString(), () -> {
                        active.openBookmark(b);
                        active.focusTable();
                    }));
                    remove.add(Ui.action(b.toString(), () -> changeBookmark(b, false)));
                }
            }

            @Override
            public void menuDeselected(MenuEvent e) {
            }

            @Override
            public void menuCanceled(MenuEvent e) {
            }
        });
        return menu;
    }

    /** Context menu for a panel's selected entry, or for its current directory. */
    JPopupMenu popup(FilePanel panel) {
        Entry e = panel.selected();
        boolean viewable = e != null && (e.isFile() || e.isSymlink());
        Action text = Ui.action("View as text", () -> viewSelected(ViewerPanel.Mode.TEXT));
        Action hex = Ui.action("View as hex", () -> viewSelected(ViewerPanel.Mode.HEX));
        Action with = Ui.action("Open with…", this::openSelectedWith);
        with.setEnabled(viewable);
        text.setEnabled(viewable);
        hex.setEnabled(viewable);
        JPopupMenu menu = new JPopupMenu();
        menu.add(text);
        menu.add(hex);
        menu.add(with);
        menu.addSeparator();
        boolean below = e != null && e.isDirectory();
        menu.add(Ui.action(below ? "Find files in " + e.name() + "…" : "Find files here…",
                () -> search(panel, below ? e.path() : panel.dir())));
        menu.add(Ui.action("Find in " + (panel == left ? "right" : "left") + " panel", this::findInOther));
        if (panel.source() instanceof ImageSource image) {
            String path = panel.selectedPath();
            int count = image.oldVersions(path).size();
            Action old = Ui.action(e != null && !e.isDirectory() ? "Older versions (" + count + ")"
                    : "Replaced and deleted files here (" + count + ")", () -> showOldVersions(image, path));
            old.setEnabled(count > 0);
            menu.add(old);
        }
        menu.addSeparator();
        menu.add(Ui.action(isBookmarked(panel.source(), panel.selectedPath()) ? "Remove bookmark"
                : e == null ? "Bookmark this directory" : "Add bookmark", this::toggleBookmark));
        return menu;
    }

    public FilePanel left() {
        return left;
    }

    public FilePanel right() {
        return right;
    }

    // ---- Called by the panels ----

    Settings settings() {
        return settings;
    }

    void activated(FilePanel panel) {
        active = panel;
        left.setActive(panel == left);
        right.setActive(panel == right);
    }

    private FilePanel active() {
        return active;
    }

    void switchPanel() {
        other(active).focusTable();
    }

    FilePanel other(FilePanel panel) {
        return panel == left ? right : left;
    }

    void message(String text) {
        status.setText(text);
    }

    boolean isBookmarked(FileSource source, String path) {
        return bookmarks.contains(Bookmarks.sourceOf(source), path);
    }

    private void toggleBookmark() {
        String path = active.selectedPath();
        Entry e = active.selected();
        changeBookmark(new Bookmark(Bookmarks.sourceOf(active.source()), path, e == null || e.isDirectory()),
                !isBookmarked(active.source(), path));
    }

    private void changeBookmark(Bookmark b, boolean add) {
        try {
            if (add) {
                bookmarks.add(b);
            } else {
                bookmarks.remove(b);
            }
            status.setText((add ? "Bookmarked " : "Removed bookmark ") + b);
            repaint();
        } catch (IOException e) {
            Ui.error(this, "Could not save bookmarks", e);
        }
    }

    /** Selects the same path in the other panel. After comparing directories, relative to those. */
    private void findInOther() {
        String path = active.selectedPath();
        if (comparison != null) {
            path = comparison.counterpart(active == left, path);
        }
        other(active).reveal(path);
    }

    void sourceChanged() {
        if (left == null || right == null) {
            return; // Still constructing
        }
        clearComparison();
        rebuild.setEnabled(left.source().isImage() || right.source().isImage());
        compareImages.setEnabled(left.source().isImage() && right.source().isImage());
    }

    void navigated(FilePanel panel, String path) {
        if (sync.isSelected()) {
            other(panel).navigate(path, null, false);
        }
    }

    String describe(FileSource source, String path) {
        return source.isImage() ? source.label() + "  " + path : path;
    }

    /** For the active panel's image, on top of the other one's; the other way round if that is how it was built. */
    private void rebuild() {
        ImageSource image = active.source() instanceof ImageSource i ? i : null;
        ImageSource other = other(active).source() instanceof ImageSource i && i != image ? i : null;
        if (image == null || other != null && Rebuild.isBuiltOn(other, image)) {
            ImageSource swap = image;
            image = other;
            other = swap;
        }
        if (image == null) {
            return;
        }
        image.retain(); // Until the window closes
        if (other != null) {
            other.retain();
        }
        RebuildPanel panel = new RebuildPanel(image, other);
        Ui.window(this, "Dockerfile for " + image.label(), panel, panel::close);
    }

    // ---- Searching ----

    private void search(FilePanel in, String dir) {
        FileSource source = in.source();
        source.retain(); // Until the window closes
        SearchPanel panel = new SearchPanel(this, in, dir);
        Ui.window(this, "Find files in " + source.label(), panel, panel::close);
        panel.focusName();
    }

    /** Selects a path in the preferred panel, or in the other if only that shows the source. */
    boolean show(FilePanel preferred, FileSource source, String path) {
        for (FilePanel p : new FilePanel[]{preferred, other(preferred)}) {
            if (Bookmarks.sourceOf(p.source()).equals(Bookmarks.sourceOf(source))) {
                p.reveal(path);
                SwingUtilities.getWindowAncestor(this).toFront();
                p.focusTable();
                return true;
            }
        }
        return false;
    }

    // ---- Viewing ----

    private void viewSelected(ViewerPanel.Mode mode) {
        Entry e = active.selected();
        if (e == null || e.isDirectory()) {
            status.setText("Select a file to view");
        } else {
            view(active.source(), e, mode);
        }
    }

    private void openSelectedWith() {
        Entry e = active.selected();
        if (e == null || e.isDirectory()) {
            status.setText("Select a file to open");
        } else {
            OpenWith.choose(this, active.source(), e, this::message);
        }
    }

    void view(FileSource source, Entry entry, ViewerPanel.Mode mode) {
        source.retain();
        view(describe(source, entry.path()), entry.name(), () -> {
            try {
                return source.open(entry);
            } finally {
                SwingUtilities.invokeLater(source::release);
            }
        }, mode);
    }

    private interface Opener {
        Content open() throws IOException;
    }

    private void view(String title, String name, Opener opener, ViewerPanel.Mode mode) {
        Ui.run(() -> {
            Content c = opener.open();
            try {
                return ViewerPanel.load(name, c);
            } catch (IOException | RuntimeException | Error e) {
                c.close();
                throw e;
            }
        }, loaded -> {
            ViewerPanel panel = new ViewerPanel(loaded, mode);
            Ui.window(this, title, panel, () -> close(loaded.content()));
            panel.focusContent();
        }, e -> Ui.error(this, title, e));
    }

    void showInfo(FilePanel panel) {
        if (panel.source() instanceof ImageSource image) {
            image.retain(); // For the old versions, while the window is open
            Ui.run(() -> ViewerPanel.load("config.json", configContent(image)), loaded -> Ui.window(this,
                    image.label() + "  image info",
                    new ImageInfoPanel(image, new ViewerPanel(loaded, ViewerPanel.Mode.TEXT),
                            new OldVersionsPanel(this, image, "/"), layer -> {
                        if (panel.source() == image) {
                            panel.setLayer(layer);
                            SwingUtilities.getWindowAncestor(this).toFront();
                        } else {
                            message("The panel no longer shows " + image.label());
                        }
                    }), image::release), e -> {
                image.release();
                Ui.error(this, image.label(), e);
            });
        }
    }

    private void showOldVersions(ImageSource image, String path) {
        image.retain();
        Ui.window(this, image.label() + "  replaced and deleted files: " + path,
                new OldVersionsPanel(this, image, path), image::release);
    }

    void viewOld(ImageSource image, OldVersion v, ViewerPanel.Mode mode) {
        image.retain();
        view(describeOld(image, v), v.entry().name(), () -> {
            try {
                return image.open(v);
            } finally {
                SwingUtilities.invokeLater(image::release);
            }
        }, mode);
    }

    void diffOld(ImageSource image, OldVersion v) {
        image.retain();
        diff(describeOld(image, v), () -> image.open(v),
                image.label() + "  " + v.entry().path() + "  (layer " + v.endedBy() + ")",
                () -> image.openReplacement(v), image::release);
    }

    private static String describeOld(ImageSource image, OldVersion v) {
        return image.label() + "  " + v.entry().path() + "  (layer " + v.entry().layer() + ")";
    }

    private static Content configContent(ImageSource image) {
        return Content.ofBytes(image.config().getBytes(StandardCharsets.UTF_8));
    }

    private static void close(Content c) {
        try {
            c.close();
        } catch (IOException ignored) {
            // Nothing was written, so nothing can be lost
        }
    }

    // ---- Comparing ----

    private void diffSelected() {
        Entry l = left.selected();
        Entry r = right.selected();
        if (l == null || r == null || l.isDirectory() || r.isDirectory()) {
            JOptionPane.showMessageDialog(this, "Select one file in each panel first.");
        } else {
            diff(left.source(), l, right.source(), r);
        }
    }

    void diff(FileSource ls, Entry l, FileSource rs, Entry r) {
        ls.retain();
        rs.retain();
        diff(describe(ls, l.path()), () -> ls.open(l), describe(rs, r.path()), () -> rs.open(r), () -> {
            ls.release();
            rs.release();
        });
    }

    void compareConfig(FileSource l, FileSource r) {
        if (l instanceof ImageSource a && r instanceof ImageSource b) {
            diff(a.label() + "  configuration", () -> configContent(a),
                    b.label() + "  configuration", () -> configContent(b), () -> { });
        }
    }

    private void diff(String leftTitle, Opener l, String rightTitle, Opener r, Runnable opened) {
        Ui.run(() -> {
            Content a = null;
            Content b = null;
            try {
                a = l.open();
                b = r.open();
                return DiffPanel.load(a, b);
            } catch (IOException | RuntimeException | Error e) {
                if (a != null) {
                    a.close();
                }
                if (b != null) {
                    b.close();
                }
                throw e;
            } finally {
                SwingUtilities.invokeLater(opened);
            }
        }, loaded -> {
            DiffPanel panel = new DiffPanel(leftTitle, rightTitle, loaded);
            Ui.window(this, "Difference: " + leftTitle + " ↔ " + rightTitle, panel, () -> {
                close(loaded.left());
                close(loaded.right());
            });
            // Scrolling needs the size the window has just been given
            SwingUtilities.invokeLater(panel::showFirst);
        }, e -> Ui.error(this, "Could not compare", e));
    }

    private void compare(String leftRoot, String rightRoot) {
        endComparing(" ");
        FileSource l = left.source();
        FileSource r = right.source();
        l.retain();
        r.retain();
        Runnable release = () -> {
            l.release();
            r.release();
        };
        cancel.setVisible(true);
        status.setText("Comparing…");
        long[] last = new long[1];
        comparing = Ui.run(() -> {
            try {
                return Comparison.run(l, leftRoot, r, rightRoot, dir -> {
                    long now = System.nanoTime();
                    if (now - last[0] > 100_000_000) {
                        last[0] = now;
                        SwingUtilities.invokeLater(() -> {
                            if (cancel.isVisible()) {
                                status.setText("Comparing " + dir);
                            }
                        });
                    }
                });
            } catch (IOException | RuntimeException | Error e) {
                SwingUtilities.invokeLater(release);
                throw e;
            }
        }, c -> {
            endComparing(String.format("%,d differences, %,d identical files",
                    c.differences().size(), c.identical()));
            comparison = c;
            left.setMarker(p -> c.statusOf(true, p));
            right.setMarker(p -> c.statusOf(false, p));
            Ui.window(this, "Comparison", new ComparisonPanel(this, c), release);
        }, e -> {
            endComparing(" ");
            Ui.error(this, "Could not compare", e);
        }, c -> release.run());
    }

    private void endComparing(String message) {
        if (comparing != null) {
            comparing.cancel();
            comparing = null;
        }
        cancel.setVisible(false);
        status.setText(message);
    }

    private void clearComparison() {
        endComparing(" ");
        comparison = null;
        left.setMarker(null);
        right.setMarker(null);
    }

    /** Selects a difference in both panels; returns false if they no longer show the compared trees. */
    boolean reveal(Comparison c, Comparison.Difference d) {
        if (c != comparison) {
            return false;
        }
        String path = "/" + d.path();
        String parent = Entry.parentOf(path);
        String name = path.substring(path.lastIndexOf('/') + 1);
        left.navigate(join(c.leftRoot, parent), name, false);
        right.navigate(join(c.rightRoot, parent), name, false);
        SwingUtilities.getWindowAncestor(this).toFront();
        return true;
    }

    private static String join(String root, String path) {
        return root.equals("/") ? path : root + (path.equals("/") ? "" : path);
    }
}
