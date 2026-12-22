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
import java.time.Instant;
import java.util.Map;

/**
 * One file of an image with all that is needed to recreate it.
 *
 * @param path  absolute
 * @param type  a tar entry type, see {@link org.apache.commons.compress.archivers.tar.TarConstants}
 * @param link  target of a symlink, or absolute path for a hard link; null for others
 * @param attributes extended attributes, as PAX headers
 * @param data  null if there is none
 */
public record ImageFile(String path, byte type, int mode, long user, long group, Instant modified, long size,
                        String link, int deviceMajor, int deviceMinor, Map<String, String> attributes, Opener data) {

    public interface Opener {
        Content open() throws IOException;
    }
}
