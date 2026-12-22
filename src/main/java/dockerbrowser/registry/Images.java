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
package dockerbrowser.registry;

import dockerbrowser.vfs.ContainerEngine;
import dockerbrowser.vfs.ImageSource;

import java.io.IOException;
import java.util.function.LongConsumer;

/** Opens images by location: {@code podman:IMAGE}, {@code docker:IMAGE} or {@code registry:HOST/IMAGE}. */
public final class Images {

    public static final String REGISTRY = "registry:";

    private Images() {
    }

    public static boolean isImage(String location) {
        return location.startsWith(REGISTRY) || engine(location) != null;
    }

    public static ImageSource open(String location, LongConsumer progress) throws IOException {
        if (location.startsWith(REGISTRY)) {
            Reference ref;
            try {
                ref = Reference.parse(location.substring(REGISTRY.length()));
            } catch (IllegalArgumentException e) {
                throw new IOException(e.getMessage(), e);
            }
            return new RegistryClient(Registries.user().find(ref.host())).open(ref, REGISTRY + ref, progress);
        }
        ContainerEngine engine = engine(location);
        if (engine == null) {
            throw new IOException("Not an image: " + location);
        }
        return engine.open(location.substring(engine.command().length() + 1), progress);
    }

    private static ContainerEngine engine(String location) {
        for (ContainerEngine e : ContainerEngine.values()) {
            if (location.startsWith(e.command() + ":")) {
                return e;
            }
        }
        return null;
    }
}
