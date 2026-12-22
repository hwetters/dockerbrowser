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

import dockerbrowser.registry.Credentials;
import dockerbrowser.registry.Reference;
import dockerbrowser.registry.Registries;
import dockerbrowser.registry.Registries.Registry;
import dockerbrowser.registry.RegistryClient;
import dockerbrowser.registry.RegistryClient.Repository;
import dockerbrowser.registry.RegistryClient.Result;
import dockerbrowser.registry.RegistryClient.Tag;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

/** Searches registries for repositories and their tags. */
final class RegistryChooser extends JPanel {

    private final Registries registries = Registries.user();
    private final Consumer<String> chosen;
    private final JComboBox<Registry> registry = new JComboBox<>();
    private final JButton remove = new JButton(Ui.action("Remove", this::removeRegistry));
    private final JTextField query = new JTextField();
    private final JTextField tagFilter = new JTextField();
    private final DefaultTableModel repositoryModel = model("Repository", "Stars", "Description");
    private final DefaultTableModel tagModel = model("Tag", "Size", "Updated");
    private final JTable repositories = table(repositoryModel, 220, 60, 300);
    private final JTable tags = table(tagModel, 190, 80, 90);
    private final JLabel status = new JLabel(" ");
    private final JButton open = new JButton(Ui.action("Open", this::choose));
    private Ui.Task task;
    /** Repository the tag list belongs to, or null. */
    private String repository;

