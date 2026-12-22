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
package dockerbrowser.rebuild;

import dockerbrowser.vfs.Content;
import dockerbrowser.vfs.Entry;
import dockerbrowser.vfs.ImageSource;
import dockerbrowser.vfs.TempStore;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** The packages installed in an image, from the package manager's own database. */
final class Packages {

    enum Kind {
        APT("/usr/bin/apt-get"), APK("/sbin/apk"), DNF("/usr/bin/dnf"), MICRODNF("/usr/bin/microdnf"),
        YUM("/usr/bin/yum"), ZYPPER("/usr/bin/zypper");

        final String tool;

        Kind(String tool) {
            this.tool = tool;
        }

        String install(String names) {
            return switch (this) {
                case APT -> "apt-get update \\\n    && DEBIAN_FRONTEND=noninteractive apt-get install -y"
                        + " --no-install-recommends" + names + " \\\n    && rm -rf /var/lib/apt/lists/*";
                case APK -> "apk add --no-cache --upgrade" + names;
                case DNF -> "dnf install -y --setopt=install_weak_deps=False" + names + " \\\n    && dnf clean all";
                case MICRODNF -> "microdnf install -y" + names + " \\\n    && microdnf clean all";
                case YUM -> "yum install -y" + names + " \\\n    && yum clean all";
                case ZYPPER -> "zypper --non-interactive install --no-recommends" + names
                        + " \\\n    && zypper clean --all";
            };
        }
    }

    /** @param files real paths, including directories */
    record Package(String name, String version, Set<String> files) {
    }

    private static final int MAX_DATABASE = 512 << 20;
    private static final List<String> RPM_DATABASES = List.of("/usr/lib/sysimage/rpm", "/var/lib/rpm");

    /** Null if the image has none of the known package managers. */
    final Kind kind;
    final Map<String, Package> all = new TreeMap<>();
    /** Those that were asked for, not installed as dependencies; empty if unknown. */
    final Set<String> requested = new HashSet<>();

    private final ImageSource image;
    /** Real paths of directories, as packages may list /bin/x for /usr/bin/x. */
    private final Map<String, String> directories = new LinkedHashMap<>();

    private Packages(ImageSource image) throws IOException {
        this.image = image;
        Kind found = null;
        if (exists("/var/lib/dpkg/status")) {
            readDpkg();
            found = Kind.APT;
        } else if (exists("/lib/apk/db/installed")) {
            readApk();
            found = Kind.APK;
        } else {
            for (String db : RPM_DATABASES) {
                if (all.isEmpty() && exists(db)) {
                    readRpm(db);
                }
            }
            for (Kind k : new Kind[]{Kind.DNF, Kind.MICRODNF, Kind.YUM, Kind.ZYPPER}) {
                if (found == null && !all.isEmpty() && exists(k.tool)) {
                    found = k;
                }
            }
        }
        kind = found;
        directories.clear();
    }

    static Packages of(ImageSource image) throws IOException {
        return new Packages(image);
    }

