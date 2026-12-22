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

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import dockerbrowser.compare.Comparison;
import dockerbrowser.compare.Comparison.Difference;
import dockerbrowser.compare.Comparison.Status;
import dockerbrowser.vfs.Content;
import dockerbrowser.vfs.Entry;
import dockerbrowser.vfs.ImageFile;
import dockerbrowser.vfs.ImageSource;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Writes a Dockerfile, with the files it needs, that recreates an image on top of another or from nothing. */
public final class Rebuild {

    public enum Method {
        STEPS("Recorded build steps"), PACKAGES("Install packages, copy the rest"), FILES("Copy all differences");

        private final String title;

        Method(String title) {
            this.title = title;
        }

        @Override
        public String toString() {
            return title;
        }
    }

    /** Files for the build: a tar archive, or a directory with the files themselves. */
    public record Artifact(String name, List<ImageFile> files, boolean archive) {
        public long size() {
            return files.stream().mapToLong(ImageFile::size).sum();
        }
    }

    /** @param notes what may differ from the original, or needs attention */
    public record Result(String dockerfile, List<Artifact> artifacts, List<String> notes) {
    }

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Pattern PACKAGE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9.+_-]*");
    private static final Pattern VARIABLE = Pattern.compile("(?:^|\\s)([A-Za-z_][A-Za-z0-9_.-]*)=");
    private static final int DELETIONS_PER_STEP = 1000;
    private static final int PLAIN_FILES = 100;
    private static final long PLAIN_SIZE = 10 << 20;
    /** Needed before packages can be installed. */
    private static final List<String> REPOSITORIES = List.of("/etc/apt/", "/usr/share/keyrings/",
            "/etc/apk/repositories", "/etc/apk/keys/", "/etc/yum.repos.d/", "/etc/pki/rpm-gpg/", "/etc/dnf/",
            "/etc/zypp/");
    /** Written by the package manager. */
    private static final List<String> PACKAGE_DATA = List.of("/var/lib/dpkg/", "/var/lib/apt/", "/var/cache/apt/",
            "/var/log/apt/", "/var/log/dpkg.log", "/var/cache/debconf/", "/etc/ld.so.cache", "/var/cache/ldconfig/",
            "/lib/apk/", "/usr/lib/apk/", "/etc/apk/world", "/var/cache/apk/", "/usr/lib/sysimage/", "/var/lib/rpm/",
            "/var/lib/dnf/", "/var/cache/dnf/", "/var/cache/libdnf5/", "/var/cache/yum/", "/var/lib/yum/",
            "/var/log/dnf", "/var/log/yum", "/var/cache/zypp/", "/var/log/zypp/");

    private final ImageSource image;
    /** Null to start from nothing. */
    private final ImageSource base;
    private final Method method;
    private final Consumer<String> progress;
    private final JsonObject config;
    private final JsonObject baseConfig;
    private final StringBuilder out = new StringBuilder();
    private final List<Artifact> artifacts = new ArrayList<>();
    private final Set<String> notes = new java.util.LinkedHashSet<>();
    /** What the Dockerfile has set so far. */
    private final Map<String, String> variables;
    private String user;
    private String directory;

    private Rebuild(ImageSource image, ImageSource base, Method method, Consumer<String> progress) {
        this.image = image;
        this.base = base;
        this.method = method;
        this.progress = progress;
        this.config = config(image);
        this.baseConfig = base == null ? new JsonObject() : config(base);
        this.variables = variables(baseConfig);
        this.user = text(baseConfig, "User");
        this.directory = text(baseConfig, "WorkingDir");
    }

    /** Whether the image was built on top of {@code base}, which is then its lowest layers. */
    public static boolean isBuiltOn(ImageSource image, ImageSource base) {
        List<String> ids = image.diffIds();
        List<String> lower = base.diffIds();
        return !lower.isEmpty() && lower.size() < ids.size() && ids.subList(0, lower.size()).equals(lower);
    }

    /** The methods that work, the most useful first. */
    public static List<Method> methods(ImageSource image, ImageSource base) {
        List<Method> result = new ArrayList<>();
        if (base == null || isBuiltOn(image, base)) {
            result.add(Method.STEPS);
        }
        if (base != null) {
            result.add(Method.PACKAGES);
        }
        result.add(Method.FILES);
        List<BuildStep> steps = steps(image);
        if (result.getFirst() == Method.STEPS && result.size() > 1
                && steps.stream().noneMatch(s -> s.instruction().equals("RUN") || s.instruction().equals("COPY"))) {
            result.add(result.removeFirst());
        }
        return result;
    }

    /** The base image according to the image's labels, or an empty string. */
    public static String statedBase(ImageSource image) {
        return config(image).get("Labels") instanceof JsonObject l
                ? comment(text(l, "org.opencontainers.image.base.name")) : "";
    }

    /** Interrupt the calling thread to cancel. The result reads from the images when it is saved. */
    public static Result create(ImageSource image, ImageSource base, Method method, Consumer<String> progress)
            throws IOException {
        Rebuild r = new Rebuild(image, base, method, progress);
        r.write();
        return new Result(r.out.toString(), List.copyOf(r.artifacts), List.copyOf(r.notes));
    }

    private void write() throws IOException {
        line("# Recreates " + comment(image.label()));
        line("# Written by Docker Browser: " + method.toString().toLowerCase(java.util.Locale.ROOT));
        line("FROM " + (base == null ? "scratch" : reference(base.label())));
        String system = system(image);
        if (base != null && !system.isEmpty() && !system.equals(system(base))) {
            notes.add("The image is " + system + ", but the base image is " + (system(base).isEmpty() ? "something else"
                    : system(base)) + ". Starting from " + system + " leaves fewer differences.");
        }
        switch (method) {
            case STEPS -> writeSteps();
            case PACKAGES -> writePackages();
            case FILES -> writeFiles(differences(), "Everything that differs");
        }
        writeConfiguration();
    }

    /** Distribution and version, such as "fedora 42", or an empty string. */
    private static String system(ImageSource image) {
        try (Content c = image.open(image.resolve("/etc/os-release"))) {
            Map<String, String> values = new HashMap<>();
            new String(c.head(1 << 16), java.nio.charset.StandardCharsets.UTF_8).lines().filter(l -> l.contains("="))
                    .forEach(l -> values.put(l.substring(0, l.indexOf('=')),
                            l.substring(l.indexOf('=') + 1).replace("\"", "").replace("'", "").strip()));
            return comment(values.getOrDefault("ID", "") + " " + values.getOrDefault("VERSION_ID", ""));
        } catch (IOException e) {
            return "";
        }
    }

    /** The name to use after FROM; labels start with where the image was read. */
    static String reference(String label) {
        return comment(label.replaceFirst("^(docker|podman|registry):", ""));
    }

    // ---- Recorded steps ----

    private static List<BuildStep> steps(ImageSource image) {
        String shell = strings(config(image).get("Shell")).stream().collect(Collectors.joining(" "));
        List<BuildStep> result = new ArrayList<>();
        if (parsed(image).get("history") instanceof JsonArray history) {
            for (JsonElement h : history) {
                JsonObject o = h.getAsJsonObject();
                boolean empty = o.get("empty_layer") instanceof JsonPrimitive p && p.getAsBoolean();
                result.add(BuildStep.parse(text(o, "created_by"), empty, shell));
            }
        }
        return result;
    }

    private void writeSteps() throws IOException {
        List<BuildStep> steps = steps(image);
        int layer = 0;
        int next = 0;
        if (base != null) {
            for (; next < steps.size() && layer < base.layerCount(); next++) {
                layer += steps.get(next).emptyLayer() ? 0 : 1;
            }
            layer = base.layerCount();
            // The rest of the base image's steps only set what is in its configuration already
            List<BuildStep> below = steps(base);
            while (next < below.size() && next < steps.size() && steps.get(next).emptyLayer()
                    && steps.get(next).recorded().equals(below.get(next).recorded())) {
                next++;
            }
        }
        boolean reran = false;
        for (; next < steps.size(); next++) {
            BuildStep step = steps.get(next);
            checkCancelled();
            if (!step.emptyLayer() && ++layer > image.layerCount()) {
                break;
            }
            switch (step.instruction()) {
                case "RUN" -> {
                    writeRun(step);
                    reran = true;
                }
                case "ENV" -> writeRecordedVariables(step);
                case "ARG" -> { } // Written with the steps that use it
                case "USER" -> setUser(step.text());
                case "WORKDIR" -> setDirectory(step.text());
                default -> {
                    if (!step.emptyLayer()) {
                        writeLayer(layer, step);
                    }
                }
            }
        }
        for (layer++; layer <= image.layerCount(); layer++) {
            writeLayer(layer, null); // Not in the history
        }
        if (reran) {
            notes.add("RUN steps are executed again. What they download may have changed or disappeared since.");
            notes.add("Secrets and files mounted during the original build are not recorded, so steps that used them"
                    + " fail. In that case, use one of the other methods.");
        }
    }

    private void writeRun(BuildStep step) {
        line("");
        for (String a : step.arguments()) {
            int i = a.indexOf('=');
            line("ARG " + a.substring(0, i) + "=" + quote(a.substring(i + 1)));
        }
        if (!step.shell().equals("/bin/sh -c")) {
            List<String> command = new ArrayList<>(List.of(step.shell().split(" ")));
            command.add(step.text());
            line("RUN " + GSON.toJson(command));
        } else if (step.text().contains("\n")) {
            String end = "END_OF_STEP";
            while (step.text().contains(end)) {
                end += "_";
            }
            line("RUN <<'" + end + "'\n" + step.text() + "\n" + end);
            notes.add("Steps of several lines (RUN <<...) need BuildKit or a recent Podman.");
        } else {
            line("RUN " + wrap(step.text()));
        }
    }

    /**
     * Restores the line breaks, which were recorded as the indentation that followed them. No whitespace is lost, as
     * it may be inside quotes.
     */
    static String wrap(String command) {
        return command.replaceAll("(?<![\\\\\\s])(\\s)(\\s+)(?![\\s#])", "$1\\\\\n$2");
    }

    private void writeRecordedVariables(BuildStep step) {
        Map<String, String> last = variables(config);
        Map<String, String> set = new LinkedHashMap<>();
        VARIABLE.matcher(step.text().replaceFirst("^(\\S+) (?!.*=)", "$1=")).results().map(m -> m.group(1))
                .filter(last::containsKey).forEach(k -> set.put(k, last.get(k)));
        writeVariables(set);
    }

    private void writeLayer(int layer, BuildStep step) throws IOException {
        progress.accept("Reading layer " + layer);
        List<String> gone = new ArrayList<>();
        List<ImageFile> files = new ArrayList<>();
        for (ImageFile f : image.layerFiles(layer)) {
            String name = f.path().substring(f.path().lastIndexOf('/') + 1);
            if (name.equals(".wh..wh..opq")) {
                gone.add(Entry.parentOf(f.path()));
            } else if (name.startsWith(".wh.") && !name.startsWith(".wh..wh.")) {
                gone.add(Entry.child(Entry.parentOf(f.path()), name.substring(4)));
            } else if (!name.startsWith(".wh.") && !f.path().equals("/")) {
                files.add(f);
            }
        }
        line("");
        String recorded = step == null || step.recorded().isBlank() ? "not recorded" : comment(step.recorded());
        line("# Layer " + layer + ": " + (recorded.length() > 200 ? recorded.substring(0, 200) + "..." : recorded));
        if (step == null || step.instruction().isEmpty()) {
            notes.add("Layer " + layer + " was not made by a known Dockerfile instruction, so its files are copied.");
        }
        delete(gone);
        copy(files, "layer-" + layer);
    }

    // ---- Differences ----

    /** @param replaced paths to delete before copying, as they change from file to directory or the like */
    private record Changes(List<ImageFile> files, List<String> replaced, List<String> deleted) {
    }

    private Changes differences() throws IOException {
        Changes c = new Changes(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        if (base == null) {
            for (Entry e : image.list("/")) {
                collect(e, c.files);
            }
            return c;
        }
        for (Difference d : Comparison.run(base, "/", image, "/", dir -> progress.accept("Comparing " + dir))
                .differences()) {
            if (d.status() == Status.ERROR) {
                throw new IOException("Could not compare /" + d.path() + ": " + d.detail());
            }
            if (d.right() == null) {
                c.deleted.add(d.left().path());
            } else if (d.left() == null || d.left().type() != d.right().type()) {
                if (d.left() != null) {
                    c.replaced.add(d.left().path());
                }
                collect(d.right(), c.files);
            } else {
                add(d.right(), c.files);
            }
        }
        return c;
    }

    private void collect(Entry e, List<ImageFile> to) throws IOException {
        checkCancelled();
        add(e, to);
        if (e.isDirectory()) {
            for (Entry child : image.list(e.path())) {
                collect(child, to);
            }
        }
    }

    private void add(Entry e, List<ImageFile> to) {
        ImageFile f = image.file(e);
        if (f == null) {
            notes.add("Not copied, as it is a device or has no data: " + comment(e.path()));
        } else {
            to.add(f);
        }
    }

    private void writeFiles(Changes c, String title) throws IOException {
        if (c.files.isEmpty() && c.replaced.isEmpty() && c.deleted.isEmpty()) {
            return;
        }
        line("");
        line("# " + title);
        delete(c.replaced);
        copy(c.files, "files");
        delete(c.deleted);
    }

    // ---- Packages ----

    private void writePackages() throws IOException {
        progress.accept("Reading packages");
        Packages before = Packages.of(base);
        Packages now = Packages.of(image);
        Changes c = differences();
        if (now.kind == null || before.kind != now.kind || !before.hasTool(now.kind)) {
            notes.add("No packages were identified: " + (now.all.isEmpty()
                    ? "the image has no package database that can be read here (RPM needs the rpm command)."
                    : "the base image does not have the same package manager."));
            writeFiles(c, "Everything that differs");
            return;
        }
        Map<String, Packages.Package> changed = new TreeMap<>();
        now.all.forEach((name, p) -> {
            Packages.Package old = before.all.get(name);
            if ((old == null || !old.version().equals(p.version())) && PACKAGE_NAME.matcher(name).matches()) {
                changed.put(name, p);
            }
        });
        Set<String> owned = new HashSet<>();
        for (Packages.Package p : changed.values()) {
            owned.addAll(p.files());
            Packages.Package old = before.all.get(p.name());
            if (old != null) {
                owned.addAll(old.files());
            }
        }
        // Dependencies are left to the package manager, unless it is not known which those are
        Set<String> names = new TreeSet<>(changed.keySet());
        names.retainAll(now.requested);
        boolean all = names.isEmpty();
        if (all) {
            names.addAll(changed.keySet());
        }

        List<ImageFile> first = new ArrayList<>();
        List<ImageFile> rest = new ArrayList<>();
        for (ImageFile f : c.files) {
            if (startsWith(f.path(), REPOSITORIES)) {
                first.add(f);
            } else if (!startsWith(f.path(), PACKAGE_DATA)
                    && (!owned.contains(f.path()) || f.path().startsWith("/etc/")
                    || f.type() == TarConstants.LF_DIR)) {
                // Even from a package, configuration may have been edited, and directories opened to other users
                rest.add(f);
            }
        }
        if (changed.isEmpty()) {
            notes.add("The image has the same packages as the base image.");
        } else {
            if (!first.isEmpty()) {
                line("");
                line("# Package repositories");
                copy(first, "repositories");
                first = List.of();
            }
            line("");
            line("# " + changed.size() + " packages were added or updated"
                    + (all || names.size() == changed.size() ? "" : ", of which these were asked for")
                    + ". Versions in the image:");
            for (String n : names) {
                line("#   " + n + " " + comment(changed.get(n).version()));
            }
            line("RUN " + now.kind.install(names.stream().map(n -> " \\\n        " + n).collect(Collectors.joining())));
            notes.add("Packages are installed in their current version, which may be newer than in the image.");
            notes.add("Files that belong to a package are not copied, except in /etc. If the image has changed others,"
                    + " a comparison of the result shows them.");
        }
        long removed = before.all.keySet().stream().filter(n -> !now.all.containsKey(n)).count();
        if (removed > 0) {
            notes.add(removed + " packages of the base image were removed. Their files are deleted, but the package"
                    + " manager will still list them.");
        }
        rest.addAll(first);
        List<String> deleted = c.deleted.stream()
                .filter(p -> !owned.contains(p) && !startsWith(p, PACKAGE_DATA)).toList();
        writeFiles(new Changes(rest, c.replaced.stream().filter(p -> !owned.contains(p)).toList(), deleted),
                "Not from a package");
    }

    private static boolean startsWith(String path, List<String> prefixes) {
        return prefixes.stream().anyMatch(p -> path.startsWith(p) || p.equals(path + "/"));
    }

    // ---- Files ----

    private void delete(List<String> paths) {
        if (paths.isEmpty()) {
            return;
        }
        asRoot();
        for (int i = 0; i < paths.size(); i += DELETIONS_PER_STEP) {
            // Without a shell, so that no name needs quoting
            line("RUN [\"rm\", \"-rf\", \"--\", \\\n    " + paths.subList(i, Math.min(paths.size(), i + DELETIONS_PER_STEP))
                    .stream().map(GSON::toJson).collect(Collectors.joining(", \\\n    ")) + "]");
        }
        notes.add("Deleting files needs the rm command in the image.");
    }

    private void copy(List<ImageFile> files, String name) {
        if (files.isEmpty()) {
            return;
        }
        List<ImageFile> listed = files.stream().filter(f -> f.type() != TarConstants.LF_DIR).toList();
        for (ImageFile f : listed.subList(0, Math.min(10, listed.size()))) {
            line("#   " + comment(f.path()));
        }
        if (listed.size() > 10) {
            line(String.format("#   and %,d more", listed.size() - 10));
        }
        boolean archive = !isPlain(files);
        Artifact a = new Artifact(archive ? name + ".tar" : name, files, archive);
        artifacts.add(a);
        // An archive keeps owners, permissions and links; ADD unpacks it
        line(archive ? "ADD " + a.name + " /" : "COPY " + a.name + "/ /");
    }

    /** Whether copying the files themselves gives the same result as an archive, which is harder to edit. */
    private boolean isPlain(List<ImageFile> files) {
        if (files.size() > PLAIN_FILES || files.stream().mapToLong(ImageFile::size).sum() > PLAIN_SIZE
                || files.stream().noneMatch(f -> f.type() == TarConstants.LF_NORMAL)) {
            return false;
        }
        Map<String, Boolean> directories = new HashMap<>();
        for (ImageFile f : files) {
            boolean plain = f.user() == 0 && f.group() == 0 && f.attributes().isEmpty()
                    && (f.type() == TarConstants.LF_NORMAL && (f.mode() == 0644 || f.mode() == 0755)
                    || f.type() == TarConstants.LF_DIR && f.mode() == 0755);
            if (!plain) {
                return false;
            }
            // COPY also sets the permissions of directories that exist already
            for (String d = Entry.parentOf(f.path()); !d.equals("/"); d = Entry.parentOf(d)) {
                if (!directories.computeIfAbsent(d, p -> {
                    try {
                        Entry e = image.resolve(p);
                        return e.path().equals(p) && e.mode() == 0755 && e.owner().equals("0:0");
                    } catch (IOException e) {
                        return false;
                    }
                })) {
                    return false;
                }
            }
        }
        return true;
    }

    // ---- Configuration ----

    private void asRoot() {
        if (!user.isEmpty() && !user.equals("0") && !user.equals("root") && !user.startsWith("0:")) {
            setUser("0");
        }
    }

    private void setUser(String name) {
        if (!name.equals(user)) {
            user = name;
            line("USER " + comment(name));
        }
    }

    private void setDirectory(String path) {
        directory = path;
        line("WORKDIR " + comment(path));
    }

    private void writeVariables(Map<String, String> set) {
        set.forEach((k, v) -> {
            if (!v.equals(variables.put(k, v))) {
                line("ENV " + comment(k) + "=" + quote(v));
            }
        });
    }

    private void writeConfiguration() {
        line("");
        Map<String, String> wanted = variables(config);
        writeVariables(wanted);
        for (String k : variables.keySet()) {
            if (!wanted.containsKey(k)) {
                notes.add("The variable " + comment(k) + " of the base image cannot be removed.");
            }
        }
        JsonObject labels = object(config, "Labels");
        JsonObject baseLabels = object(baseConfig, "Labels");
        for (String k : labels.keySet()) {
            if (!labels.get(k).equals(baseLabels.get(k))) {
                line("LABEL " + quote(k) + "=" + quote(text(labels, k)));
            }
        }
        for (String[] f : new String[][]{{"ExposedPorts", "EXPOSE"}, {"Volumes", "VOLUME"}}) {
            Set<String> values = new TreeSet<>(object(config, f[0]).keySet());
            values.removeAll(object(baseConfig, f[0]).keySet());
            if (!values.isEmpty()) {
                line(f[1] + " " + (f[1].equals("VOLUME") ? GSON.toJson(values) : comment(String.join(" ", values))));
            }
        }
        String dir = text(config, "WorkingDir");
        if (!(dir.isEmpty() ? "/" : dir).equals(directory.isEmpty() ? "/" : directory)) {
            setDirectory(dir.isEmpty() ? "/" : dir);
        }
        String name = text(config, "User");
        if (!name.equals(user)) {
            setUser(name.isEmpty() ? "0" : name);
        }
        if (!text(config, "StopSignal").equals(text(baseConfig, "StopSignal"))) {
            line("STOPSIGNAL " + comment(text(config, "StopSignal")));
        }
        writeList("Shell", "SHELL");
        writeHealthcheck();
        for (String s : strings(config.get("OnBuild"))) {
            line("ONBUILD " + comment(s));
        }
        List<String> entrypoint = strings(config.get("Entrypoint"));
        List<String> command = strings(config.get("Cmd"));
        boolean newEntrypoint = !entrypoint.equals(strings(baseConfig.get("Entrypoint")));
        if (newEntrypoint) {
            line("ENTRYPOINT " + GSON.toJson(entrypoint));
        }
        // A new entrypoint clears the command of the base image
        if (newEntrypoint ? !command.isEmpty() : !command.equals(strings(baseConfig.get("Cmd")))) {
            line("CMD " + GSON.toJson(command));
        }
    }

    private void writeList(String field, String instruction) {
        List<String> value = strings(config.get(field));
        if (!value.isEmpty() && !value.equals(strings(baseConfig.get(field)))) {
            line(instruction + " " + GSON.toJson(value));
        }
    }

    private void writeHealthcheck() {
        JsonObject h = object(config, "Healthcheck");
        List<String> test = strings(h.get("Test"));
        if (h.equals(object(baseConfig, "Healthcheck")) || test.isEmpty()) {
            return;
        }
        if (test.getFirst().equals("NONE")) {
            line("HEALTHCHECK NONE");
            return;
        }
        StringBuilder s = new StringBuilder("HEALTHCHECK");
        for (String[] f : new String[][]{{"Interval", "interval"}, {"Timeout", "timeout"},
                {"StartPeriod", "start-period"}, {"StartInterval", "start-interval"}}) {
            if (h.get(f[0]) instanceof JsonPrimitive p && p.getAsLong() > 0) {
                s.append(" --").append(f[1]).append('=').append(p.getAsLong() / 1_000_000).append("ms");
            }
        }
        if (h.get("Retries") instanceof JsonPrimitive p && p.getAsInt() > 0) {
            s.append(" --retries=").append(p.getAsInt());
        }
        List<String> command = test.subList(1, test.size());
        line(s + " CMD " + (test.getFirst().equals("CMD-SHELL") ? comment(String.join(" ", command))
                : GSON.toJson(command)));
    }

    private static JsonObject parsed(ImageSource image) {
        return JsonParser.parseString(image.config()).getAsJsonObject();
    }

    private static JsonObject config(ImageSource image) {
        return object(parsed(image), "config");
    }

    private static JsonObject object(JsonObject o, String name) {
        return o.get(name) instanceof JsonObject x ? x : new JsonObject();
    }

    private static String text(JsonObject o, String name) {
        return o.get(name) instanceof JsonPrimitive p ? p.getAsString() : "";
    }

    private static List<String> strings(JsonElement e) {
        return e instanceof JsonArray a ? a.asList().stream().map(JsonElement::getAsString).toList() : List.of();
    }

    private static Map<String, String> variables(JsonObject config) {
        Map<String, String> result = new LinkedHashMap<>();
        for (String s : strings(config.get("Env"))) {
            int i = s.indexOf('=');
            if (i > 0) {
                result.put(s.substring(0, i), s.substring(i + 1));
            }
        }
        return result;
    }

    // ---- Text ----

    private void line(String s) {
        out.append(s).append('\n');
    }

    /** Keeps text on its line, so that nothing in an image can add instructions. */
    private static String comment(String s) {
        return s.replaceAll("\\p{Cntrl}+", " ").strip();
    }

    private String quote(String s) {
        if (s.contains("\n")) {
            notes.add("Line breaks in variables and labels are replaced by spaces.");
        }
        return '"' + s.replaceAll("\\p{Cntrl}+", " ").replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$")
                + '"';
    }

    private static void checkCancelled() throws IOException {
        if (Thread.interrupted()) {
            throw new InterruptedIOException("Cancelled");
        }
    }

    // ---- Saving ----

    /** Writes everything to a directory that must not exist yet. */
    public static void save(Result r, Path dir, Consumer<String> progress) throws IOException {
        Files.createDirectory(dir);
        for (Artifact a : r.artifacts) {
            progress.accept("Writing " + a.name);
            if (a.archive) {
                writeArchive(a.files, dir.resolve(a.name));
            } else {
                writePlain(a.files, Files.createDirectory(dir.resolve(a.name)));
            }
        }
        Files.writeString(dir.resolve("Dockerfile"), r.dockerfile); // Last, as a sign that all is there
    }

    private static void writeArchive(Collection<ImageFile> files, Path to) throws IOException {
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(
                new BufferedOutputStream(Files.newOutputStream(to), 1 << 16), "UTF-8")) {
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX);
            tar.setAddPaxHeadersForNonAsciiNames(true);
            for (ImageFile f : files) {
                checkCancelled();
                String name = f.path().substring(1);
                TarArchiveEntry e = new TarArchiveEntry(f.type() == TarConstants.LF_DIR ? name + "/" : name, f.type());
                e.setMode(f.mode());
                e.setUserId(f.user());
                e.setGroupId(f.group());
                e.setModTime(java.nio.file.attribute.FileTime.from(
                        f.modified().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)));
                if (f.link() != null) {
                    e.setLinkName(f.type() == TarConstants.LF_LINK ? f.link().substring(1) : f.link());
                }
                e.setDevMajor(f.deviceMajor());
                e.setDevMinor(f.deviceMinor());
                f.attributes().forEach(e::addPaxHeader);
                e.setSize(f.data() == null ? 0 : f.size());
                tar.putArchiveEntry(e);
                transfer(f, tar);
                tar.closeArchiveEntry();
            }
        }
    }

    private static void writePlain(Collection<ImageFile> files, Path root) throws IOException {
        for (ImageFile f : files) {
            checkCancelled();
            Path to = root.resolve(f.path().substring(1)).normalize();
            if (!to.startsWith(root)) {
                throw new IOException("Unsafe path in image: " + f.path());
            }
            Files.createDirectories(f.type() == TarConstants.LF_DIR ? to : to.getParent());
            if (f.type() != TarConstants.LF_DIR) {
                try (OutputStream o = Files.newOutputStream(to)) {
                    transfer(f, o);
                }
                permit(to, f.mode() == 0755);
            }
            for (Path d = f.type() == TarConstants.LF_DIR ? to : to.getParent(); d.startsWith(root); d = d.getParent()) {
                permit(d, true);
            }
        }
    }

    /** COPY takes permissions from here, so they must not depend on the umask. */
    private static void permit(Path p, boolean executable) throws IOException {
        if (p.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.setPosixFilePermissions(p, PosixFilePermissions.fromString(executable ? "rwxr-xr-x" : "rw-r--r--"));
        }
    }

    private static void transfer(ImageFile f, OutputStream to) throws IOException {
        if (f.data() == null) {
            return;
        }
        try (Content c = f.data().open()) {
            byte[] buf = new byte[1 << 16];
            long pos = 0;
            for (int n; (n = c.readFully(pos, buf)) > 0; pos += n) {
                to.write(buf, 0, n);
            }
        }
    }
}
