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

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;
import org.apache.commons.compress.archivers.tar.TarFile;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorInputStream;

import java.io.BufferedInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.LongConsumer;

/**
 * The merged file tree of an image, read from the output of {@code docker save} / {@code podman save}.
 * Layers are kept on disk as plain tar files; file content is read straight from its offset in there.
 */
public final class ImageSource extends FileSource {

    private static final int MAX_LINKS = 40;

    /** Where file data lives on disk. */
    private record Data(Path file, long offset, long size, String key) {
    }

    /**
     * Summary of one layer.
     *
     * @param size      total size of the files in the layer
     * @param imageSize total size of this and all lower layers
     * @param added     number of files, not counting directories; likewise for changed and removed
     */
    public record LayerInfo(int number, String command, Instant created, long size, long imageSize,
                            int added, int changed, int removed) {

        /** The build step on one line, without the wrapping that docker adds. */
        public String shortCommand() {
            return command.replaceAll("\\s+", " ").strip()
                    .replaceFirst("^(RUN )?(\\|\\d+ .*?)?/bin/sh -c (#\\(nop\\) *)?", "")
                    .replaceFirst(" # buildkit$", "");
        }
    }

    /** A file or link that a later layer replaced or deleted. Its data is still in the image. */
    public static final class OldVersion {
        private final Entry entry;
        private final Data data;
        private final int endedBy;
        private final boolean deleted;

        private OldVersion(Node node, int endedBy, boolean deleted) {
            this.entry = node.entry;
            this.data = node.data;
            this.endedBy = endedBy;
            this.deleted = deleted;
        }

        public Entry entry() {
            return entry;
        }

        /** The layer that replaced or deleted it. */
        public int endedBy() {
            return endedBy;
        }

        public boolean deleted() {
            return deleted;
        }
    }

    /** A build step from the image history that created a layer. */
    private record Step(String command, Instant created) {
    }

    /** Counts what a layer does while it is merged. */
    private static final class Changes {
        long size;
        int added;
        int changed;
        int removed;
        /** Files of lower layers that are no longer in the tree. */
        final List<Node> ended = new ArrayList<>();
    }

    private static final class Node {
        Entry entry;
        /** Layers that provide this or anything below it; filled in at the end. */
        final BitSet layers = new BitSet();
        Data data;
        Map<String, String> attributes = Map.of();
        final Map<String, Node> children = new TreeMap<>();

        Node(Entry entry) {
            this.entry = entry;
        }
    }

    private final String label;
    private final Path dir;
    private final Node root = new Node(directory("/", 0));
    private final List<LayerInfo> layers = new ArrayList<>();
    private final List<OldVersion> oldVersions = new ArrayList<>();
    /** Data used by the final version of a file. */
    private final Set<Data> current = new HashSet<>();
    private String config = "{}";
    private List<Path> layerFiles = List.of();
    private List<String> diffIds = List.of();
    private String platform = "";

    private ImageSource(String label, Path dir) {
        this.label = label;
        this.dir = dir;
    }

    /** Reads a docker-archive. Progress is reported in bytes read. */
    public static ImageSource read(InputStream archive, String label, LongConsumer progress) throws IOException {
        ImageSource source = new ImageSource(label, TempStore.newDirectory());
        try {
            source.load(new CountingStream(archive, progress));
            return source;
        } catch (IOException | RuntimeException | Error e) {
            source.dispose();
            throw e;
        }
    }

    /** A layer that is still to be fetched, compressed or not. */
    public interface Layer {
        InputStream open() throws IOException;
    }

    /** Reads an image whose layers come separately. Progress is reported in bytes read. */
    public static ImageSource read(String label, String config, List<Layer> layers, LongConsumer progress)
            throws IOException {
        ImageSource source = new ImageSource(label, TempStore.newDirectory());
        try {
            List<Path> files = new ArrayList<>();
            long done = 0;
            for (Layer layer : layers) {
                long before = done;
                try (CountingStream in = new CountingStream(layer.open(), n -> progress.accept(before + n))) {
                    Path file = source.dir.resolve("blob-" + files.size());
                    Files.copy(decompressed(in), file);
                    in.transferTo(java.io.OutputStream.nullOutputStream()); // To the end, where digests are checked
                    files.add(file);
                    done += in.count;
                }
            }
            source.build(JsonParser.parseString(config).getAsJsonObject(), files);
            return source;
        } catch (IOException | RuntimeException | Error e) {
            source.dispose();
            throw e;
        }
    }

