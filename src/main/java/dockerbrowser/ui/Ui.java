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

import com.formdev.flatlaf.FlatLaf;
import com.formdev.flatlaf.util.FontUtils;
import com.formdev.flatlaf.util.UIScale;
import dockerbrowser.compare.Comparison;
import dockerbrowser.compare.TextDiff;

import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JOptionPane;
import javax.swing.JTable;
import javax.swing.JToolBar;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.UIDefaults;
import javax.swing.UIManager;
import javax.swing.UnsupportedLookAndFeelException;
import javax.swing.WindowConstants;
import javax.swing.plaf.ColorUIResource;
import javax.swing.plaf.metal.MetalLookAndFeel;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Font;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.prefs.Preferences;

/** Shared UI helpers. */
public final class Ui {

    public static final Preferences PREFS = Preferences.userRoot().node("dockerbrowser");

    static final double MIN_CONTRAST = 4;

    private Ui() {
    }

    static void installTheme(Settings s) {
        Color accent = s.accent().color == null ? null : Color.decode(s.accent().color);
        UIManager.put("defaultFont", null); // Back to the look and feel's own, to scale from that
        try {
            switch (s.look()) {
                case METAL -> {
                    MetalLookAndFeel.setCurrentTheme(MetalThemes.create(s.dark(), accent, s.zoom()));
                    UIManager.setLookAndFeel(new MetalLookAndFeel());
                    complete(accent != null ? accent : MetalThemes.OCEAN_BLUE);
                    UIManager.getLookAndFeelDefaults().put("TableUI", MetalTableUI.class.getName());
                }
                case GNOME -> {
                    UIManager.setLookAndFeel(Settings.Look.GTK_CLASS);
                    complete(accent);
                }
                default -> installFlat(s);
            }
        } catch (ReflectiveOperationException | UnsupportedLookAndFeelException | RuntimeException | Error e) {
            System.err.println("Could not use the look and feel " + s.look() + ": " + e);
            installFlat(s);
        }
        FlatLaf.updateUI(); // Works for any look and feel
        for (Window w : Window.getWindows()) {
            restore(w);
        }
    }

    /** Switching away from FlatLaf turns on what it had turned off, which this application never wants. */
    private static void restore(Container c) {
        if (c instanceof JTable t) {
            t.setShowGrid(false);
        } else if (c instanceof JToolBar b) {
            b.setFloatable(false);
        }
        for (Component child : c.getComponents()) {
            if (child instanceof Container x) {
                restore(x);
            }
        }
    }

    private static void installFlat(Settings s) {
        FlatLaf.setGlobalExtraDefaults(s.accent().color == null ? null : Map.of("@accentColor", s.accent().color));
        FlatLaf.setup(s.look().createFlat(s.dark()));
        if (s.zoom() != 100) {
            // FlatLaf derives the size of everything else from this font
            Font f = UIManager.getFont("defaultFont");
            UIManager.put("defaultFont", FontUtils.getCompositeFont(f.getFamily(), f.getStyle(),
                    Math.max(1, Math.round(f.getSize() * s.zoom() / 100f))));
        }
    }

    /** Adds what only FlatLaf defines. */
    private static void complete(Color accent) {
        UIDefaults d = UIManager.getLookAndFeelDefaults();
        JTable table = new JTable();
        d.put("Component.accentColor",
                new ColorUIResource(accent != null ? accent : table.getSelectionBackground()));
        d.put("Table.rowHeight", Math.round(table.getFont().getSize() * 1.6f));
    }

    public static int scale(int px) {
        // FlatLaf's scale is only kept up to date for its own looks
        return UIManager.getLookAndFeel() instanceof FlatLaf ? UIScale.scale(px)
                : Math.round(px * UIManager.getFont("Table.font").getSize() / 12f);
    }

    static Font mono() {
        return new Font(Font.MONOSPACED, Font.PLAIN, new JTable().getFont().getSize());
    }

    private static Color pick(int light, int dark) {
        return new Color(luminance(UIManager.getColor("Table.background")) < 0.2 ? dark : light);
    }

    /** @param part how much of b, from 0 to 1 */
    static Color mix(Color a, Color b, double part) {
        return new Color((int) Math.round(a.getRed() + (b.getRed() - a.getRed()) * part),
                (int) Math.round(a.getGreen() + (b.getGreen() - a.getGreen()) * part),
                (int) Math.round(a.getBlue() + (b.getBlue() - a.getBlue()) * part));
    }

