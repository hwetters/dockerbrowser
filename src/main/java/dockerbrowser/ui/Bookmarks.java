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

import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import dockerbrowser.vfs.FileSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/** Bookmarked files and directories, stored as JSON in the user's configuration directory. */
final class Bookmarks {

    static final String LOCAL = "local";

    /** @param source {@link #LOCAL}, or an image location such as {@code podman:nginx:alpine} */
    record Bookmark(String source, String path, boolean directory) {
        @Override
        public String toString() {
            return (source.equals(LOCAL) ? "" : source + "  ") + path + (directory && !path.equals("/") ? "/" : "");
        }
    }

    private final Path file;
    private List<Bookmark> list = List.of();

    Bookmarks(Path file) {
        this.file = file;
        try {
            list = read();
        } catch (IOException e) {
            // Start without; changing bookmarks reads again and reports the problem
        }
    }

    static Path defaultFile() {
        String xdg = System.getenv("XDG_CONFIG_HOME");
        Path config = xdg != null && !xdg.isBlank() ? Path.of(xdg) : Path.of(System.getProperty("user.home"), ".config");
        return config.resolve("dockerbrowser").resolve("bookmarks.json");
    }

    static String sourceOf(FileSource source) {
        return source.isImage() ? source.label() : LOCAL;
    }

    List<Bookmark> all() {
        return list;
    }

    boolean contains(String source, String path) {
        return list.stream().anyMatch(b -> b.path.equals(path) && b.source.equals(source));
    }

    void add(Bookmark b) throws IOException {
        change(b, true);
    }

    void remove(Bookmark b) throws IOException {
        change(b, false);
    }

    /** Works on the file's current content, as another window may have changed it. */
    private void change(Bookmark b, boolean add) throws IOException {
        List<Bookmark> changed = new ArrayList<>(read());
        changed.removeIf(x -> x.path.equals(b.path) && x.source.equals(b.source));
        if (add) {
            changed.add(b);
        }
        Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(file.getParent(), "bookmarks", ".tmp");
        try {
            Files.writeString(temp, new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(changed));
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
        list = List.copyOf(changed);
    }

    private List<Bookmark> read() throws IOException {
        if (!Files.exists(file)) {
            return List.of();
        }
        try {
            Bookmark[] all = new GsonBuilder().create().fromJson(Files.readString(file), Bookmark[].class);
            for (Bookmark b : all == null ? new Bookmark[0] : all) {
                if (b == null || b.source == null || b.path == null) {
                    throw new JsonParseException("incomplete bookmark");
                }
            }
            return all == null ? List.of() : List.of(all);
        } catch (JsonParseException e) {
            throw new IOException("The bookmarks file is damaged; repair or remove it: " + file, e);
        }
    }
}
