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
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A read-only file tree. Reference counted, since a comparison window can outlive the
 * panel that opened the source: the creator holds the first reference.
 */
public abstract class FileSource {

    private final AtomicInteger refs = new AtomicInteger(1);

    public abstract String label();

    public abstract boolean isImage();

    /** Looks up a path, following symlinks; the result carries the real path. */
    public abstract Entry resolve(String path) throws IOException;

    /** Lists a directory without following symlinks of the children. */
    public abstract List<Entry> list(String dir) throws IOException;

    /** Opens a regular file, or the file a symlink points at. */
    public abstract Content open(Entry entry) throws IOException;

    /** Two files with the same non-null key are known to be identical. */
    public String contentKey(Entry entry) {
        return null;
    }

    public final void retain() {
        refs.incrementAndGet();
    }

    public final void release() {
        if (refs.decrementAndGet() == 0) {
            dispose();
        }
    }

    protected void dispose() {
    }
}