    /** Relative luminance as defined by WCAG. */
    private static double luminance(Color c) {
        double[] rgb = {c.getRed(), c.getGreen(), c.getBlue()};
        for (int i = 0; i < 3; i++) {
            double v = rgb[i] / 255;
            rgb[i] = v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * rgb[0] + 0.7152 * rgb[1] + 0.0722 * rgb[2];
    }

    static double contrast(Color a, Color b) {
        double x = luminance(a);
        double y = luminance(b);
        return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
    }

    /** The colour, moved towards the text colour as far as needed to be readable. */
    static Color readable(Color c, Color text, Color background) {
        for (int i = 0; i < 20; i++) {
            Color m = mix(c, text, i / 20.0);
            if (contrast(m, background) >= MIN_CONTRAST) {
                return m;
            }
        }
        return text;
    }

    static Color accent() {
        return UIManager.getColor("Component.accentColor");
    }

    /** For secondary text; the disabled colour of some looks is unreadable outside their own components. */
    static Color muted() {
        return mix(UIManager.getColor("Label.foreground"), UIManager.getColor("Panel.background"), 0.45);
    }

    /** Text colour for a comparison status, or null for the default. */
    static Color color(Comparison.Status status) {
        return status == null ? null : switch (status) {
            case ONLY_LEFT, ONLY_RIGHT -> pick(0x1A7F37, 0x57AB5A);
            case CHANGED -> pick(0xC4320A, 0xF47067);
            case METADATA -> pick(0x8250DF, 0xB083F0);
            case CONTAINS -> pick(0x9A6700, 0xDAAA3F);
            case ERROR -> pick(0x6E7781, 0x909DAB);
        };
    }

    /** Background for a diff line, or null for none. */
    static Color background(TextDiff.Kind kind, boolean filler) {
        if (filler) {
            return pick(0xE9EBEE, 0x35383B);
        }
        return switch (kind) {
            case EQUAL -> null;
            case ADDED -> pick(0xD2F4D9, 0x24452F);
            case REMOVED -> pick(0xFFDCD8, 0x58302F);
            case CHANGED -> pick(0xFFF0B8, 0x504521);
        };
    }

    static Color byteDifference() {
        return pick(0xFFC9A8, 0x7A3F22);
    }

    static Color found() {
        return pick(0xA8D1FF, 0x2F5D8C);
    }

    /** Work running in the background; cancelling suppresses its callbacks. */
    static final class Task {
        private volatile boolean cancelled;
        private Thread thread;

        void cancel() {
            cancelled = true;
            thread.interrupt();
        }
    }

    static <T> Task run(Callable<T> work, Consumer<T> done, Consumer<Exception> failed) {
        return run(work, done, failed, t -> { });
    }

    /**
     * Runs work off the event thread and reports back on it.
     *
     * @param discard receives a result that was completed after cancellation, to free it
     */
    static <T> Task run(Callable<T> work, Consumer<T> done, Consumer<Exception> failed, Consumer<T> discard) {
        Task task = new Task();
        task.thread = new Thread(() -> {
            try {
                T result = work.call();
                SwingUtilities.invokeLater(() -> (task.cancelled ? discard : done).accept(result));
            } catch (Exception | OutOfMemoryError | StackOverflowError | LinkageError e) {
                Exception ex = e instanceof Exception x ? x : new Exception(e.toString(), e);
                SwingUtilities.invokeLater(() -> {
                    if (!task.cancelled) {
                        failed.accept(ex);
                    }
                });
            }
        }, "worker");
        task.thread.setDaemon(true);
        task.thread.start();
        return task;
    }

    static String message(Throwable e) {
        return switch (e) {
            case java.nio.file.AccessDeniedException x -> "Permission denied: " + x.getFile();
            case java.nio.file.NoSuchFileException x -> "No such file or directory: " + x.getFile();
            case java.nio.file.NotDirectoryException x -> "Not a directory: " + x.getFile();
            default -> e.getMessage() == null ? e.toString() : e.getMessage();
        };
    }

    static void error(Component parent, String title, Throwable e) {
        String m = message(e);
        JOptionPane.showMessageDialog(parent, m.length() > 1500 ? m.substring(0, 1500) + "…" : m, title,
                JOptionPane.ERROR_MESSAGE);
    }

    static Action action(String name, Runnable r) {
        return new AbstractAction(name) {
            @Override
            public void actionPerformed(ActionEvent e) {
                r.run();
            }
        };
    }

    static void bind(JComponent c, int condition, String key, Runnable r) {
        c.getInputMap(condition).put(KeyStroke.getKeyStroke(key), key);
        c.getActionMap().put(key, action(key, r));
    }

    /** Opens a window that closes with Escape. */
    static JFrame window(Component parent, String title, JComponent content, Runnable onClose) {
        JFrame f = new JFrame(title);
        f.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        f.addWindowListener(new WindowAdapter() {
            private boolean closed;

            @Override
            public void windowClosed(WindowEvent e) {
                if (!closed) {
                    closed = true;
                    onClose.run();
                }
            }
        });
        f.setContentPane(content);
        bind(f.getRootPane(), JComponent.WHEN_IN_FOCUSED_WINDOW, "ESCAPE", f::dispose);
        f.setSize(scale(1100), scale(720));
        f.setLocationRelativeTo(parent);
        f.setVisible(true);
        return f;
    }

    static String humanSize(long n) {
        if (n < 1024) {
            return n + " B";
        }
        double d = n;
        int unit = -1;
        while (d >= 1024 && unit < 4) {
            d /= 1024;
            unit++;
        }
        return String.format("%.1f %ciB", d, "KMGTP".charAt(unit));
    }
}
