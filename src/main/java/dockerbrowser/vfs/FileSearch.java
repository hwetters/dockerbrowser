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
package dockerbrowser.vfs;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;

/** Finds files and directories by name, below a directory. */
public final class FileSearch {

    /** Endless or meaningless to search, unless the search starts there. */
    private static final Set<String> LOCAL_VIRTUAL = Set.of("/proc", "/sys");

    /** @param unreadable number of directories that could not be listed */
    public record Result(long searched, int unreadable, boolean limited) {
    }

    private FileSearch() {
    }

    /**
     * Wildcards must match all of the text, but text without any may occur anywhere in it, as may a regular expression.
     *
     * @throws PatternSyntaxException for an invalid regular expression
     */
    public static Predicate<String> matcher(String pattern, boolean regex, boolean caseSensitive) {
        int flags = Pattern.DOTALL | (caseSensitive ? 0 : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        if (regex) {
            return Pattern.compile(pattern, flags).asPredicate();
        }
        Pattern p = Pattern.compile(globToRegex(pattern), flags);
        return pattern.contains("*") || pattern.contains("?") ? p.asMatchPredicate() : p.asPredicate();
    }

    /** Supports * and ?. */
    public static String globToRegex(String glob) {
        return glob.codePoints().mapToObj(c -> switch (c) {
            case '*' -> ".*";
            case '?' -> ".";
            default -> Pattern.quote(Character.toString(c));
        }).collect(Collectors.joining());
    }

    /**
     * Does not follow symlinks. Stops with an exception when the thread is interrupted.
     *
     * @param found    receives each match
     * @param progress receives each directory before it is searched
     */
    public static Result run(FileSource source, String root, Predicate<Entry> wanted, int limit,
                             Consumer<Entry> found, Consumer<String> progress) throws IOException {
        String start = source.resolve(root).path();
        Deque<String> directories = new ArrayDeque<>();
        directories.push(start);
        long searched = 0;
        int unreadable = 0;
        int matches = 0;
        while (!directories.isEmpty()) {
            if (Thread.interrupted()) {
                throw new InterruptedIOException("Cancelled");
            }
            String dir = directories.pop();
            progress.accept(dir);
            List<Entry> entries;
            try {
                entries = source.list(dir).stream().sorted(Comparator.comparing(Entry::name)).toList();
            } catch (IOException e) {
                if (dir.equals(start)) {
                    throw e;
                }
                unreadable++;
                continue;
            }
            for (Entry e : entries) {
                searched++;
                if (wanted.test(e)) {
                    if (matches == limit) {
                        return new Result(searched, unreadable, true);
                    }
                    matches++;
                    found.accept(e);
                }
            }
            for (Entry e : entries.reversed()) {
                if (e.isDirectory() && (source.isImage() || !LOCAL_VIRTUAL.contains(e.path()))) {
                    directories.push(e.path());
                }
            }
        }
        return new Result(searched, unreadable, false);
    }
}
