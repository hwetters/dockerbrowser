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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The desktop's applications for a file's MIME type, by way of GLib's {@code gio} command. */
public final class Applications {

    private static final Pattern TYPE = Pattern.compile("^\\s*standard::content-type: (\\S+)$", Pattern.MULTILINE);
    private static final int TIMEOUT_SECONDS = 20;

    /** @param file the .desktop file */
    public record Application(String name, Path file, boolean isDefault) {
        @Override
        public String toString() {
            return isDefault ? name + "  (default)" : name;
        }
    }

    /** What {@code gio mime} prints: desktop file names, best first. {@code preferred} may be null. */
    record Handlers(String preferred, Set<String> recommended, Set<String> others) {
    }

    private Applications() {
    }

    /** Determines the MIME type from a file's name and content. */
    public static String typeOf(Path file) throws IOException {
        Matcher m = TYPE.matcher(gio("info", "-a", "standard::content-type", file.toString()));
        if (!m.find()) {
            throw new IOException("Could not determine the type of " + file);
        }
        return m.group(1);
    }

    /** The default application first, then those made for the type, then others that accept it. */
    public static List<Application> forType(String type) throws IOException {
        Handlers h = parse(gio("mime", type));
        List<Path> directories = directories();
        List<Application> result = new ArrayList<>();
        if (h.preferred != null) {
            add(result, directories, List.of(h.preferred), true);
        }
        add(result, directories, h.recommended, false);
        add(result, directories, h.others, false);
        return result;
    }

    private static void add(List<Application> to, List<Path> directories, Iterable<String> ids, boolean isDefault) {
        List<Application> found = new ArrayList<>();
        for (String id : ids) {
            for (Path d : directories) {
                Path file = d.resolve(id);
                if (Files.isRegularFile(file)) {
                    String name = nameIn(file);
                    if (name != null) {
                        found.add(new Application(name, file, isDefault));
                    }
                    break; // Earlier directories take precedence
                }
            }
        }
        found.sort(Comparator.comparing(Application::name, String.CASE_INSENSITIVE_ORDER));
        to.addAll(found);
    }

    static Handlers parse(String output) {
        String preferred = null;
        Set<String> registered = new LinkedHashSet<>();
        Set<String> recommended = new LinkedHashSet<>();
        Set<String> section = registered;
        for (String line : output.lines().toList()) {
            if (line.startsWith("\t")) {
                section.add(line.strip());
            } else if (line.startsWith("Default application")) {
                preferred = line.substring(line.lastIndexOf(": ") + 2).strip();
            } else if (line.startsWith("Recommended")) {
                section = recommended;
            } else {
                section = registered;
            }
        }
        recommended.remove(preferred);
        registered.remove(preferred);
        registered.removeAll(recommended);
        return new Handlers(preferred, recommended, registered);
    }

    /** Returns null if the file is unusable. */
    static String nameIn(Path desktopFile) {
        try {
            boolean main = false;
            for (String line : Files.readAllLines(desktopFile, StandardCharsets.UTF_8)) {
                if (line.startsWith("[")) {
                    main = line.strip().equals("[Desktop Entry]");
                } else if (main && line.matches("Name\\s*=.*")) {
                    return line.substring(line.indexOf('=') + 1).strip();
                }
            }
        } catch (IOException e) {
            // As if it did not exist
        }
        return null;
    }

    private static List<Path> directories() {
        String home = System.getenv("XDG_DATA_HOME");
        String shared = System.getenv("XDG_DATA_DIRS");
        List<Path> result = new ArrayList<>();
        result.add(home != null && !home.isBlank() ? Path.of(home)
                : Path.of(System.getProperty("user.home"), ".local", "share"));
        for (String d : (shared == null || shared.isBlank() ? "/usr/local/share:/usr/share" : shared).split(":")) {
            if (!d.isBlank()) {
                result.add(Path.of(d));
            }
        }
        return result.stream().map(d -> d.resolve("applications")).toList();
    }

    public static void launch(Application app, Path file) throws IOException {
        // Output is discarded, as the application inherits it and may keep it open
        Process p = start(new ProcessBuilder("gio", "launch", app.file.toString(), file.toString())
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD));
        if (waitFor(p) && p.exitValue() != 0) {
            throw new IOException(app.name + " could not be started");
        }
    }

    private static String gio(String... arguments) throws IOException {
        List<String> command = new ArrayList<>(List.of("gio"));
        command.addAll(List.of(arguments));
        ProcessBuilder b = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD);
        b.environment().put("LC_ALL", "C.UTF-8"); // The output is translated otherwise
        Process p = start(b);
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!waitFor(p)) {
            p.destroy();
            throw new IOException("gio does not respond");
        }
        return out;
    }

    private static Process start(ProcessBuilder b) throws IOException {
        try {
            Process p = b.start();
            p.getOutputStream().close();
            return p;
        } catch (IOException e) {
            throw new IOException("Opening files in other applications needs the gio command, part of GLib", e);
        }
    }

    private static boolean waitFor(Process p) throws IOException {
        try {
            return p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Cancelled", e);
        }
    }
}