    /** @param chosen receives an image reference with host and tag, or null on cancel */
    RegistryChooser(Consumer<String> chosen) {
        super(new BorderLayout(8, 8));
        this.chosen = chosen;
        setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));

        query.setToolTipText("Words to search for, or a full repository name");
        query.addActionListener(e -> search());
        registry.addActionListener(e -> registryChanged());
        JPanel registryLine = line(new JLabel("Registry:"), registry,
                new JButton(Ui.action("Add…", this::addRegistry)), remove,
                new JButton(Ui.action("Log in…", () -> logIn("", () -> { }))));
        JPanel searchLine = line(new JLabel("Search:"), query, new JButton(Ui.action("Search", this::search)));
        JPanel top = new JPanel(new GridLayout(0, 1, 0, 6));
        top.add(registryLine);
        top.add(searchLine);

        tagFilter.setToolTipText("Part of the tag name; press Enter to apply");
        tagFilter.addActionListener(e -> loadTags(repository));
        JPanel tagSide = new JPanel(new BorderLayout(0, 6));
        tagSide.add(line(new JLabel("Tag filter:"), tagFilter), BorderLayout.PAGE_START);
        tagSide.add(new JScrollPane(tags));
        JScrollPane repositorySide = new JScrollPane(repositories);
        repositorySide.setPreferredSize(new Dimension(Ui.scale(560), Ui.scale(300)));
        tagSide.setPreferredSize(new Dimension(Ui.scale(360), Ui.scale(300)));
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, repositorySide, tagSide);
        split.setResizeWeight(0.6);

        repositories.getSelectionModel().addListSelectionListener(e -> {
            int row = repositories.getSelectedRow();
            if (!e.getValueIsAdjusting() && row >= 0) {
                tagFilter.setText("");
                loadTags((String) repositoryModel.getValueAt(row, 0));
            }
        });
        tags.getSelectionModel().addListSelectionListener(e -> open.setEnabled(tags.getSelectedRow() >= 0));
        tags.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e)) {
                    choose();
                }
            }
        });
        Ui.bind(tags, WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, "ENTER", this::choose);
        open.setEnabled(false);

        JPanel buttons = new JPanel(new BorderLayout(8, 0));
        buttons.add(status);
        buttons.add(line(open, new JButton(Ui.action("Cancel", () -> chosen.accept(null)))), BorderLayout.LINE_END);
        add(top, BorderLayout.PAGE_START);
        add(split);
        add(buttons, BorderLayout.PAGE_END);
        fillRegistries(Ui.PREFS.get("registry", Reference.DOCKER_HUB));
    }

    static void show(Component parent, Consumer<String> chosen) {
        JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(parent), "Open image from registry",
                Dialog.ModalityType.APPLICATION_MODAL);
        String[] result = new String[1];
        RegistryChooser chooser = new RegistryChooser(ref -> {
            result[0] = ref;
            dialog.dispose();
        });
        dialog.setContentPane(chooser);
        Ui.bind(dialog.getRootPane(), WHEN_IN_FOCUSED_WINDOW, "ESCAPE", dialog::dispose);
        dialog.setSize(Ui.scale(1000), Ui.scale(560));
        dialog.setLocationRelativeTo(parent);
        SwingUtilities.invokeLater(chooser.query::requestFocusInWindow);
        dialog.setVisible(true);
        chooser.stop();
        if (result[0] != null) {
            chosen.accept(result[0]);
        }
    }

    // ---- Layout helpers ----

    private static DefaultTableModel model(Object... columns) {
        return new DefaultTableModel(columns, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
    }

    private static JTable table(DefaultTableModel model, int... widths) {
        JTable t = new JTable(model);
        t.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        for (int i = 0; i < widths.length; i++) {
            t.getColumnModel().getColumn(i).setPreferredWidth(Ui.scale(widths[i]));
        }
        return t;
    }

    private static JPanel line(JComponent... parts) {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.LINE_AXIS));
        for (JComponent c : parts) {
            if (p.getComponentCount() > 0) {
                p.add(Box.createHorizontalStrut(8));
            }
            p.add(c);
        }
        return p;
    }

    // ---- Registries ----

    private Registry current() {
        return (Registry) registry.getSelectedItem();
    }

    private void fillRegistries(String select) {
        List<Registry> all;
        try {
            all = registries.all();
        } catch (IOException e) {
            all = Registries.PUBLIC;
            status.setText(Ui.message(e));
        }
        registry.removeAllItems();
        for (Registry r : all) {
            registry.addItem(r);
        }
        for (Registry r : all) {
            if (r.host().equals(select)) {
                registry.setSelectedItem(r);
            }
        }
    }

    private void registryChanged() {
        Registry r = current();
        if (r == null) {
            return; // While refilling
        }
        stop();
        repositoryModel.setRowCount(0);
        tagModel.setRowCount(0);
        repository = null;
        boolean own = !Registries.PUBLIC.contains(r);
        remove.setEnabled(own);
        status.setText(r.host().equals("ghcr.io") ? "ghcr.io has no search; enter a full name such as owner/image"
                : own ? "Leave the search empty to list all repositories" : " ");
    }

    private void addRegistry() {
        JTextField host = new JTextField(28);
        JCheckBox http = new JCheckBox("Use plain HTTP (unencrypted; logins can be read on the network)");
        Object[] form = {"Address, e.g. registry.example.com:5000", host, http};
        if (JOptionPane.showConfirmDialog(this, form, "Add registry", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) {
            return;
        }
        try {
            addRegistry(host.getText(), http.isSelected());
        } catch (IOException | IllegalArgumentException e) {
            Ui.error(this, "Add registry", e);
        }
    }

    void addRegistry(String address, boolean plainHttp) throws IOException {
        String h = Reference.normalizeHost(address);
        if (Registries.PUBLIC.stream().noneMatch(r -> r.host().equals(h))) {
            registries.add(new Registry(h, plainHttp));
        }
        fillRegistries(h);
    }

    private void removeRegistry() {
        Registry r = current();
        if (JOptionPane.showConfirmDialog(this, "Remove " + r + " from the list?", "Remove registry",
                JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
            try {
                registries.remove(r);
                Credentials.forget(r.host());
                fillRegistries(Reference.DOCKER_HUB);
            } catch (IOException e) {
                Ui.error(this, "Remove registry", e);
            }
        }
    }

    private void logIn(String reason, Runnable then) {
        Registry r = current();
        JTextField user = new JTextField(24);
        JPasswordField password = new JPasswordField(24);
        List<Object> form = new ArrayList<>();
        if (!reason.isEmpty()) {
            form.add(reason);
        }
        form.addAll(List.of("User name", user, "Password or access token", password,
                "Kept in memory until you quit. To stay logged in, use docker login or podman login."));
        if (r.plainHttp()) {
            form.add("Warning: this registry uses plain HTTP, so the password is sent unencrypted.");
        }
        if (JOptionPane.showConfirmDialog(this, form.toArray(), "Log in to " + r, JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION && !user.getText().isBlank()) {
            Credentials.remember(r.host(), new Credentials.Login(user.getText().strip(),
                    new String(password.getPassword())));
            then.run();
        }
    }

    // ---- Searching ----

    private void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    /** Runs one request at a time, offering to log in when that is needed. */
    private <T> void request(String message, Callable<T> work, Consumer<T> done, Consumer<Exception> failed) {
        stop();
        status.setText(message);
        task = Ui.run(work, done, e -> {
            status.setText(Ui.message(e));
            failed.accept(e);
            if (e instanceof RegistryClient.LoginRequired) {
                logIn(Ui.message(e), () -> request(message, work, done, failed));
            }
        });
    }

    void search() {
        Registry r = current();
        String text = query.getText().strip();
        repositoryModel.setRowCount(0);
        tagModel.setRowCount(0);
        repository = null;
        // A name pasted with its host is fine too
        String name = text.startsWith(r.host() + "/") ? text.substring(r.host().length() + 1) : text;
        if (r.host().equals("ghcr.io")) {
            showRepositories(name, new Result<>(List.of(), ""));
            return;
        }
        request("Searching " + r + "…", () -> new RegistryClient(r).search(name),
                found -> showRepositories(name, found),
                e -> addTyped(name, List.of()));
    }

    private void showRepositories(String typed, Result<Repository> found) {
        addTyped(typed, found.items());
        for (Repository r : found.items()) {
            repositoryModel.addRow(new Object[]{r.name(), r.stars() < 0 ? "" : String.format("%,d", r.stars()),
                    r.description()});
        }
        int n = found.items().size();
        status.setText(n + (n == 1 ? " repository" : " repositories")
                + (found.note().isEmpty() ? "" : ". " + found.note()));
        if (repositoryModel.getRowCount() == 1) {
            repositories.setRowSelectionInterval(0, 0);
        }
    }

    /** Offers the typed text itself, since many registries do not list everything they have. */
    private void addTyped(String typed, List<Repository> found) {
        if (!typed.isEmpty() && found.stream().noneMatch(r -> r.name().equals(typed))) {
            try {
                Reference.repository(current().host(), typed);
                repositoryModel.addRow(new Object[]{typed, "", "(name as typed)"});
            } catch (IllegalArgumentException e) {
                // Just search words
            }
        }
    }

    private void loadTags(String name) {
        if (name == null) {
            return;
        }
        Registry r = current();
        String filter = tagFilter.getText().strip();
        tagModel.setRowCount(0);
        repository = name;
        request("Reading tags of " + name + "…", () -> new RegistryClient(r).tags(name, filter), found -> {
            for (Tag t : found.items()) {
                tagModel.addRow(new Object[]{t.name(), t.size() < 0 ? "" : Ui.humanSize(t.size()),
                        t.updated() == null ? "" : t.updated().atZone(ZoneId.systemDefault()).toLocalDate()});
            }
            status.setText(found.items().size() + " tags"
                    + (found.note().isEmpty() ? "" : ". " + found.note()));
            for (int i = 0; i < found.items().size(); i++) {
                if (i == 0 || found.items().get(i).name().equals("latest")) {
                    tags.setRowSelectionInterval(i, i);
                }
            }
        }, e -> { });
    }

    void choose() {
        int row = tags.getSelectedRow();
        if (row >= 0 && repository != null) {
            Registry r = current();
            Ui.PREFS.put("registry", r.host());
            chosen.accept(r.host() + "/" + Reference.repository(r.host(), repository) + ":" + tagModel.getValueAt(row, 0));
        }
    }
}
