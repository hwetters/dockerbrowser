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

import dockerbrowser.desktop.Applications;
import dockerbrowser.desktop.Applications.Application;
import dockerbrowser.vfs.Content;
import dockerbrowser.vfs.Entry;
import dockerbrowser.vfs.FileSource;
import dockerbrowser.vfs.TempStore;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.FlowLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/** Opens a file in one of the desktop's applications for its MIME type. */
final class OpenWith {

    /** Enough to recognise a type by content. */
    private static final int SAMPLE = 1 << 16;

    private record Choices(String type, List<Application> applications) {
    }

    private OpenWith() {
    }

    /** @param message receives what to tell the user meanwhile */
    static void choose(Component parent, FileSource source, Entry entry, Consumer<String> message) {
        source.retain();
        message.accept("Looking for applications for " + entry.name() + "…");
        Ui.run(() -> {
            String type = typeOf(source, entry);
            return new Choices(type, Applications.forType(type));
        }, c -> {
            message.accept(" ");
            Application app = c.applications.isEmpty() ? null : ask(parent, source, entry, c);
            if (app == null) {
                if (c.applications.isEmpty()) {
                    message.accept("No application is registered for " + c.type + " (" + entry.name() + ")");
                }
                source.release();
            } else {
                open(parent, source, entry, app, message);
            }
        }, e -> {
            source.release();
            message.accept(" ");
            Ui.error(parent, "Could not open " + entry.name(), e);
        });
    }

    private static String typeOf(FileSource source, Entry entry) throws IOException {
        if (!source.isImage()) {
            return Applications.typeOf(Path.of(source.resolve(entry.path()).path()));
        }
        Path dir = TempStore.newDirectory();
        try (Content c = source.open(entry)) {
            return Applications.typeOf(Files.write(dir.resolve(entry.name()), c.head(SAMPLE)));
        } finally {
            TempStore.delete(dir);
        }
    }

    private static void open(Component parent, FileSource source, Entry entry, Application app,
                             Consumer<String> message) {
        message.accept("Opening " + entry.name() + " with " + app.name() + "…");
        Ui.run(() -> {
            try {
                Applications.launch(app, source.isImage() ? copy(source, entry)
                        : Path.of(source.resolve(entry.path()).path()));
                return null;
            } finally {
                SwingUtilities.invokeLater(source::release);
            }
        }, x -> message.accept(" "), e -> {
            message.accept(" ");
            Ui.error(parent, "Could not open " + entry.name(), e);
        });
    }

    /** A read-only copy, neither executable nor writable, that lasts until this application exits. */
    private static Path copy(FileSource source, Entry entry) throws IOException {
        Path dir = TempStore.newDirectory();
        Path file = dir.resolve(entry.name());
        try (Content c = source.open(entry); OutputStream out = Files.newOutputStream(file)) {
            byte[] buf = new byte[1 << 16];
            long pos = 0;
            for (int n; (n = c.readFully(pos, buf)) > 0; pos += n) {
                out.write(buf, 0, n);
            }
        } catch (IOException | RuntimeException e) {
            TempStore.delete(dir);
            throw e;
        }
        file.toFile().setWritable(false, false);
        return file;
    }

    /** Returns null if cancelled. */
    private static Application ask(Component parent, FileSource source, Entry entry, Choices c) {
        JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(parent), "Open " + entry.name(),
                Dialog.ModalityType.APPLICATION_MODAL);
        Application[] result = new Application[1];
        JList<Application> list = new JList<>(c.applications.toArray(new Application[0]));
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setSelectedIndex(0);
        list.setVisibleRowCount(10);
        Runnable open = () -> {
            result[0] = list.getSelectedValue();
            if (result[0] != null) {
                dialog.dispose();
            }
        };
        list.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e)) {
                    open.run();
                }
            }
        });
        JButton ok = new JButton(Ui.action("Open", open));
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.TRAILING, 6, 0));
        buttons.add(ok);
        buttons.add(new JButton(Ui.action("Cancel", dialog::dispose)));
        JPanel text = new JPanel(new BorderLayout(0, 4));
        text.add(new JLabel("Type: " + c.type), BorderLayout.PAGE_START);
        if (source.isImage()) {
            text.add(new JLabel("The application gets a read-only copy, removed when Docker Browser exits."));
        }
        JPanel content = new JPanel(new BorderLayout(0, 8));
        content.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        content.add(text, BorderLayout.PAGE_START);
        content.add(new JScrollPane(list));
        content.add(buttons, BorderLayout.PAGE_END);
        dialog.setContentPane(content);
        dialog.getRootPane().setDefaultButton(ok);
        Ui.bind(dialog.getRootPane(), javax.swing.JComponent.WHEN_IN_FOCUSED_WINDOW, "ESCAPE", dialog::dispose);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        dialog.pack();
        dialog.setSize(Math.max(dialog.getWidth(), Ui.scale(380)), dialog.getHeight());
        dialog.setLocationRelativeTo(parent);
        list.requestFocusInWindow();
        dialog.setVisible(true);
        return result[0];
    }
}
