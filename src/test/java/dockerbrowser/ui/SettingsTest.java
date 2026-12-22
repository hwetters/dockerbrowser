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

import dockerbrowser.compare.Comparison.Status;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.prefs.AbstractPreferences;

import static org.junit.jupiter.api.Assertions.*;

class SettingsTest {

    /** Keeps the test away from the user's real preferences. */
    private static final class MemoryPreferences extends AbstractPreferences {
        private final Map<String, String> values = new HashMap<>();

        MemoryPreferences() {
            super(null, "");
        }

        @Override
        protected void putSpi(String key, String value) {
            values.put(key, value);
        }

        @Override
        protected String getSpi(String key) {
            return values.get(key);
        }

        @Override
        protected void removeSpi(String key) {
            values.remove(key);
        }

        @Override
        protected void removeNodeSpi() {
        }

        @Override
        protected String[] keysSpi() {
            return values.keySet().toArray(new String[0]);
        }

        @Override
        protected String[] childrenNamesSpi() {
            return new String[0];
        }

        @Override
        protected AbstractPreferences childSpi(String name) {
            throw new UnsupportedOperationException();
        }

        @Override
        protected void syncSpi() {
        }

        @Override
        protected void flushSpi() {
        }
    }

    private static final Settings CHANGED = new Settings(Settings.Look.MAC, true, Settings.Accent.GREEN, 125,
            false, "*.pyc", FilePanel.Column.SIZE, false, false, true, "/etc", "podman:nginx",
            Set.of(Status.CHANGED));

    @Test
    void savesAndLoads() {
        MemoryPreferences p = new MemoryPreferences();
        assertEquals(Settings.DEFAULTS, Settings.load(p));
        CHANGED.save(p);
        assertEquals(CHANGED, Settings.load(p));
    }

    @Test
    void ignoresUnusableValues() {
        MemoryPreferences p = new MemoryPreferences();
        p.put("look", "GONE");
        p.put("zoom", "7");
        p.put("sortColumn", "LAYER");
        assertEquals(Settings.DEFAULTS, Settings.load(p));
    }

    @Test
    void dialogKeepsEverySetting() {
        assertEquals(CHANGED, new SettingsPanel(CHANGED).settings());
        assertEquals(Settings.DEFAULTS, new SettingsPanel(Settings.DEFAULTS).settings());
    }

    @Test
    void filtersNames() {
        Settings s = new Settings(Settings.Look.FLAT, false, Settings.Accent.DEFAULT, 100, false,
                " *.pyc, ,a?c,x(1)", FilePanel.Column.NAME, true, true, false, "", "", Set.of());
        Predicate<String> shown = s.nameFilter();
        for (String name : new String[]{".git", "a.pyc", "abc", "x(1)"}) {
            assertFalse(shown.test(name), name);
            assertTrue(s.withShowHidden(true).nameFilter().test(name), name);
        }
        for (String name : new String[]{"git", "a.pyc2", "ac", "x1", "apyc"}) {
            assertTrue(shown.test(name), name);
        }
        assertFalse(Settings.DEFAULTS.withShowHidden(false).nameFilter().test(".git"));
        assertTrue(Settings.DEFAULTS.withShowHidden(false).nameFilter().test("git"));
    }

    @Test
    void accentsAreReadable() {
        for (Color[] c : new Color[][]{{Color.BLACK, Color.WHITE}, {new Color(0xDDDDDD), new Color(0x2B2B2B)}}) {
            for (Settings.Accent a : Settings.Accent.values()) {
                if (a.color != null) {
                    assertTrue(Ui.contrast(Ui.readable(Color.decode(a.color), c[0], c[1]), c[1]) >= Ui.MIN_CONTRAST, a.name());
                }
            }
        }
    }
}
