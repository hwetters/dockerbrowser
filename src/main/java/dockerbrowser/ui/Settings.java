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

import com.formdev.flatlaf.FlatDarculaLaf;
import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatIntelliJLaf;
import com.formdev.flatlaf.FlatLaf;
import com.formdev.flatlaf.FlatLightLaf;
import com.formdev.flatlaf.themes.FlatMacDarkLaf;
import com.formdev.flatlaf.themes.FlatMacLightLaf;
import dockerbrowser.compare.Comparison.Status;
import dockerbrowser.vfs.FileSearch;

import javax.swing.UIManager;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.prefs.Preferences;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * What the user can set in the settings dialog.
 *
 * @param zoom          size of text and controls, in percent of the default
 * @param hiddenNames   comma-separated name patterns with * and ?, hidden in addition to dot files
 * @param differences   kinds of differences shown when a comparison opens
 * @param leftStart     location opened at the start, or empty for the home directory
 */
record Settings(Look look, boolean dark, Accent accent, int zoom,
                boolean showHidden, String hiddenNames,
                FilePanel.Column sortColumn, boolean ascending, boolean directoriesFirst,
                boolean sync, String leftStart, String rightStart,
                Set<Status> differences) {

    enum Look {
        FLAT("Flat"), INTELLIJ("IntelliJ"), MAC("macOS"), METAL("Metal"),
        /** Drawn by GTK, so the desktop's theme decides on light or dark and on sizes. */
        GNOME("GNOME (GTK)");

        static final String GTK_CLASS = "com.sun.java.swing.plaf.gtk.GTKLookAndFeel";

        private final String title;

        Look(String title) {
            this.title = title;
        }

        boolean isAvailable() {
            return this != GNOME || Arrays.stream(UIManager.getInstalledLookAndFeels())
                    .anyMatch(i -> i.getClassName().equals(GTK_CLASS));
        }

        boolean followsDesktop() {
            return this == GNOME;
        }

        /** The FlatLaf theme; plain Flat stands in for the others if they fail. */
        FlatLaf createFlat(boolean dark) {
            return switch (this) {
                case FLAT, METAL, GNOME -> dark ? new FlatDarkLaf() : new FlatLightLaf();
                case INTELLIJ -> dark ? new FlatDarculaLaf() : new FlatIntelliJLaf();
                case MAC -> dark ? new FlatMacDarkLaf() : new FlatMacLightLaf();
            };
        }

        @Override
        public String toString() {
            return title;
        }
    }

    enum Accent {
        DEFAULT("Default", null), BLUE("Blue", "#2675BF"), PURPLE("Purple", "#9A55C4"), PINK("Pink", "#D6488F"),
        RED("Red", "#D5453F"), ORANGE("Orange", "#D9772B"), GREEN("Green", "#3E9B4F"), GRAPHITE("Graphite", "#7A7F87");

        private final String title;
        /** Null leaves it to the look and feel. */
        final String color;

        Accent(String title, String color) {
            this.title = title;
            this.color = color;
        }

        @Override
        public String toString() {
            return title;
        }
    }

    static final List<Integer> ZOOMS = List.of(80, 90, 100, 110, 125, 150, 175, 200);
    /** The layer column exists only for images. */
    static final List<FilePanel.Column> SORT_COLUMNS = Arrays.stream(FilePanel.Column.values())
            .filter(c -> c != FilePanel.Column.LAYER).toList();
    /** CONTAINS only colours directories; it is never listed. */
    static final Set<Status> LISTED = Set.copyOf(EnumSet.complementOf(EnumSet.of(Status.CONTAINS)));
    static final Settings DEFAULTS = new Settings(Look.FLAT, false, Accent.DEFAULT, 100, true, "",
            FilePanel.Column.NAME, true, true, false, "", "", LISTED);

    /** Missing or unusable values get their default. */
    static Settings load(Preferences p) {
        Settings d = DEFAULTS;
        int zoom = p.getInt("zoom", d.zoom);
        Look look = get(p, "look", d.look);
        FilePanel.Column sort = get(p, "sortColumn", d.sortColumn);
        return new Settings(look.isAvailable() ? look : d.look, p.getBoolean("dark", d.dark), get(p, "accent", d.accent),
                ZOOMS.contains(zoom) ? zoom : d.zoom,
                p.getBoolean("showHidden", d.showHidden), p.get("hiddenNames", d.hiddenNames),
                SORT_COLUMNS.contains(sort) ? sort : d.sortColumn, p.getBoolean("ascending", d.ascending),
                p.getBoolean("directoriesFirst", d.directoriesFirst),
                p.getBoolean("sync", d.sync), p.get("leftStart", d.leftStart), p.get("rightStart", d.rightStart),
                LISTED.stream().filter(s -> p.getBoolean("show." + s.name(), true)).collect(Collectors.toSet()));
    }

    void save(Preferences p) {
        p.put("look", look.name());
        p.putBoolean("dark", dark);
        p.put("accent", accent.name());
        p.putInt("zoom", zoom);
        p.putBoolean("showHidden", showHidden);
        p.put("hiddenNames", hiddenNames);
        p.put("sortColumn", sortColumn.name());
        p.putBoolean("ascending", ascending);
        p.putBoolean("directoriesFirst", directoriesFirst);
        p.putBoolean("sync", sync);
        p.put("leftStart", leftStart);
        p.put("rightStart", rightStart);
        for (Status s : LISTED) {
            p.putBoolean("show." + s.name(), differences.contains(s));
        }
    }

    private static <E extends Enum<E>> E get(Preferences p, String key, E fallback) {
        try {
            return Enum.valueOf(fallback.getDeclaringClass(), p.get(key, fallback.name()));
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }

    Settings withDark(boolean dark) {
        return new Settings(look, dark, accent, zoom, showHidden, hiddenNames, sortColumn, ascending,
                directoriesFirst, sync, leftStart, rightStart, differences);
    }

    Settings withShowHidden(boolean showHidden) {
        return new Settings(look, dark, accent, zoom, showHidden, hiddenNames, sortColumn, ascending,
                directoriesFirst, sync, leftStart, rightStart, differences);
    }

    boolean sameTheme(Settings o) {
        return look == o.look && dark == o.dark && accent == o.accent && zoom == o.zoom;
    }

    /** Tells which names to show in the panels. */
    Predicate<String> nameFilter() {
        if (showHidden) {
            return name -> true;
        }
        String regex = Arrays.stream(hiddenNames.split(",")).map(String::strip).filter(s -> !s.isEmpty())
                .map(FileSearch::globToRegex).collect(Collectors.joining("|"));
        Pattern hidden = Pattern.compile(regex.isEmpty() ? "\\..*" : "\\..*|" + regex, Pattern.DOTALL);
        return name -> !hidden.matcher(name).matches();
    }
}
