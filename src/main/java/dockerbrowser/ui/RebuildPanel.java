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

import dockerbrowser.rebuild.Rebuild;
import dockerbrowser.rebuild.Rebuild.Method;
import dockerbrowser.vfs.ImageSource;

import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Collectors;

/** Shows a Dockerfile that recreates an image, and saves it with the files it needs. */
final class RebuildPanel extends JPanel {

    /** @param image null for nothing */
    private record Base(ImageSource image, String text) {
        @Override
        public String toString() {
            return text;
        }
    }

    private final ImageSource image;
    private final ImageSource other;
    private final JComboBox<Base> base = new JComboBox<>();
    private final JComboBox<Method> method = new JComboBox<>();
    private final JLabel explanation = new JLabel(" ");
    private final JPanel preview = new JPanel(new BorderLayout());
    private final JTextArea notes = new JTextArea(5, 40);
    private final JLabel status = new JLabel(" ");
    private final JButton save = new JButton(Ui.action("Save…", this::save));
    private Rebuild.Result result;
    private Ui.Task task;
    private boolean filling;

    /** @param other what it may be based on, or null */
    RebuildPanel(ImageSource image, ImageSource other) {
        super(new BorderLayout());
        this.image = image;
        this.other = other;
        if (other != null) {
            base.addItem(new Base(other, other.label() + (Rebuild.isBuiltOn(image, other)
                    ? "  (this image was built on it)" : "  (not what this image was built on)")));
        }
        base.addItem(new Base(null, "Nothing (scratch)"));
        base.setToolTipText("An image in the other panel can be chosen here");

        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        addRow(form, 0, "Image:", new JLabel(image.label()));
        addRow(form, 1, "Start from:", base);
        addRow(form, 2, "Method:", method);
        addRow(form, 3, "", explanation);
        String stated = Rebuild.statedBase(image);
        if (other == null) {
            addRow(form, 4, "", new JLabel("Open the image it is based on in the other panel to start from that"
                    + (stated.isEmpty() ? "." : ": " + stated)));
        }

        notes.setEditable(false);
        notes.setLineWrap(true);
        notes.setWrapStyleWord(true);
        JPanel buttons = new JPanel(new BorderLayout(8, 0));
        buttons.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        buttons.add(status);
        buttons.add(save, BorderLayout.LINE_END);
        JPanel bottom = new JPanel(new BorderLayout());
        bottom.add(new JScrollPane(notes));
        bottom.add(buttons, BorderLayout.PAGE_END);
        add(form, BorderLayout.PAGE_START);
        add(preview);
        add(bottom, BorderLayout.PAGE_END);

        base.addActionListener(e -> baseChosen());
        method.addActionListener(e -> {
            if (!filling) {
                create();
            }
        });
        baseChosen();
    }

    private static void addRow(JPanel form, int row, String text, Component field) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridy = row;
        c.anchor = GridBagConstraints.LINE_START;
        c.insets = new Insets(2, 0, 2, 8);
        form.add(new JLabel(text), c);
        c.gridx = 1;
        c.weightx = 1;
        form.add(field, c);
    }

    /** To be called when the window closes. */
    void close() {
        cancel();
        image.release();
        if (other != null) {
            other.release();
        }
    }

    private void cancel() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    private ImageSource base() {
        return ((Base) base.getSelectedItem()).image;
    }

    private void baseChosen() {
        filling = true;
        method.setModel(new DefaultComboBoxModel<>(Rebuild.methods(image, base()).toArray(new Method[0])));
        filling = false;
        create();
    }

    private void create() {
        cancel();
        Method m = (Method) method.getSelectedItem();
        ImageSource from = base();
        explanation.setText(switch (m) {
            case STEPS -> "Runs the original commands again, and copies what came from elsewhere. "
                    + "Best to read and to change.";
            case PACKAGES -> "Installs the packages that were added, and copies all other files that differ.";
            case FILES -> "Gives exactly the same files, but does not tell where they came from.";
        });
        result = null;
        save.setEnabled(false);
        preview.removeAll();
        preview.revalidate();
        preview.repaint();
        notes.setText("");
        status.setText("Working…");
        retain(from);
        task = Ui.run(() -> {
            try {
                return Rebuild.create(image, from, m, this::progress);
            } finally {
                SwingUtilities.invokeLater(() -> release(from));
            }
        }, r -> {
            task = null;
            result = r;
            save.setEnabled(true);
            preview.add(new TextArea(r.dockerfile()).inScrollPane(i -> i + 1));
            preview.revalidate();
            notes.setText(r.notes().stream().map(n -> "• " + n).collect(Collectors.joining("\n")));
            notes.setCaretPosition(0);
            status.setText(r.artifacts().isEmpty() ? "No other files are needed" : "With " + Ui.humanSize(
                    r.artifacts().stream().mapToLong(Rebuild.Artifact::size).sum()) + " of files to copy");
        }, e -> {
            task = null;
            status.setText(Ui.message(e));
        });
    }

    private void retain(ImageSource from) {
        image.retain();
        if (from != null) {
            from.retain();
        }
    }

    private void release(ImageSource from) {
        image.release();
        if (from != null) {
            from.release();
        }
    }

    private void progress(String text) {
        SwingUtilities.invokeLater(() -> {
            if (task != null) {
                status.setText(text);
            }
        });
    }

    private void save() {
        JFileChooser chooser = new JFileChooser(System.getProperty("user.home"));
        chooser.setDialogTitle("Create a directory with the Dockerfile in");
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (chooser.showDialog(this, "Save here") == JFileChooser.APPROVE_OPTION) {
            save(chooser.getSelectedFile().toPath());
        }
    }

    void save(Path parent) {
        String name = image.label().replaceFirst("^[a-z]+:", "").replaceFirst("^.*/", "")
                .replaceAll("[^A-Za-z0-9._-]+", "-").replaceFirst("^[.-]+", "");
        Path dir = parent.resolve(name + "-dockerfile");
        for (int i = 2; Files.exists(dir); i++) {
            dir = parent.resolve(name + "-dockerfile-" + i);
        }
        Path to = dir;
        Rebuild.Result r = result;
        ImageSource from = base();
        base.setEnabled(false);
        method.setEnabled(false);
        save.setEnabled(false);
        retain(from);
        task = Ui.run(() -> {
            try {
                Rebuild.save(r, to, this::progress);
                return to;
            } finally {
                SwingUtilities.invokeLater(() -> release(from));
            }
        }, saved -> {
            finished("Saved " + saved);
            notes.setText("To build it, and then compare the result with the original in the other panel (F8):\n\n    "
                    + (image.label().startsWith("podman:") ? "podman" : "docker") + " build -t rebuilt '"
                    + saved.toString().replace("'", "'\\''") + "'\n\n" + notes.getText());
            notes.setCaretPosition(0);
        }, e -> {
            finished("Not saved");
            Ui.error(this, "Could not save to " + to, e);
        });
    }

    private void finished(String message) {
        task = null;
        base.setEnabled(true);
        method.setEnabled(true);
        save.setEnabled(true);
        status.setText(message);
    }
}
