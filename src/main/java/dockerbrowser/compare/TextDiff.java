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
package dockerbrowser.compare;

import com.github.difflib.DiffUtils;
import com.github.difflib.algorithm.myers.MyersDiffWithLinearSpace;
import com.github.difflib.patch.AbstractDelta;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Aligns two texts line by line for side by side display. */
public final class TextDiff {

    public enum Kind { EQUAL, CHANGED, ADDED, REMOVED }

    /** Line numbers are 0-based; -1 is a filler on that side. */
    public record Row(int left, int right, Kind kind) {
    }

    /** Above this many changed lines, finding a minimal diff takes too long. */
    private static final int MAX_LINES = 30_000;

    private TextDiff() {
    }

    public static List<Row> align(List<String> a, List<String> b) {
        int start = 0;
        int max = Math.min(a.size(), b.size());
        while (start < max && a.get(start).equals(b.get(start))) {
            start++;
        }
        int tail = 0;
        while (tail < max - start && a.get(a.size() - 1 - tail).equals(b.get(b.size() - 1 - tail))) {
            tail++;
        }
        List<String> ma = a.subList(start, a.size() - tail);
        List<String> mb = b.subList(start, b.size() - tail);

        List<Row> rows = new ArrayList<>();
        equal(rows, 0, 0, start);
        if (ma.size() + mb.size() > MAX_LINES) {
            changed(rows, start, ma.size(), start, mb.size());
        } else {
            int i = 0;
            int j = 0;
            List<AbstractDelta<String>> deltas = new ArrayList<>(
                    DiffUtils.diff(ma, mb, new MyersDiffWithLinearSpace<>(), null).getDeltas());
            deltas.sort(java.util.Comparator.comparingInt(d -> d.getSource().getPosition()));
            for (int k = 0; k < deltas.size(); ) {
                int gap = deltas.get(k).getSource().getPosition() - i;
                equal(rows, start + i, start + j, gap);
                i += gap;
                j += gap;
                // Adjacent deletes and inserts arrive separately; join them into one change
                int removed = 0;
                int added = 0;
                while (k < deltas.size() && deltas.get(k).getSource().getPosition() == i + removed) {
                    removed += deltas.get(k).getSource().size();
                    added += deltas.get(k).getTarget().size();
                    k++;
                }
                changed(rows, start + i, removed, start + j, added);
                i += removed;
                j += added;
            }
            equal(rows, start + i, start + j, ma.size() - i);
        }
        equal(rows, a.size() - tail, b.size() - tail, tail);
        return rows;
    }

    private static void equal(List<Row> rows, int i, int j, int n) {
        for (int k = 0; k < n; k++) {
            rows.add(new Row(i + k, j + k, Kind.EQUAL));
        }
    }

    private static void changed(List<Row> rows, int i, int n, int j, int m) {
        for (int k = 0; k < Math.max(n, m); k++) {
            rows.add(new Row(k < n ? i + k : -1, k < m ? j + k : -1,
                    k >= n ? Kind.ADDED : k >= m ? Kind.REMOVED : Kind.CHANGED));
        }
    }

    public static List<String> lines(String text) {
        return Arrays.asList(text.split("\r?\n", -1));
    }
}
