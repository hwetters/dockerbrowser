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
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/**
 * Disk space for unpacked image layers. Lives in the user's cache directory rather than
 * /tmp, which is often RAM-backed. Each process has its own directory, removed on exit;
 * directories left by crashed processes are removed at startup.
 */
public final class TempStore {

    private static Path session;

    private TempStore() {
    }

    public static synchronized Path newDirectory() throws IOException {
        if (session == null) {
            String xdg = System.getenv("XDG_CACHE_HOME");
            Path cache = xdg != null && !xdg.isBlank() ? Path.of(xdg)
                    : Path.of(System.getProperty("user.home"), ".cache");
            Path base = Files.createDirectories(cache.resolve("dockerbrowser"));
            removeStale(base);
            Path dir = Files.createDirectories(base.resolve("session-" + ProcessHandle.current().pid()));
            Runtime.getRuntime().addShutdownHook(new Thread(() -> delete(dir)));
            session = dir;
        }
        return Files.createTempDirectory(session, "image-");
    }

    private static void removeStale(Path base) throws IOException {
        List<Path> dirs;
        try (Stream<Path> s = Files.list(base)) {
            dirs = s.filter(p -> p.getFileName().toString().matches("session-\\d+")).toList();
        }
        for (Path p : dirs) {
            long pid = Long.parseLong(p.getFileName().toString().substring("session-".length()));
            if (pid == ProcessHandle.current().pid() || ProcessHandle.of(pid).isEmpty()) {
                delete(p);
            }
        }
    }

    /** Best effort recursive delete. */
    public static void delete(Path dir) {
        try (Stream<Path> s = Files.walk(dir)) {
            s.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // Removed at the next startup instead
                }
            });
        } catch (IOException | UncheckedIOException ignored) {
            // Already gone
        }
    }
}
