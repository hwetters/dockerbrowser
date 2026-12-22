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
package dockerbrowser;

import dockerbrowser.vfs.Entry;
import dockerbrowser.vfs.FileSearch;
import dockerbrowser.vfs.LocalSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.PatternSyntaxException;

import static org.junit.jupiter.api.Assertions.*;

class FileSearchTest {

    @TempDir
    Path temp;

    private static boolean matches(String pattern, boolean regex, boolean caseSensitive, String name) {
        return FileSearch.matcher(pattern, regex, caseSensitive).test(name);
    }

    @Test
    void matchesWildcards() {
        assertTrue(matches("*.conf", false, false, "nginx.CONF"));
        assertFalse(matches("*.conf", false, true, "nginx.CONF"));
        assertFalse(matches("*.conf", false, false, "nginx.conf.d"));
        assertFalse(matches("*.conf", false, false, "nginxconf"));
        assertTrue(matches("lib?.so", false, false, "libc.so"));
        assertFalse(matches("lib?.so", false, false, "lib.so"));
        assertTrue(matches("ginx", false, false, "nginx.conf"));
        assertTrue(matches("a[1](x)+", false, false, "a[1](x)+"));
        assertTrue(matches("*/etc/*.conf", false, false, "/a/etc/b/c.conf"));
    }

    @Test
    void matchesRegularExpressions() {
        assertTrue(matches("\\.(so|a)(\\.\\d+)*$", true, false, "libc.so.6"));
        assertFalse(matches("^c", true, false, "libc.so"));
        assertTrue(matches("^LIB", true, false, "libc.so"));
        assertFalse(matches("^LIB", true, true, "libc.so"));
        assertThrows(PatternSyntaxException.class, () -> matches("(", true, false, ""));
    }

    private List<String> search(String pattern, int limit) throws IOException {
        List<String> found = new ArrayList<>();
        var matcher = FileSearch.matcher(pattern, false, false);
        String root = temp.toRealPath().toString();
        FileSearch.run(new LocalSource(), root, e -> matcher.test(e.name()), limit,
                e -> found.add(e.path().substring(root.length())), d -> { });
        return found;
    }

    @Test
    void walksTheTree() throws IOException {
        Files.createDirectories(temp.resolve("a/x.d"));
        Files.createFile(temp.resolve("a/x.d/x1"));
        Files.createFile(temp.resolve("b.x"));
        Files.createSymbolicLink(temp.resolve("a/loop-x"), temp);
        assertEquals(List.of("/b.x", "/a/loop-x", "/a/x.d", "/a/x.d/x1"), search("x", 100));
        assertEquals(2, search("x", 2).size());
        assertThrows(IOException.class, () -> FileSearch.run(new LocalSource(), temp + "/none", (Entry e) -> true, 1,
                e -> { }, d -> { }));
    }

    @Test
    void stopsWhenInterrupted() {
        Thread.currentThread().interrupt();
        assertThrows(InterruptedIOException.class, () -> search("x", 100));
        assertFalse(Thread.interrupted());
    }
}
