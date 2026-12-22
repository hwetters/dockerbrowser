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

import dockerbrowser.vfs.Content;
import dockerbrowser.vfs.Entry;
import dockerbrowser.vfs.FileSource;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * Recursive comparison of two directory trees. Timestamps are ignored, since rebuilding an
 * image changes them all. Permissions and owner only count when both sides are images.
 */
public final class Comparison {

    public enum Status {
        ONLY_LEFT("Only left"),
        ONLY_RIGHT("Only right"),
        CHANGED("Content"),
        METADATA("Permissions/owner"),
        ERROR("Error"),
        /** Directory with differences somewhere below; only returned by {@link #statusOf}. */
        CONTAINS("Contains differences");

        private final String text;

        Status(String text) {
            this.text = text;
        }

        @Override
        public String toString() {
            return text;
        }
    }

    /** One difference; {@code path} is relative to the compared roots. Either entry may be null. */
    public record Difference(String path, Status status, Entry left, Entry right, String detail) {
    }

    public final FileSource left;
    public final FileSource right;
    public final String leftRoot;
    public final String rightRoot;
    private final List<Difference> differences = new ArrayList<>();
    private final Map<String, Status> byPath = new HashMap<>();
    private final Set<String> containing = new HashSet<>();
    private int identical;

    private Comparison(FileSource left, String leftRoot, FileSource right, String rightRoot) {
        this.left = left;
        this.leftRoot = leftRoot;
        this.right = right;
        this.rightRoot = rightRoot;
    }

    /** Interrupt the calling thread to cancel. Progress receives the directory being compared. */
    public static Comparison run(FileSource left, String leftRoot, FileSource right, String rightRoot,
                                 Consumer<String> progress) throws IOException {
        Comparison c = new Comparison(left, leftRoot, right, rightRoot);
        c.compareDirectories("", left.list(leftRoot), right.list(rightRoot), progress);
        return c;
    }

    public List<Difference> differences() {
        return differences;
    }

    /** Number of files and links that are equal on both sides. */
    public int identical() {
        return identical;
    }

    /** Status for showing an entry in a panel, or null if it is equal or outside the comparison. */
    public Status statusOf(boolean leftSide, String path) {
        String root = leftSide ? leftRoot : rightRoot;
        String prefix = root.endsWith("/") ? root : root + "/";
        if (!path.startsWith(prefix)) {
            return null;
        }
        String rel = path.substring(prefix.length());
        Status s = byPath.get(rel);
        if (containing.contains(rel)) {
            return Status.CONTAINS;
        }
        if (s != null) {
            return s;
        }
        // Everything below a one-sided directory is one-sided as well
        for (int i = rel.lastIndexOf('/'); i > 0; i = rel.lastIndexOf('/', i - 1)) {
            Status up = byPath.get(rel.substring(0, i));
            if (up == Status.ONLY_LEFT || up == Status.ONLY_RIGHT) {
                return up;
            }
        }
        return null;
    }

    /** The path on the other side matching {@code path}, which is returned as is if it was not compared. */
    public String counterpart(boolean leftSide, String path) {
        String from = leftSide ? leftRoot : rightRoot;
        String to = leftSide ? rightRoot : leftRoot;
        if (path.equals(from)) {
            return to;
        }
        String prefix = from.endsWith("/") ? from : from + "/";
        return path.startsWith(prefix) ? Entry.child(to, path.substring(prefix.length())) : path;
    }

    private void compareDirectories(String rel, List<Entry> leftList, List<Entry> rightList,
                                    Consumer<String> progress) throws IOException {
        progress.accept("/" + rel);
        Map<String, Entry> l = byName(leftList);
        Map<String, Entry> r = byName(rightList);
        Set<String> names = new TreeSet<>(l.keySet());
        names.addAll(r.keySet());
        for (String name : names) {
            checkCancelled();
            compare(rel.isEmpty() ? name : rel + "/" + name, l.get(name), r.get(name), progress);
        }
    }

