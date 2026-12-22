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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Finds registry logins: first those entered in this session, which are only kept in memory,
 * then what {@code podman login} and {@code docker login} have stored, which is only read.
 */
public final class Credentials {

    public record Login(String user, String password) {
        String basic() {
            return "Basic " + Base64.getEncoder()
                    .encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public String toString() {
            return user; // Keep the password out of messages
        }
    }

    private static final Map<String, Login> SESSION = new ConcurrentHashMap<>();

    private Credentials() {
    }

    public static void remember(String host, Login login) {
        SESSION.put(host, login);
    }

    public static void forget(String host) {
        SESSION.remove(host);
    }

    /** Returns null if there is no login. */
    static Login find(String host, String repository) {
        Login login = SESSION.get(host);
        return login != null ? login : find(files(), host, repository);
    }

    static Login find(List<Path> files, String host, String repository) {
        for (Path file : files) {
            try {
                if (Files.isRegularFile(file)) {
                    Login login = find(JsonParser.parseString(Files.readString(file)).getAsJsonObject(), host, repository);
                    if (login != null) {
                        return login;
                    }
                }
            } catch (IOException | RuntimeException e) {
                // Unreadable or damaged: carry on as if not logged in there
            }
        }
        return null;
    }

    private static List<Path> files() {
        String home = System.getProperty("user.home");
        List<Path> files = new ArrayList<>();
        add(files, System.getenv("REGISTRY_AUTH_FILE"), "");
        add(files, System.getenv("XDG_RUNTIME_DIR"), "containers/auth.json");
        add(files, home, ".config/containers/auth.json");
        add(files, System.getenv("DOCKER_CONFIG"), "config.json");
        add(files, home, ".docker/config.json");
        add(files, home, "snap/docker/current/.docker/config.json");
        return files;
    }

    private static void add(List<Path> files, String base, String relative) {
        if (base != null && !base.isBlank()) {
            files.add(Path.of(base).resolve(relative));
        }
    }

    private static Login find(JsonObject config, String host, String repository) throws IOException {
        List<String> keys = new ArrayList<>();
        // Podman can store a login for part of a registry; the most specific one wins
        for (String k = host + "/" + repository; k.contains("/"); k = k.substring(0, k.lastIndexOf('/'))) {
            keys.add(k);
        }
        keys.add(host);
        keys.add("https://" + host);
        if (host.equals(Reference.DOCKER_HUB)) {
            keys.add("https://index.docker.io/v1/");
            keys.add("index.docker.io");
        }
        for (String key : keys) {
            if (config.get("credHelpers") instanceof JsonObject helpers && helpers.has(key)) {
                Login login = fromHelper(helpers.get(key).getAsString(), key);
                if (login != null) {
                    return login;
                }
            }
            if (config.get("auths") instanceof JsonObject auths && auths.get(key) instanceof JsonObject entry) {
                JsonElement auth = entry.get("auth");
                if (auth != null && !auth.getAsString().isEmpty()) {
                    String s = new String(Base64.getDecoder().decode(auth.getAsString()), StandardCharsets.UTF_8);
                    int colon = s.indexOf(':');
                    if (colon > 0) {
                        return new Login(s.substring(0, colon), s.substring(colon + 1));
                    }
                }
                if (config.has("credsStore")) {
                    Login login = fromHelper(config.get("credsStore").getAsString(), key);
                    if (login != null) {
                        return login;
                    }
                }
            }
        }
        return null;
    }

    /** Asks a docker credential helper, e.g. {@code docker-credential-secretservice}. */
    private static Login fromHelper(String name, String key) throws IOException {
        if (!name.matches("[A-Za-z0-9._-]+")) {
            return null;
        }
        Process p = new ProcessBuilder("docker-credential-" + name, "get")
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            try (var in = p.getOutputStream()) {
                in.write(key.getBytes(StandardCharsets.UTF_8));
            }
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!p.waitFor(10, TimeUnit.SECONDS) || p.exitValue() != 0) {
                return null;
            }
            JsonObject o = JsonParser.parseString(out).getAsJsonObject();
            String user = o.get("Username").getAsString();
            return user.equals("<token>") ? null : new Login(user, o.get("Secret").getAsString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } finally {
            p.destroy();
        }
    }
}