    // ---- FileSource ----

    @Override
    public String label() {
        return label;
    }

    @Override
    public boolean isImage() {
        return true;
    }

    @Override
    public Entry resolve(String path) throws IOException {
        return require(path).entry;
    }

    @Override
    public List<Entry> list(String path) throws IOException {
        Node node = require(path);
        if (!node.entry.isDirectory()) {
            throw new IOException("Not a directory: " + path);
        }
        return node.children.values().stream().map(n -> n.entry).toList();
    }

    @Override
    public Content open(Entry entry) throws IOException {
        Node node = require(entry.path());
        return open(node.entry, node.data);
    }

    private static Content open(Entry entry, Data data) throws IOException {
        if (!entry.isFile()) {
            throw new IOException("Not a regular file: " + entry.path());
        }
        if (data == null) {
            throw new IOException("The image has no data for " + entry.path() + " (broken hard link)");
        }
        return Content.ofFile(data.file, data.offset, data.size);
    }

    @Override
    public String contentKey(Entry entry) {
        Node node = find(entry.path(), false);
        return node == null || node.data == null ? null : node.data.key;
    }

    @Override
    protected void dispose() {
        TempStore.delete(dir);
    }

    /** Image configuration (environment, entrypoint, history, ...) as formatted JSON. */
    public String config() {
        return config;
    }

    public int layerCount() {
        return layers.size();
    }

    /** The build step that created a 1-based layer, or an empty string if the image does not tell. */
    public String layerCommand(int layer) {
        return layer < 1 || layer > layers.size() ? "" : layers.get(layer - 1).command();
    }

    /** Replaced and deleted files at or below a path, ordered by path and layer. */
    public List<OldVersion> oldVersions(String path) {
        String prefix = path.endsWith("/") ? path : path + "/";
        return oldVersions.stream()
                .filter(v -> v.entry.path().equals(path) || v.entry.path().startsWith(prefix)).toList();
    }

    /** Bytes that old versions occupy, not counting data that a hard link still uses. */
    public long spaceOf(List<OldVersion> versions) {
        return versions.stream().map(v -> v.data).filter(d -> d != null && !current.contains(d)).distinct()
                .mapToLong(Data::size).sum();
    }

    public Content open(OldVersion version) throws IOException {
        return open(version.entry, version.data);
    }

    /** Opens the file that took the place of an old version, which may be an old version itself by now. */
    public Content openReplacement(OldVersion version) throws IOException {
        String path = version.entry.path();
        for (OldVersion v : oldVersions) {
            if (v.entry.path().equals(path) && v.entry.layer() == version.endedBy) {
                return open(v.entry, v.data);
            }
        }
        Node node = at(path);
        if (node == null) {
            throw new IOException("There is no replacement for " + path);
        }
        return open(node.entry, node.data);
    }

    /** All layers, lowest first. */
    public List<LayerInfo> layers() {
        return List.copyOf(layers);
    }

    /** For example linux/amd64. */
    public String platform() {
        return platform;
    }

    /** Whether the final version of an entry, or of anything below it, comes from a 1-based layer. */
    public boolean isFromLayer(Entry entry, int layer) {
        Node node = find(entry.path(), false);
        return node != null && node.layers.get(layer);
    }

    /** Identifies each layer's content, lowest first; empty if the image does not tell. */
    public List<String> diffIds() {
        return diffIds;
    }