    private void compare(String rel, Entry l, Entry r, Consumer<String> progress) throws IOException {
        if (l == null) {
            add(rel, Status.ONLY_RIGHT, null, r, describe(right, r));
            return;
        }
        if (r == null) {
            add(rel, Status.ONLY_LEFT, l, null, describe(left, l));
            return;
        }
        if (l.type() != r.type()) {
            add(rel, Status.CHANGED, l, r, kind(l) + " ↔ " + kind(r));
            return;
        }
        if (l.isSymlink() && !Objects.equals(l.linkTarget(), r.linkTarget())) {
            add(rel, Status.CHANGED, l, r, "→ " + l.linkTarget() + " ↔ → " + r.linkTarget());
            return;
        }
        if (l.isFile()) {
            try {
                String detail = compareContent(l, r);
                if (detail != null) {
                    add(rel, Status.CHANGED, l, r, detail);
                    return;
                }
            } catch (InterruptedIOException | java.nio.channels.ClosedByInterruptException e) {
                throw new InterruptedIOException("Cancelled");
            } catch (IOException e) {
                add(rel, Status.ERROR, l, r, e.toString());
                return;
            }
        }
        String meta = compareMetadata(l, r);
        if (meta != null) {
            add(rel, Status.METADATA, l, r, meta);
        } else if (!l.isDirectory()) {
            identical++;
        }
        if (l.isDirectory()) {
            List<Entry> ll;
            List<Entry> rl;
            try {
                ll = left.list(l.path());
                rl = right.list(r.path());
            } catch (IOException e) {
                add(rel, Status.ERROR, l, r, e.toString());
                return;
            }
            compareDirectories(rel, ll, rl, progress);
        }
    }

    private String compareContent(Entry l, Entry r) throws IOException {
        if (l.size() != r.size()) {
            return String.format("size %+,d bytes", r.size() - l.size());
        }
        String key = left.contentKey(l);
        if (key != null && key.equals(right.contentKey(r))) {
            return null;
        }
        try (Content a = left.open(l); Content b = right.open(r)) {
            byte[] ba = new byte[1 << 16];
            byte[] bb = new byte[1 << 16];
            for (long pos = 0; ; ) {
                checkCancelled();
                int na = a.readFully(pos, ba);
                int nb = b.readFully(pos, bb);
                int i = Arrays.mismatch(ba, 0, na, bb, 0, nb);
                if (i >= 0) {
                    return String.format("same size, first difference at 0x%X", pos + i);
                }
                if (na == 0) {
                    return null;
                }
                pos += na;
            }
        }
    }

    private String compareMetadata(Entry l, Entry r) {
        if (!left.isImage() || !right.isImage()) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        if (l.mode() != r.mode()) {
            parts.add(l.modeString() + " ↔ " + r.modeString());
        }
        if (!l.owner().equals(r.owner())) {
            parts.add("owner " + l.owner() + " ↔ " + r.owner());
        }
        return parts.isEmpty() ? null : String.join(", ", parts);
    }

    private void add(String rel, Status status, Entry l, Entry r, String detail) {
        differences.add(new Difference(rel, status, l, r, detail));
        byPath.put(rel, status);
        for (int i = rel.lastIndexOf('/'); i > 0; i = rel.lastIndexOf('/', i - 1)) {
            containing.add(rel.substring(0, i));
        }
    }

    private static String describe(FileSource source, Entry e) throws IOException {
        if (!e.isDirectory()) {
            return kind(e);
        }
        long[] total = new long[2];
        count(source, e, total);
        return String.format("directory, %,d files, %,d bytes", total[0], total[1]);
    }

    private static void count(FileSource source, Entry dir, long[] total) throws IOException {
        checkCancelled();
        List<Entry> children;
        try {
            children = source.list(dir.path());
        } catch (IOException e) {
            return; // Unreadable local directory; the total is informational only
        }
        for (Entry e : children) {
            if (e.isDirectory()) {
                count(source, e, total);
            } else {
                total[0]++;
                total[1] += e.size();
            }
        }
    }

    private static String kind(Entry e) {
        return switch (e.type()) {
            case DIRECTORY -> "directory";
            case FILE -> "file";
            case SYMLINK -> "symlink";
            case OTHER -> "special file";
        };
    }

    private static Map<String, Entry> byName(List<Entry> entries) {
        Map<String, Entry> map = new TreeMap<>();
        entries.forEach(e -> map.put(e.name(), e));
        return map;
    }

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Cancelled");
        }
    }
}
