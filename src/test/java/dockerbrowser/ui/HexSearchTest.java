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

import dockerbrowser.vfs.Content;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class HexSearchTest {

    @Test
    void findsPatternAcrossChunkBoundary() throws IOException {
        byte[] data = new byte[200_000];
        data[65_535] = 1;
        data[65_536] = 2;
        Content c = Content.ofBytes(data);
        assertEquals(65_535, HexView.find(c, new byte[]{1, 2}, 0));
        assertEquals(-1, HexView.find(c, new byte[]{1, 2}, 65_536));
        assertEquals(-1, HexView.find(Content.ofBytes(new byte[0]), new byte[]{1}, 0));
    }

    @Test
    void stepsThroughDifferences() throws IOException {
        Content a = Content.ofBytes("abcdefgh".getBytes());
        Content b = Content.ofBytes("XYcdZfgh++".getBytes());
        assertEquals(0, HexView.nextDifference(a, b, -1));
        assertEquals(4, HexView.nextDifference(a, b, 0));
        assertEquals(8, HexView.nextDifference(a, b, 4));
        assertEquals(-1, HexView.nextDifference(a, b, 8));
        assertEquals(-1, HexView.nextDifference(a, a, -1));
        assertEquals(0, HexView.nextDifference(Content.ofBytes(new byte[0]), a, -1));
    }

    @Test
    void decodesText() throws IOException {
        assertEquals("ISO-8859-1", ViewerPanel.decode(Content.ofBytes(new byte[]{'a', (byte) 0xe5, 'b'})).encoding());
        assertEquals("åäö", ViewerPanel.decode(Content.ofBytes("åäö".getBytes("UTF-8"))).text());
        assertTrue(ViewerPanel.decode(Content.ofBytes(new byte[]{'a', 0, 'b'})).binary());
        assertEquals("", ViewerPanel.decode(Content.ofBytes(new byte[0])).text());
        String longLine = "x".repeat(25_000);
        assertEquals(longLine, ViewerPanel.decode(Content.ofBytes(longLine.getBytes())).text().replace("\n", ""));
    }
}
