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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dockerbrowser.registry.Registries.Registry;
import dockerbrowser.vfs.ImageSource;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Read-only client for the registry HTTP API (v2), and for the search of Docker Hub and Quay. */
public final class RegistryClient {

    /** @param stars -1 if unknown */
    public record Repository(String name, long stars, String description) {
    }

    /** @param size compressed size, or -1; {@code updated} may be null */
    public record Tag(String name, long size, Instant updated) {
    }

    /** @param note tells if the list is incomplete; otherwise empty */
    public record Result<T>(List<T> items, String note) {
    }

    /** The registry wants a login, or a better one. */
    public static final class LoginRequired extends IOException {
        LoginRequired(String message) {
            super(message);
        }
    }

    private static final class NotFound extends IOException {
        NotFound(String message) {
            super(message);
        }
    }

    private static final String INDEX_TYPES = "application/vnd.oci.image.index.v1+json, "
            + "application/vnd.docker.distribution.manifest.list.v2+json";
    private static final String MANIFEST_TYPES = INDEX_TYPES + ", application/vnd.oci.image.manifest.v1+json, "
            + "application/vnd.docker.distribution.manifest.v2+json";
    private static final int MAX_JSON = 32 << 20;
    private static final int MAX_PAGES = 20;
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NEVER) // Done here, to not pass logins on to other hosts
            .build();

    private final Registry registry;
    private final URI base;
    /** Authorization header by repository. */
    private final Map<String, String> authorizations = new HashMap<>();

    public RegistryClient(Registry registry) {
        this.registry = registry;
        this.base = URI.create((registry.plainHttp() ? "http://" : "https://")
                + (isHub() ? "registry-1.docker.io" : registry.host()));
    }

    private boolean isHub() {
        return registry.host().equals(Reference.DOCKER_HUB);
    }

    // ---- Searching ----

    /** Finds repositories. A private registry lists what its catalog has, if it allows that. */
    public Result<Repository> search(String text) throws IOException {
        List<Repository> found = new ArrayList<>();
        if (isHub()) {
            if (text.isBlank()) {
                return new Result<>(found, "Enter something to search for");
            }
            JsonObject o = json(plain(URI.create("https://hub.docker.com/v2/search/repositories/?page_size=100&query="
                    + encode(text))), null);
            for (JsonElement e : array(o, "results")) {
                JsonObject r = e.getAsJsonObject();
                found.add(new Repository(string(r, "repo_name"), number(r, "star_count"),
                        string(r, "short_description")));
            }
            return new Result<>(found, number(o, "count") > found.size() ? "Showing the best matches only" : "");
        }
        if (registry.host().equals("quay.io")) {
            if (text.isBlank()) {
                return new Result<>(found, "Enter something to search for");
            }
            JsonObject o = json(plain(URI.create("https://quay.io/api/v1/find/repositories?query=" + encode(text))), null);
            for (JsonElement e : array(o, "results")) {
                JsonObject r = e.getAsJsonObject();
                if (r.get("namespace") instanceof JsonObject ns) {
                    found.add(new Repository(string(ns, "name") + "/" + string(r, "name"), number(r, "stars"),
                            string(r, "description")));
                }
            }
            return new Result<>(found, o.has("has_additional") && o.get("has_additional").getAsBoolean()
                    ? "Showing the best matches only" : "");
        }
        List<String> names = new ArrayList<>();
        boolean complete;
        try {
            complete = pages("/v2/_catalog?n=1000", "", "repositories", names);
        } catch (NotFound e) {
            throw new IOException(registry + " does not list its repositories. Type the full repository name instead.", e);
        }
        String wanted = text.strip().toLowerCase(Locale.ROOT);
        names.stream().filter(n -> n.contains(wanted)).sorted()
                .forEach(n -> found.add(new Repository(n, -1, "")));
        return new Result<>(found, complete ? "" : "The catalog is too long to read completely");
    }

    /** @param filter part of the tag name, or an empty string */
    public Result<Tag> tags(String repository, String filter) throws IOException {
        String repo = Reference.repository(registry.host(), repository);
        List<Tag> tags = new ArrayList<>();
        if (isHub()) {
            try {
                // Unlike the registry itself, this has dates and sizes, newest first
                JsonObject o = json(plain(URI.create("https://hub.docker.com/v2/repositories/" + repo
                        + "/tags?page_size=100&name=" + encode(filter))), null);
                for (JsonElement e : array(o, "results")) {
                    JsonObject t = e.getAsJsonObject();
                    String updated = string(t, "last_updated");
                    tags.add(new Tag(string(t, "name"), number(t, "full_size"),
                            updated.isEmpty() ? null : Instant.parse(updated)));
                }
                return new Result<>(tags, number(o, "count") > tags.size() ? String.format(
                        "Newest %d of %,d tags; use the filter to find others", tags.size(), number(o, "count")) : "");
            } catch (NotFound e) {
                tags.clear(); // Perhaps a private repository, which needs the login below
            }
        }
        List<String> names = new ArrayList<>();
        boolean complete = pages("/v2/" + repo + "/tags/list?n=1000", repo, "tags", names);
        String wanted = filter.toLowerCase(Locale.ROOT);
        names.stream().filter(n -> n.toLowerCase(Locale.ROOT).contains(wanted))
                .forEach(n -> tags.add(new Tag(n, -1, null)));
        return new Result<>(tags, complete ? "" : "Too many tags to read them all");
    }

    /** Collects a paged list of names; returns false if there were too many pages. */
    private boolean pages(String path, String repo, String member, List<String> names) throws IOException {
        URI uri = base.resolve(path);
        for (int i = 0; i < MAX_PAGES; i++) {
            HttpResponse<InputStream> response = get(uri, repo, "application/json");
            for (JsonElement e : array(json(response, null), member)) {
                names.add(e.getAsString());
            }
            Matcher next = Pattern.compile("<([^>]+)>\\s*;\\s*rel=\"?next\"?")
                    .matcher(response.headers().firstValue("Link").orElse(""));
            if (!next.find()) {
                return true;
            }
            uri = base.resolve(next.group(1));
            if (!sameOrigin(uri, base)) {
                throw new IOException("Unexpected address in the reply of " + registry + ": " + uri);
            }
        }
        return false;
    }

    // ---- Reading images ----

    /** Downloads and unpacks an image. For a multi-platform image, this computer's architecture is preferred. */
    public ImageSource open(Reference ref, String label, LongConsumer progress) throws IOException {
        JsonObject manifest = manifest(ref, ref.version());
        if (manifest.has("manifests")) {
            manifest = manifest(ref, choosePlatform(array(manifest, "manifests")));
        }
        if (!(manifest.get("config") instanceof JsonObject config) || !manifest.has("layers")) {
            throw new IOException("Unsupported image format: " + ref);
        }
        String configJson;
        try (InputStream in = blob(ref, config)) {
            configJson = new String(in.readNBytes(MAX_JSON), StandardCharsets.UTF_8);
        }
        List<ImageSource.Layer> layers = new ArrayList<>();
        for (JsonElement e : array(manifest, "layers")) {
            JsonObject layer = e.getAsJsonObject();
            layers.add(() -> blob(ref, layer));
        }
        return ImageSource.read(label, configJson, layers, progress);
    }

    private JsonObject manifest(Reference ref, String version) throws IOException {
        return json(get(base.resolve("/v2/" + ref.repository() + "/manifests/" + version), ref.repository(),
                MANIFEST_TYPES), version.startsWith("sha256:") ? version : null);
    }

    private InputStream blob(Reference ref, JsonObject descriptor) throws IOException {
        String digest = string(descriptor, "digest");
        checkDigest(digest);
        return new VerifiedStream(get(base.resolve("/v2/" + ref.repository() + "/blobs/" + digest), ref.repository(),
                "*/*").body(), digest);
    }

    private static String choosePlatform(JsonArray manifests) throws IOException {
        String arch = switch (System.getProperty("os.arch")) {
            case "amd64", "x86_64" -> "amd64";
            case "aarch64" -> "arm64";
            case String other -> other;
        };
        String fallback = null;
        for (JsonElement e : manifests) {
            JsonObject m = e.getAsJsonObject();
            if (m.get("platform") instanceof JsonObject p && string(p, "os").equals("linux")) {
                if (string(p, "architecture").equals(arch)) {
                    return checkDigest(string(m, "digest"));
                }
                fallback = fallback == null ? string(m, "digest") : fallback;
            }
        }
        if (fallback == null) {
            throw new IOException("There is no Linux version of this image");
        }
        return checkDigest(fallback);
    }

    private static String checkDigest(String digest) throws IOException {
        if (!digest.matches("sha256:[0-9a-f]{64}")) {
            throw new IOException("Unsupported digest: " + digest);
        }
        return digest;
    }

    // ---- HTTP ----

    private HttpResponse<InputStream> plain(URI uri) throws IOException {
        return check(send(uri, "application/json", null), uri);
    }

    /** GET from the registry, logging in if it asks for that. */
    private HttpResponse<InputStream> get(URI uri, String repo, String accept) throws IOException {
        HttpResponse<InputStream> r = send(uri, accept, authorizations.get(repo));
        if (r.statusCode() == 401) {
            r.body().close();
            Credentials.Login login = Credentials.find(registry.host(), repo);
            String authorization = authorize(r.headers().allValues("WWW-Authenticate"), login);
            authorizations.put(repo, authorization);
            r = send(uri, accept, authorization);
            if (r.statusCode() == 401 || r.statusCode() == 403) {
                r.body().close();
                String what = repo.isEmpty() ? "the list of repositories" : repo;
                throw new LoginRequired(login == null
                        ? registry + " requires a login for " + what + (repo.isEmpty() ? "" : ", or it does not exist")
                        : login.user() + " has no access to " + what + " on " + registry + ", or it does not exist");
            }
        }
        return check(r, uri);
    }

    private String authorize(List<String> challenges, Credentials.Login login) throws IOException {
        for (String challenge : challenges) {
            if (challenge.regionMatches(true, 0, "Bearer ", 0, 7)) {
                return "Bearer " + fetchToken(challenge, login);
            }
        }
        for (String challenge : challenges) {
            if (challenge.regionMatches(true, 0, "Basic", 0, 5)) {
                if (login == null) {
                    throw new LoginRequired(registry + " requires a login");
                }
                return login.basic();
            }
        }
        throw new IOException(registry + " asks for an unsupported kind of login");
    }

    private String fetchToken(String challenge, Credentials.Login login) throws IOException {
        Map<String, String> p = new HashMap<>();
        Matcher m = Pattern.compile("(\\w+)=\"([^\"]*)\"").matcher(challenge);
        while (m.find()) {
            p.put(m.group(1).toLowerCase(Locale.ROOT), m.group(2));
        }
        URI realm;
        try {
            realm = URI.create(p.getOrDefault("realm", ""));
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid login address from " + registry, e);
        }
        if (!"https".equals(realm.getScheme()) && !(registry.plainHttp() && "http".equals(realm.getScheme()))) {
            throw new IOException(registry + " wants the login sent unencrypted to " + realm + "; refused");
        }
        StringBuilder query = new StringBuilder(realm.getRawQuery() == null ? "?" : "&");
        query.append("service=").append(encode(p.getOrDefault("service", "")));
        if (p.containsKey("scope")) {
            for (String scope : p.get("scope").split(" ")) {
                query.append("&scope=").append(encode(scope));
            }
        }
        URI uri = URI.create(realm + query.toString());
        HttpResponse<InputStream> r = send(uri, "application/json", login == null ? null : login.basic());
        if (r.statusCode() == 401 || r.statusCode() == 403) {
            r.body().close();
            throw new LoginRequired(login == null ? registry + " requires a login"
                    : registry + " did not accept the login of " + login.user());
        }
        JsonObject o = json(check(r, uri), null);
        String token = string(o, "token");
        return token.isEmpty() ? string(o, "access_token") : token;
    }

    private HttpResponse<InputStream> send(URI uri, String accept, String authorization) throws IOException {
        URI target = uri;
        for (int i = 0; i < 6; i++) {
            HttpRequest.Builder b = HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(60))
                    .header("Accept", accept).header("User-Agent", "dockerbrowser");
            if (authorization != null && sameOrigin(target, uri)) {
                b.header("Authorization", authorization);
            }
            if ("http".equals(target.getScheme())) {
                b.version(HttpClient.Version.HTTP_1_1); // Skip the HTTP/2 upgrade attempt
            }
            HttpResponse<InputStream> r;
            try {
                r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Cancelled");
            } catch (ConnectException e) {
                throw new IOException("Could not connect to " + target.getAuthority(), e);
            } catch (javax.net.ssl.SSLException e) {
                throw new IOException("No secure connection to " + target.getAuthority() + ": " + e.getMessage(), e);
            }
            String location = r.headers().firstValue("Location").orElse(null);
            if (r.statusCode() / 100 != 3 || location == null) {
                return r;
            }
            r.body().close();
            URI next;
            try {
                next = target.resolve(location);
            } catch (IllegalArgumentException e) {
                throw new IOException("Invalid redirect from " + target.getAuthority(), e);
            }
            if (!"https".equals(next.getScheme()) && !(registry.plainHttp() && "http".equals(next.getScheme()))) {
                throw new IOException("Refused redirect to unencrypted address " + next.getAuthority());
            }
            target = next;
        }
        throw new IOException("Too many redirects from " + uri.getAuthority());
    }

    private static boolean sameOrigin(URI a, URI b) {
        return a.getScheme().equals(b.getScheme()) && a.getAuthority().equalsIgnoreCase(b.getAuthority());
    }

    private HttpResponse<InputStream> check(HttpResponse<InputStream> r, URI uri) throws IOException {
        int status = r.statusCode();
        if (status == 200) {
            return r;
        }
        String detail = "";
        try (InputStream in = r.body()) {
            JsonObject o = JsonParser.parseString(new String(in.readNBytes(10_000), StandardCharsets.UTF_8))
                    .getAsJsonObject();
            detail = array(o, "errors").isEmpty() ? string(o, "message")
                    : string(array(o, "errors").get(0).getAsJsonObject(), "message");
        } catch (IOException | RuntimeException e) {
            // No usable explanation; the status has to do
        }
        String suffix = detail.isEmpty() ? "" : ": " + detail;
        throw switch (status) {
            case 404 -> new NotFound("Not found on " + uri.getAuthority() + suffix);
            case 429 -> new IOException(uri.getAuthority() + " limits the number of requests. Log in, or try again later"
                    + suffix);
            default -> new IOException(uri.getAuthority() + " answered with status " + status + suffix);
        };
    }

    // ---- JSON ----

    private JsonObject json(HttpResponse<InputStream> r, String digest) throws IOException {
        try (InputStream in = digest == null ? r.body() : new VerifiedStream(r.body(), digest)) {
            byte[] data = in.readNBytes(MAX_JSON);
            return JsonParser.parseString(new String(data, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("Unexpected reply from " + r.uri().getAuthority() + ". Is it a container registry?", e);
        }
    }

    private static JsonArray array(JsonObject o, String name) {
        return o.get(name) instanceof JsonArray a ? a : new JsonArray();
    }

    private static String string(JsonObject o, String name) {
        JsonElement e = o.get(name);
        return e == null || !e.isJsonPrimitive() ? "" : e.getAsString();
    }

    private static long number(JsonObject o, String name) {
        JsonElement e = o.get(name);
        return e == null || !e.isJsonPrimitive() ? -1 : e.getAsLong();
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /** Fails at the end of the stream if the data does not match its digest. */
    private static final class VerifiedStream extends FilterInputStream {
        private final MessageDigest sha;
        private final String expected;
        private boolean verified;

        VerifiedStream(InputStream in, String digest) {
            super(in);
            expected = digest;
            try {
                sha = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = in.read(b, off, len);
            if (n > 0) {
                sha.update(b, off, n);
            } else if (n < 0 && !verified) {
                if (!expected.equals("sha256:" + HexFormat.of().formatHex(sha.digest()))) {
                    throw new IOException("Damaged download: the data does not match " + expected);
                }
                verified = true;
            }
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            return in.skip(0); // Everything has to go through the digest
        }

        @Override
        public boolean markSupported() {
            return false;
        }
    }
}
