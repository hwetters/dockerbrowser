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

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dockerbrowser.registry.Registries.Registry;
import dockerbrowser.vfs.Content;
import dockerbrowser.vfs.ImageSource;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Runs against a small registry with token login, paging and blobs on another host. */
class RegistryTest {

    private static final String ARCH = System.getProperty("os.arch").equals("aarch64") ? "arm64" : "amd64";

    private HttpServer server;
    private HttpServer storage;
    private String host;
    private boolean basic;
    private volatile String storageAuthorization;
    private final Map<String, byte[]> blobs = new HashMap<>();
    private String index;
    private String layerDigest;

    @BeforeEach
    void start() throws Exception {
        storage = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        storage.createContext("/", x -> {
            storageAuthorization = x.getRequestHeaders().getFirst("Authorization");
            reply(x, 200, blobs.get(x.getRequestURI().getPath().substring(1)));
        });
        storage.start();
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        host = "127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/", this::registry);
        server.start();

        ByteArrayOutputStream tar = new ByteArrayOutputStream();
        try (TarArchiveOutputStream out = new TarArchiveOutputStream(new GZIPOutputStream(tar))) {
            TarArchiveEntry e = new TarArchiveEntry("etc/hello");
            e.setSize(5);
            out.putArchiveEntry(e);
            out.write("world".getBytes(UTF_8));
            out.closeArchiveEntry();
        }
        layerDigest = put(tar.toByteArray());
        String config = put("{\"rootfs\":{\"diff_ids\":[\"sha256:x\"]}}".getBytes(UTF_8));
        String manifest = put(("{\"config\":{\"digest\":\"" + config + "\"},\"layers\":[{\"digest\":\"" + layerDigest
                + "\"}]}").getBytes(UTF_8));
        String zero = "sha256:" + "0".repeat(64);
        index = "{\"manifests\":[{\"digest\":\"" + zero + "\",\"platform\":{\"os\":\"linux\",\"architecture\":\"mips\"}},"
                + "{\"digest\":\"" + manifest + "\",\"platform\":{\"os\":\"linux\",\"architecture\":\"" + ARCH + "\"}}]}";
    }

    @AfterEach
    void stop() {
        server.stop(0);
        storage.stop(0);
        Credentials.forget(host);
    }

    private String put(byte[] data) throws Exception {
        String d = "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        blobs.put(d, data);
        return d;
    }

    private static void reply(HttpExchange x, int status, byte[] body) throws IOException {
        x.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        x.getResponseBody().write(body);
        x.close();
    }

    private void registry(HttpExchange x) throws IOException {
        String path = x.getRequestURI().getPath();
        String query = String.valueOf(x.getRequestURI().getQuery());
        String auth = String.valueOf(x.getRequestHeaders().getFirst("Authorization"));
        String login = "Basic " + Base64.getEncoder().encodeToString("me:secret".getBytes(UTF_8));
        if (path.equals("/token")) {
            boolean ok = auth.equals(login) && query.contains("service=test");
            reply(x, ok ? 200 : 401, "{\"token\":\"T1\"}".getBytes(UTF_8));
        } else if (!auth.equals(basic ? login : "Bearer T1")) {
            x.getResponseHeaders().add("WWW-Authenticate", basic ? "Basic realm=\"r\""
                    : "Bearer realm=\"http://" + host + "/token\",service=\"test\",scope=\"repository:team/app:pull\"");
            reply(x, 401, new byte[0]);
        } else if (path.equals("/v2/_catalog")) {
            reply(x, 200, "{\"repositories\":[\"team/app\",\"team/web\"]}".getBytes(UTF_8));
        } else if (path.equals("/v2/team/app/tags/list")) {
            boolean second = query.contains("last=1.0");
            if (!second) {
                x.getResponseHeaders().add("Link", "</v2/team/app/tags/list?last=1.0&n=1>; rel=\"next\"");
            }
            reply(x, 200, (second ? "{\"tags\":[\"2.0\"]}" : "{\"tags\":[\"1.0\"]}").getBytes(UTF_8));
        } else if (path.equals("/v2/team/app/manifests/1.0")) {
            reply(x, 200, index.getBytes(UTF_8));
        } else if (path.startsWith("/v2/team/app/manifests/sha256:")) {
            reply(x, 200, blobs.get(path.substring(path.lastIndexOf('/') + 1)));
        } else if (path.startsWith("/v2/team/app/blobs/")) {
            x.getResponseHeaders().add("Location", "http://127.0.0.1:" + storage.getAddress().getPort()
                    + "/" + path.substring(path.lastIndexOf('/') + 1));
            reply(x, 307, new byte[0]);
        } else {
            reply(x, 404, "{\"errors\":[{\"message\":\"no such thing\"}]}".getBytes(UTF_8));
        }
    }

    private RegistryClient client() {
        return new RegistryClient(new Registry(host, true));
    }

    private void logIn(String password) {
        Credentials.remember(host, new Credentials.Login("me", password));
    }

    private ImageSource open() throws IOException {
        return client().open(new Reference(host, "team/app", "1.0"), "test", n -> { });
    }

    @Test
    void browsesAndOpens() throws IOException {
        logIn("secret");
        assertEquals("team/web", client().search("web").items().getFirst().name());
        assertEquals(2, client().search("").items().size());
        assertEquals(List.of("1.0", "2.0"), client().tags("team/app", "").items().stream()
                .map(RegistryClient.Tag::name).toList());
        ImageSource image = open();
        try (Content c = image.open(image.resolve("/etc/hello"))) {
            assertEquals("world", new String(c.head(100), UTF_8));
        }
        image.release();
        assertNull(storageAuthorization, "the login must not be sent to another host");
    }

    @Test
    void supportsBasicLogin() throws IOException {
        basic = true;
        assertThrows(RegistryClient.LoginRequired.class, () -> client().search(""));
        logIn("secret");
        assertEquals(2, client().search("").items().size());
    }

    @Test
    void reportsProblems() {
        assertThrows(RegistryClient.LoginRequired.class, this::open);
        logIn("wrong");
        IOException e = assertThrows(RegistryClient.LoginRequired.class, this::open);
        assertFalse(e.getMessage().contains("wrong"));
        logIn("secret");
        e = assertThrows(IOException.class, () -> client().tags("team/none", ""));
        assertTrue(e.getMessage().contains("no such thing"));
        byte[] layer = blobs.get(layerDigest).clone();
        layer[4] ^= 1; // The gzip timestamp: still unpacks, but is not what was asked for
        blobs.put(layerDigest, layer);
        e = assertThrows(IOException.class, this::open);
        assertTrue(e.getMessage().contains("does not match"), e.getMessage());
    }

    @Test
    void parsesReferences() {
        assertEquals("docker.io/library/nginx:latest", Reference.parse("nginx").toString());
        assertEquals("docker.io/grafana/grafana:11", Reference.parse("index.docker.io/grafana/grafana:11").toString());
        assertEquals("my.host:5000/a/b:1", Reference.parse("my.host:5000/a/b:1").toString());
        assertEquals("localhost/x:latest", Reference.parse("localhost/x").toString());
        String digest = "sha256:" + "a".repeat(64);
        assertEquals("quay.io/a/b@" + digest, Reference.parse("quay.io/a/b:1@" + digest).toString());
        assertEquals("reg.example.com:5000", Reference.normalizeHost("https://Reg.example.com:5000/v2/"));
        for (String bad : List.of("a b", "../x", "x:y z", "UPPER", "a/../b", "")) {
            assertThrows(IllegalArgumentException.class, () -> Reference.parse(bad), bad);
        }
    }

    @Test
    void readsStoredLogins(@TempDir Path dir) throws IOException {
        String a = Base64.getEncoder().encodeToString("u:p:w".getBytes(UTF_8));
        String b = Base64.getEncoder().encodeToString("team:x".getBytes(UTF_8));
        Path file = Files.writeString(dir.resolve("config.json"), "{\"auths\":{\"https://index.docker.io/v1/\":{\"auth\":\""
                + a + "\"},\"r.io\":{\"auth\":\"" + a + "\"},\"r.io/team\":{\"auth\":\"" + b + "\"}}}");
        Path broken = Files.writeString(dir.resolve("broken.json"), "{");
        List<Path> files = List.of(dir.resolve("missing"), broken, file);
        assertEquals("p:w", Credentials.find(files, "docker.io", "library/nginx").password());
        assertEquals("team", Credentials.find(files, "r.io", "team/app").user());
        assertEquals("u", Credentials.find(files, "r.io", "other/app").user());
        assertNull(Credentials.find(files, "else.io", "a"));
    }

    @Test
    void storesRegistries(@TempDir Path dir) throws IOException {
        Registries r = new Registries(dir.resolve("sub/registries.json"));
        r.add(new Registry("my.host:5000", true));
        assertTrue(r.find("my.host:5000").plainHttp());
        assertFalse(r.find("unknown.host").plainHttp());
        r.remove(r.find("my.host:5000"));
        assertEquals(Registries.PUBLIC, r.all());
    }
}
