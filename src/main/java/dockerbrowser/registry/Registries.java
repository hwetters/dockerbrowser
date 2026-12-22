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

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/** Known registries: a few public ones and those the user added. Holds no credentials. */
public final class Registries {

    /** @param plainHttp use unencrypted HTTP */
    public record Registry(String host, boolean plainHttp) {
        @Override
        public String toString() {
            return host.equals(Reference.DOCKER_HUB) ? "Docker Hub" : host;
        }
    }

    public static final List<Registry> PUBLIC = List.of(new Registry(Reference.DOCKER_HUB, false),
            new Registry("quay.io", false), new Registry("ghcr.io", false));

    private final Path file;

    public Registries(Path file) {
        this.file = file;
    }

    public static Registries user() {
        String xdg = System.getenv("XDG_CONFIG_HOME");
        Path config = xdg != null && !xdg.isBlank() ? Path.of(xdg) : Path.of(System.getProperty("user.home"), ".config");
        return new Registries(config.resolve("dockerbrowser").resolve("registries.json"));
    }

    public List<Registry> all() throws IOException {
        List<Registry> all = new ArrayList<>(PUBLIC);
        all.addAll(own());
        return all;
    }

    /** The registry for a host; HTTPS is assumed for one that was not added. */
    public Registry find(String host) throws IOException {
        return all().stream().filter(r -> r.host.equals(host)).findFirst().orElse(new Registry(host, false));
    }

    public void add(Registry registry) throws IOException {
        List<Registry> own = own();
        own.removeIf(r -> r.host.equals(registry.host));
        own.add(registry);
        save(own);
    }

    public void remove(Registry registry) throws IOException {
        List<Registry> own = own();
        own.removeIf(r -> r.host.equals(registry.host));
        save(own);
    }

    private List<Registry> own() throws IOException {
        if (!Files.exists(file)) {
            return new ArrayList<>();
        }
        try {
            Registry[] own = new Gson().fromJson(Files.readString(file), Registry[].class);
            for (Registry r : own == null ? new Registry[0] : own) {
                if (r == null || r.host == null) {
                    throw new JsonParseException("incomplete registry");
                }
            }
            return own == null ? new ArrayList<>() : new ArrayList<>(List.of(own));
        } catch (JsonParseException e) {
            throw new IOException("The registries file is damaged; repair or remove it: " + file, e);
        }
    }

    private void save(List<Registry> own) throws IOException {
        Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(file.getParent(), "registries", ".tmp");
        try {
            Files.writeString(temp, new GsonBuilder().setPrettyPrinting().create().toJson(own));
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
