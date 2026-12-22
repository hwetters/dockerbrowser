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
import java.io.InputStream;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class LocalSource extends FileSource {

    private static final int UNKNOWN_SIZE_LIMIT = 16 << 20;

    @Override
    public String label() {
        return "Local filesystem";
    }

    @Override
    public boolean isImage() {
        return false;
    }

    @Override
    public Entry resolve(String path) throws IOException {
        return entry(Path.of(path).toRealPath());
    }

    @Override
    public List<Entry> list(String dir) throws IOException {
        List<Entry> result = new ArrayList<>();
        try (DirectoryStream<Path> children = Files.newDirectoryStream(Path.of(dir))) {
            for (Path p : children) {
                try {
                    result.add(entry(p));
                } catch (IOException e) {
                    // Vanished or unreadable: show it, without attributes
                    result.add(new Entry(slashed(p), Entry.Type.OTHER, 0, Instant.EPOCH, -1, "", null, 0));
                }
            }
        } catch (DirectoryIteratorException e) {
            throw e.getCause();
        }
        return result;
    }

    @Override
    public Content open(Entry entry) throws IOException {
        Entry real = resolve(entry.path());
        if (!real.isFile()) {
            throw new IOException("Not a regular file: " + real.path());
        }
        Path p = Path.of(real.path());
        if (real.size() == 0) {
            // Files in /proc and /sys report size 0 but do have content
            try (InputStream in = Files.newInputStream(p)) {
                return Content.ofStream(in, UNKNOWN_SIZE_LIMIT);
            }
        }
        return Content.ofFile(p, 0, real.size());
    }

    private static String slashed(Path p) {
        return p.toString().replace(p.getFileSystem().getSeparator(), "/");
    }

    private static Entry entry(Path p) throws IOException {
        int mode = -1;
        String owner = "";
        long size;
        Instant modified;
        Entry.Type type;
        if (p.getFileSystem().supportedFileAttributeViews().contains("unix")) {
            Map<String, Object> a = Files.readAttributes(p,
                    "unix:mode,owner,group,size,lastModifiedTime,isDirectory,isRegularFile,isSymbolicLink",
                    LinkOption.NOFOLLOW_LINKS);
            mode = (Integer) a.get("mode") & 07777;
            owner = a.get("owner") + ":" + a.get("group");
            size = (Long) a.get("size");
            modified = ((FileTime) a.get("lastModifiedTime")).toInstant();
            type = type((Boolean) a.get("isDirectory"), (Boolean) a.get("isRegularFile"),
                    (Boolean) a.get("isSymbolicLink"));
        } else {
            BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            size = a.size();
            modified = a.lastModifiedTime().toInstant();
            type = type(a.isDirectory(), a.isRegularFile(), a.isSymbolicLink());
        }
        String target = type == Entry.Type.SYMLINK ? Files.readSymbolicLink(p).toString() : null;
        return new Entry(slashed(p), type, size, modified, mode, owner, target, 0);
    }

    private static Entry.Type type(boolean dir, boolean file, boolean link) {
        return link ? Entry.Type.SYMLINK : dir ? Entry.Type.DIRECTORY : file ? Entry.Type.FILE : Entry.Type.OTHER;
    }
}
