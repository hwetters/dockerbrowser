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

import dockerbrowser.ui.Bookmarks.Bookmark;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BookmarksTest {

    @TempDir
    Path dir;

    @Test
    void storesChanges() throws IOException {
        Path file = dir.resolve("sub/bookmarks.json");
        Bookmark etc = new Bookmark("podman:nginx:alpine", "/etc", true);
        Bookmark hosts = new Bookmark(Bookmarks.LOCAL, "/etc/hosts", false);
        Bookmarks one = new Bookmarks(file);
        Bookmarks two = new Bookmarks(file);
        one.add(etc);
        two.add(hosts);
        two.add(hosts);
        assertEquals(List.of(etc, hosts), new Bookmarks(file).all());
        assertTrue(two.contains("podman:nginx:alpine", "/etc"));
        assertFalse(two.contains("docker:nginx:alpine", "/etc"));
        one.remove(etc);
        assertEquals(List.of(hosts), one.all());
    }

    @Test
    void keepsDamagedFile() throws IOException {
        Path file = dir.resolve("bookmarks.json");
        Files.writeString(file, "[{oops");
        Bookmarks b = new Bookmarks(file);
        assertTrue(b.all().isEmpty());
        assertThrows(IOException.class, () -> b.add(new Bookmark("local", "/", true)));
        assertEquals("[{oops", Files.readString(file));
    }
}
