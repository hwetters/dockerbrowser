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
package dockerbrowser.desktop;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ApplicationsTest {

    @Test
    void readsHandlers() {
        Applications.Handlers h = Applications.parse("""
                Default application for “text/x-java”: ide.desktop
                Registered applications:
                \tide.desktop
                \tkate.desktop
                \teditor.desktop
                Recommended applications:
                \tide.desktop
                \teditor.desktop
                """);
        assertEquals("ide.desktop", h.preferred());
        assertEquals(List.of("editor.desktop"), List.copyOf(h.recommended()));
        assertEquals(List.of("kate.desktop"), List.copyOf(h.others()));
        Applications.Handlers none = Applications.parse("No default applications for “application/x-nosuch”\n");
        assertNull(none.preferred());
        assertTrue(none.recommended().isEmpty() && none.others().isEmpty());
    }

    @Test
    void readsName(@TempDir Path dir) throws IOException {
        Path f = Files.writeString(dir.resolve("a.desktop"), """
                # comment
                [Desktop Action new]
                Name=New window
                [Desktop Entry]
                Name[sv]=Redigerare
                Name = Editor
                """);
        assertEquals("Editor", Applications.nameIn(f));
        assertNull(Applications.nameIn(dir.resolve("none.desktop")));
    }
}
