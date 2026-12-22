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

import java.util.Locale;

/**
 * A fully qualified image name.
 *
 * @param version tag, or digest such as {@code sha256:...}
 */
public record Reference(String host, String repository, String version) {

    public static final String DOCKER_HUB = "docker.io";

    /** Parses {@code [host/]repository[:tag|@digest]} with the same defaults as docker. */
    public static Reference parse(String text) {
        String host = DOCKER_HUB;
        String rest = text.strip();
        int slash = rest.indexOf('/');
        if (slash > 0) {
            String first = rest.substring(0, slash);
            if (first.contains(".") || first.contains(":") || first.equals("localhost")) {
                host = normalizeHost(first);
                rest = rest.substring(slash + 1);
            }
        }
        String version = "latest";
        int at = rest.indexOf('@');
        int colon = rest.lastIndexOf(':');
        if (at >= 0) {
            version = rest.substring(at + 1);
            rest = rest.substring(0, at);
            colon = rest.lastIndexOf(':');
            if (colon > rest.lastIndexOf('/')) {
                rest = rest.substring(0, colon); // name:tag@digest; the digest decides
            }
        } else if (colon > rest.lastIndexOf('/')) {
            version = rest.substring(colon + 1);
            rest = rest.substring(0, colon);
        }
        if (!version.matches("\\w[\\w.-]{0,127}|sha256:[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Not a valid tag or digest: " + version);
        }
        return new Reference(host, repository(host, rest), version);
    }

    /** Checks a repository name, adding "library/" for Docker Hub's official images. */
    public static String repository(String host, String name) {
        if (!name.matches("[a-z0-9]+([._/-]+[a-z0-9]+)*") || name.contains("..") || name.contains("//")) {
            throw new IllegalArgumentException("Not a valid repository name: " + name);
        }
        return host.equals(DOCKER_HUB) && !name.contains("/") ? "library/" + name : name;
    }

    /** Accepts a host, host:port or URL. */
    public static String normalizeHost(String text) {
        String h = text.strip().toLowerCase(Locale.ROOT).replaceFirst("^https?://", "").replaceFirst("/.*$", "");
        if (!h.matches("[a-z0-9]([a-z0-9.-]*[a-z0-9])?(:\\d{1,5})?")) {
            throw new IllegalArgumentException("Not a valid registry address: " + text);
        }
        return switch (h) {
            case "index.docker.io", "registry-1.docker.io", "hub.docker.com", "registry.hub.docker.com" -> DOCKER_HUB;
            default -> h;
        };
    }

    @Override
    public String toString() {
        return host + "/" + repository + (version.startsWith("sha256:") ? "@" : ":") + version;
    }
}