    /**
     * All that a 1-based layer contains, including what later layers replaced or removed, and with the
     * {@code .wh.} files that stand for removals.
     */
    public List<ImageFile> layerFiles(int layer) throws IOException {
        Path file = layerFiles.get(layer - 1);
        List<ImageFile> result = new ArrayList<>();
        try (TarFile tar = new TarFile(file.toFile(), "UTF-8")) {
            for (TarArchiveEntry e : tar.getEntries()) {
                boolean data = e.isFile() && !e.isLink() && !e.isSymbolicLink() && !e.isCharacterDevice()
                        && !e.isBlockDevice() && !e.isFIFO();
                long size = data ? e.isSparse() ? e.getRealSize() : e.getSize() : 0;
                byte type = e.isDirectory() ? TarConstants.LF_DIR : data ? TarConstants.LF_NORMAL : e.getLinkFlag();
                result.add(new ImageFile(normalize(e.getName()), type, e.getMode() & 07777, e.getLongUserId(),
                        e.getLongGroupId(), e.getModTime().toInstant(), size,
                        e.isLink() ? normalize(e.getLinkName()) : e.isSymbolicLink() ? e.getLinkName() : null,
                        e.getDevMajor(), e.getDevMinor(), attributes(e), !data ? null
                        : e.isSparse() ? () -> sparse(file, e.getName(), size)
                        : () -> Content.ofFile(file, e.getDataOffset(), size)));
            }
        }
        return result;
    }