    private boolean exists(String path) {
        try {
            image.resolve(path);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    boolean hasTool(Kind k) {
        return exists(k.tool);
    }

    private String text(String path) throws IOException {
        try (Content c = image.open(image.resolve(path))) {
            return new String(c.head(MAX_DATABASE), StandardCharsets.UTF_8);
        }
    }

    private String real(String path) {
        String parent = directories.computeIfAbsent(Entry.parentOf(path), p -> {
            try {
                return image.resolve(p).path();
            } catch (IOException e) {
                return p;
            }
        });
        return Entry.child(parent, path.substring(path.lastIndexOf('/') + 1));
    }

    private void readDpkg() throws IOException {
        for (String block : text("/var/lib/dpkg/status").split("\n\n+")) {
            Map<String, String> f = fields(block);
            String name = f.get("Package");
            if (name == null || !f.getOrDefault("Status", "").endsWith(" installed")) {
                continue;
            }
            Set<String> files = new HashSet<>();
            for (String list : new String[]{name, name + ":" + f.get("Architecture")}) {
                String path = "/var/lib/dpkg/info/" + list + ".list";
                if (exists(path)) {
                    text(path).lines().filter(l -> l.startsWith("/") && l.length() > 1 && !l.equals("/."))
                            .forEach(l -> files.add(real(l)));
                }
            }
            all.put(name, new Package(name, f.getOrDefault("Version", ""), files));
        }
        requested.addAll(all.keySet());
        if (exists("/var/lib/apt/extended_states")) {
            for (String block : text("/var/lib/apt/extended_states").split("\n\n+")) {
                Map<String, String> f = fields(block);
                if ("1".equals(f.get("Auto-Installed"))) {
                    requested.remove(f.get("Package"));
                }
            }
        }
    }

    private static Map<String, String> fields(String block) {
        Map<String, String> result = new LinkedHashMap<>();
        block.lines().filter(l -> !l.startsWith(" ") && l.contains(":")).forEach(l ->
                result.put(l.substring(0, l.indexOf(':')), l.substring(l.indexOf(':') + 1).strip()));
        return result;
    }

    private void readApk() throws IOException {
        for (String block : text("/lib/apk/db/installed").split("\n\n+")) {
            String name = "";
            String version = "";
            String dir = "/";
            Set<String> files = new HashSet<>();
            for (String line : block.lines().toList()) {
                if (line.length() < 2 || line.charAt(1) != ':') {
                    continue;
                }
                String value = line.substring(2);
                switch (line.charAt(0)) {
                    case 'P' -> name = value;
                    case 'V' -> version = value;
                    case 'F' -> {
                        dir = "/" + value;
                        if (!value.isEmpty()) {
                            files.add(real(dir));
                        }
                    }
                    case 'R' -> files.add(real(Entry.child(dir, value)));
                    default -> { }
                }
            }
            if (!name.isEmpty() && !name.startsWith(".")) {
                all.put(name, new Package(name, version, files));
            }
        }
        if (exists("/etc/apk/world")) {
            text("/etc/apk/world").lines().map(l -> l.strip().replaceFirst("[=<>~@].*", ""))
                    .filter(all::containsKey).forEach(requested::add);
        }
    }

    /** The format is a database, so this needs the rpm command. Works on a copy. */
    private void readRpm(String path) throws IOException {
        Path dir = TempStore.newDirectory();
        try {
            for (Entry e : image.list(path)) {
                if (e.isFile()) {
                    try (Content c = image.open(e); OutputStream out = Files.newOutputStream(dir.resolve(e.name()))) {
                        byte[] buf = new byte[1 << 16];
                        long pos = 0;
                        for (int n; (n = c.readFully(pos, buf)) > 0; pos += n) {
                            out.write(buf, 0, n);
                        }
                    }
                }
            }
            for (String line : rpm(dir, "%{NAME}\t%{VERSION}-%{RELEASE}\n")) {
                String[] f = line.split("\t");
                if (f.length == 2 && !f[0].equals("gpg-pubkey")) {
                    all.put(f[0], new Package(f[0], f[1], new HashSet<>()));
                }
            }
            for (String line : rpm(dir, "[%{=NAME}\t%{FILENAMES}\n]")) {
                String[] f = line.split("\t", 2);
                if (f.length == 2 && f[1].startsWith("/") && all.containsKey(f[0])) {
                    all.get(f[0]).files.add(real(f[1]));
                }
            }
        } finally {
            TempStore.delete(dir);
        }
    }

    private static List<String> rpm(Path database, String format) throws IOException {
        Process p;
        try {
            p = new ProcessBuilder("rpm", "--dbpath", database.toString(), "-qa", "--qf", format)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException e) {
            return List.of(); // Not an RPM system; the packages stay unidentified
        }
        p.getOutputStream().close();
        try (InputStream in = p.getInputStream()) {
            return new ArrayList<>(new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList());
        }
    }
}