    private Content sparse(Path layer, String name, long size) throws IOException {
        Path expanded = Files.createTempFile(dir, "sparse-", "");
        try (TarFile tar = new TarFile(layer.toFile(), "UTF-8")) {
            for (TarArchiveEntry e : tar.getEntries()) {
                if (e.getName().equals(name)) {
                    try (InputStream in = tar.getInputStream(e)) {
                        Files.copy(in, expanded, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        }
        return Content.ofFile(expanded, 0, size);
    }

    /** An entry with what is needed to recreate it, or null for devices and files without data. */
    public ImageFile file(Entry entry) {
        Node node = at(entry.path());
        if (node == null || entry.type() == Entry.Type.OTHER || entry.isFile() && node.data == null) {
            return null;
        }
        String[] owner = entry.owner().split(":");
        Data data = entry.isFile() ? node.data : null;
        return new ImageFile(entry.path(), switch (entry.type()) {
            case DIRECTORY -> TarConstants.LF_DIR;
            case SYMLINK -> TarConstants.LF_SYMLINK;
            default -> TarConstants.LF_NORMAL;
        }, entry.mode(), Long.parseLong(owner[0]), Long.parseLong(owner[1]), entry.modified(),
                data == null ? 0 : data.size, entry.linkTarget(), 0, 0, node.attributes,
                data == null ? null : () -> open(entry, data));
    }

    /** File capabilities and user attributes. Labels of the computer that built the image are left out. */
    private static Map<String, String> attributes(TarArchiveEntry e) {
        Map<String, String> result = new TreeMap<>();
        e.getExtraPaxHeaders().forEach((k, v) -> {
            // Values are binary but were decoded as text; better none than a wrong one
            if ((k.equals("SCHILY.xattr.security.capability") || k.startsWith("SCHILY.xattr.user."))
                    && v.indexOf('\uFFFD') < 0) {
                result.put(k, v);
            }
        });
        return result.isEmpty() ? Map.of() : result;
    }

    // ---- Reading the outer archive ----

    private void load(InputStream in) throws IOException {
        Map<String, Path> blobs = new HashMap<>();
        Map<String, String> links = new HashMap<>();
        TarArchiveInputStream tar = new TarArchiveInputStream(in, "UTF-8");
        TarArchiveEntry e;
        while ((e = tar.getNextEntry()) != null) {
            String name = normalize(e.getName());
            if (e.isSymbolicLink()) {
                links.put(name, normalize(Entry.child(Entry.parentOf(name), e.getLinkName())));
            } else if (e.isLink()) {
                links.put(name, normalize(e.getLinkName()));
            } else if (e.isFile()) {
                Path file = dir.resolve("blob-" + blobs.size());
                Files.copy(decompressed(tar), file);
                blobs.put(name, file);
            }
        }

        Path manifestFile = blobs.get("/manifest.json");
        if (manifestFile == null) {
            throw new IOException("Not a docker image archive: manifest.json is missing");
        }
        JsonObject manifest = JsonParser.parseString(Files.readString(manifestFile))
                .getAsJsonArray().get(0).getAsJsonObject();
        JsonObject cfg = JsonParser.parseString(Files.readString(
                blob(blobs, links, manifest.get("Config").getAsString()))).getAsJsonObject();
        List<Path> layers = new ArrayList<>();
        for (JsonElement layer : manifest.getAsJsonArray("Layers")) {
            layers.add(blob(blobs, links, layer.getAsString()));
        }
        build(cfg, layers);
    }

    private void build(JsonObject cfg, List<Path> files) throws IOException {
        config = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(cfg);
        JsonElement rootfs = cfg.get("rootfs");
        JsonArray diffIds = rootfs == null ? null : rootfs.getAsJsonObject().getAsJsonArray("diff_ids");
        List<Step> steps = layerHistory(cfg);
        layerFiles = List.copyOf(files);
        this.diffIds = diffIds == null ? List.of() : diffIds.asList().stream().map(JsonElement::getAsString).toList();
        platform = text(cfg, "os") + "/" + text(cfg, "architecture");
        long total = 0;
        for (int i = 0; i < files.size(); i++) {
            String diffId = diffIds != null && i < diffIds.size() ? diffIds.get(i).getAsString() : null;
            Changes c = new Changes();
            addLayer(files.get(i), i + 1, diffId, c);
            total += c.size;
            Step step = i < steps.size() ? steps.get(i) : new Step("", Instant.EPOCH);
            layers.add(new LayerInfo(i + 1, step.command, step.created, c.size, total, c.added, c.changed, c.removed));
        }
        collectLayers(root);
        oldVersions.sort(Comparator.comparing((OldVersion v) -> v.entry.path()).thenComparing(v -> v.entry.layer()));
    }

    private void collectLayers(Node node) {
        node.layers.set(node.entry.layer());
        if (node.data != null) {
            current.add(node.data);
        }
        for (Node child : node.children.values()) {
            collectLayers(child);
            node.layers.or(child.layers);
        }
    }

    private static String text(JsonObject o, String name) {
        return o.get(name) instanceof JsonPrimitive p ? p.getAsString() : "";
    }

    private static List<Step> layerHistory(JsonObject cfg) {
        List<Step> steps = new ArrayList<>();
        if (cfg.get("history") instanceof JsonArray history) {
            for (JsonElement h : history) {
                JsonObject step = h.getAsJsonObject();
                if (!step.has("empty_layer") || !step.get("empty_layer").getAsBoolean()) {
                    Instant created;
                    try {
                        created = OffsetDateTime.parse(text(step, "created")).toInstant();
                    } catch (DateTimeParseException e) {
                        created = Instant.EPOCH;
                    }
                    steps.add(new Step(text(step, "created_by"), created));
                }
            }
        }
        return steps;
    }

    private static Path blob(Map<String, Path> blobs, Map<String, String> links, String name) throws IOException {
        String n = normalize(name);
        for (int i = 0; i < MAX_LINKS && links.containsKey(n); i++) {
            n = links.get(n);
        }
        Path file = blobs.get(n);
        if (file == null) {
            throw new IOException("Incomplete image archive: " + name + " is missing");
        }
        return file;
    }

    /** Layers may be stored plain, gzipped or zstd-compressed, regardless of their name. */
    private static InputStream decompressed(InputStream raw) throws IOException {
        BufferedInputStream in = new BufferedInputStream(raw, 1 << 16);
        in.mark(4);
        byte[] m = in.readNBytes(4);
        in.reset();
        if (m.length == 4) {
            if ((m[0] & 0xff) == 0x1f && (m[1] & 0xff) == 0x8b) {
                return new GzipCompressorInputStream(in, true);
            }
            if ((m[0] & 0xff) == 0x28 && (m[1] & 0xff) == 0xb5 && (m[2] & 0xff) == 0x2f && (m[3] & 0xff) == 0xfd) {
                return new ZstdCompressorInputStream(in);
            }
        }
        return in;
    }

    // ---- Merging layers ----

    private void addLayer(Path file, int layer, String diffId, Changes changes) throws IOException {
        try (TarFile tar = new TarFile(file.toFile(), "UTF-8")) {
            List<TarArchiveEntry> entries = tar.getEntries();
            // Whiteouts only hide lower layers, so handle them all before adding anything
            for (TarArchiveEntry e : entries) {
                String path = normalize(e.getName());
                String name = path.substring(path.lastIndexOf('/') + 1);
                if (name.startsWith(".wh.")) {
                    Node parent = find(Entry.parentOf(path), true);
                    if (parent == null) {
                        continue;
                    }
                    if (name.equals(".wh..wh..opq")) {
                        parent.children.values().forEach(n -> changes.removed += end(n, changes.ended));
                        parent.children.clear();
                    } else if (!name.startsWith(".wh..wh.")) {
                        Node gone = parent.children.remove(name.substring(".wh.".length()));
                        changes.removed += gone == null ? 0 : end(gone, changes.ended);
                    }
                }
            }
            for (TarArchiveEntry e : entries) {
                String path = normalize(e.getName());
                if (!path.substring(path.lastIndexOf('/') + 1).startsWith(".wh.")) {
                    add(tar, e, path, file, layer, diffId, changes);
                }
            }
            for (Node node : changes.ended) {
                if (node.entry.layer() != layer) { // Not something listed twice in this layer
                    Node now = at(node.entry.path());
                    oldVersions.add(new OldVersion(node, layer, now == null || now.entry.isDirectory()));
                }
            }
        }
    }

    /** Collects the files at or below a node that is taken out of the tree; returns their number. */
    private static int end(Node node, List<Node> ended) {
        if (!node.entry.isDirectory()) {
            ended.add(node);
            return 1;
        }
        return node.children.values().stream().mapToInt(n -> end(n, ended)).sum();
    }

    private void add(TarFile tar, TarArchiveEntry e, String path, Path file, int layer, String diffId, Changes changes)
            throws IOException {
        Entry.Type type;
        Data data = null;
        long size = 0;
        if (e.isDirectory()) {
            type = Entry.Type.DIRECTORY;
        } else if (e.isSymbolicLink()) {
            type = Entry.Type.SYMLINK;
        } else if (e.isLink()) {
            type = Entry.Type.FILE;
            Node target = find(normalize(e.getLinkName()), false);
            if (target != null) {
                type = target.entry.type();
                data = target.data;
                size = target.entry.size();
            }
        } else if (e.isCharacterDevice() || e.isBlockDevice() || e.isFIFO()) {
            type = Entry.Type.OTHER;
        } else {
            type = Entry.Type.FILE;
            String key = diffId == null ? null : diffId + "@" + e.getDataOffset();
            if (e.isSparse()) {
                Path expanded = Files.createTempFile(dir, "sparse-", "");
                try (InputStream in = tar.getInputStream(e)) {
                    Files.copy(in, expanded, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
                size = Files.size(expanded);
                data = new Data(expanded, 0, size, key);
            } else {
                size = e.getSize();
                data = new Data(file, e.getDataOffset(), size, key);
            }
        }

        if (!e.isLink()) {
            changes.size += size; // A hard link takes no space of its own
        }
        String link = type == Entry.Type.SYMLINK ? e.getLinkName() : null;
        int mode = e.getMode() & 07777;
        String owner = e.getLongUserId() + ":" + e.getLongGroupId();
        Instant modified = e.getModTime().toInstant();
        if (path.equals("/")) {
            root.entry = new Entry("/", Entry.Type.DIRECTORY, 0, modified, mode, owner, null, layer);
            return;
        }
        Node parent = makeParents(path, layer);
        String name = path.substring(path.lastIndexOf('/') + 1);
        Entry entry = new Entry(Entry.child(parent.entry.path(), name), type, size, modified, mode, owner, link, layer);
        Node existing = parent.children.get(name);
        if (existing != null && existing.entry.isDirectory() && type == Entry.Type.DIRECTORY) {
            existing.entry = entry;
        } else {
            boolean isFile = type != Entry.Type.DIRECTORY;
            if (existing == null) {
                changes.added += isFile ? 1 : 0;
            } else if (isFile && !existing.entry.isDirectory()) {
                changes.changed++;
                end(existing, changes.ended);
            } else {
                changes.removed += end(existing, changes.ended);
                changes.added += isFile ? 1 : 0;
            }
            Node node = new Node(entry);
            node.data = data;
            node.attributes = attributes(e);
            parent.children.put(name, node);
        }
    }

    /** Finds the directory that holds {@code path}, creating directories the layer did not list. */
    private Node makeParents(String path, int layer) {
        Node node = root;
        String[] parts = path.substring(1).split("/");
        for (int i = 0; i < parts.length - 1; i++) {
            String childPath = Entry.child(node.entry.path(), parts[i]);
            Node child = node.children.get(parts[i]);
            if (child != null && child.entry.isSymlink()) {
                child = find(childPath, true);
            }
            if (child == null || !child.entry.isDirectory()) {
                child = new Node(directory(childPath, layer));
                node.children.put(parts[i], child);
            }
            node = child;
        }
        return node;
    }

    private static Entry directory(String path, int layer) {
        return new Entry(path, Entry.Type.DIRECTORY, 0, Instant.EPOCH, 0755, "0:0", null, layer);
    }

    // ---- Lookup ----

    private Node require(String path) throws IOException {
        Node node = find(path, true);
        if (node == null) {
            throw new IOException("No such file or directory in image: " + path);
        }
        return node;
    }

    /** The node with exactly this path, not one that is reached through a symlinked directory. */
    private Node at(String path) {
        Node node = find(path, false);
        return node == null || !node.entry.path().equals(path) ? null : node;
    }

    /** Symlinks are resolved within the image; returns null for dangling or cyclic ones. */
    private Node find(String path, boolean followLast) {
        Deque<String> todo = new ArrayDeque<>(Arrays.asList(path.split("/")));
        Deque<Node> stack = new ArrayDeque<>();
        stack.push(root);
        int links = 0;
        while (!todo.isEmpty()) {
            String name = todo.pop();
            if (name.isEmpty() || name.equals(".")) {
                continue;
            }
            if (name.equals("..")) {
                if (stack.size() > 1) {
                    stack.pop();
                }
                continue;
            }
            Node child = stack.peek().children.get(name);
            if (child == null) {
                return null;
            }
            if (child.entry.isSymlink() && (followLast || !todo.isEmpty())) {
                if (++links > MAX_LINKS) {
                    return null;
                }
                String target = child.entry.linkTarget();
                if (target.startsWith("/")) {
                    while (stack.size() > 1) {
                        stack.pop();
                    }
                }
                List<String> parts = Arrays.asList(target.split("/"));
                for (int i = parts.size() - 1; i >= 0; i--) {
                    todo.push(parts.get(i));
                }
            } else {
                stack.push(child);
            }
        }
        return stack.peek();
    }

    /** Turns a tar name such as "./etc/" or "a/../b" into "/etc" or "/b". */
    static String normalize(String name) {
        Deque<String> out = new ArrayDeque<>();
        for (String part : name.split("/")) {
            if (part.equals("..")) {
                out.pollLast();
            } else if (!part.isEmpty() && !part.equals(".")) {
                out.addLast(part);
            }
        }
        return "/" + String.join("/", out);
    }

    /** Reports progress and makes reading cancellable by thread interruption. */
    private static final class CountingStream extends FilterInputStream {
        private final LongConsumer progress;
        private long count;
        private long reported;

        CountingStream(InputStream in, LongConsumer progress) {
            super(in);
            this.progress = progress;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("Cancelled");
            }
            int n = in.read(b, off, len);
            if (n > 0 && (count += n) - reported > 1 << 20) {
                reported = count;
                progress.accept(count);
            }
            return n;
        }
    }
}
