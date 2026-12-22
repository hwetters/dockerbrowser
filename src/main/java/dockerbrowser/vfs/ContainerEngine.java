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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongConsumer;

/** Talks to docker or podman through their command line tools, using only read-only commands. */
public enum ContainerEngine {
    PODMAN("podman", "Podman"),
    DOCKER("docker", "Docker");

    private final String command;
    private final String title;

    ContainerEngine(String command, String title) {
        this.command = command;
        this.title = title;
    }

    public record Image(String id, String repository, String tag, String size, String created) {
        public String reference() {
            return repository.equals("<none>") || tag.equals("<none>") ? id : repository + ":" + tag;
        }

        public String shortId() {
            String hex = id.substring(id.indexOf(':') + 1);
            return hex.substring(0, Math.min(12, hex.length()));
        }
    }

    public String title() {
        return title;
    }

    public String command() {
        return command;
    }

    public List<Image> images() throws IOException {
        List<Image> images = new ArrayList<>();
        run(List.of("images", "--no-trunc", "--format",
                "{{.ID}}\t{{.Repository}}\t{{.Tag}}\t{{.Size}}\t{{.CreatedSince}}"), out -> {
            for (String line : new String(out.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                String[] f = line.split("\t", -1);
                if (f.length == 5) {
                    images.add(new Image(f[0], f[1], f[2], f[3], f[4]));
                }
            }
            return null;
        });
        return images;
    }

    /** Streams the image out of the engine and indexes it. Interrupt the calling thread to cancel. */
    public ImageSource open(String reference, LongConsumer progress) throws IOException {
        if (reference.isBlank() || reference.startsWith("-")) {
            throw new IOException("Invalid image reference: " + reference);
        }
        return run(List.of("image", "save", reference),
                out -> ImageSource.read(out, command + ":" + reference, progress));
    }

    private interface OutputReader<T> {
        T read(InputStream out) throws IOException;
    }

    private <T> T run(List<String> args, OutputReader<T> reader) throws IOException {
        List<String> cmd = new ArrayList<>(List.of(command));
        cmd.addAll(args);
        Path err = Files.createTempFile("dockerbrowser", ".err");
        try {
            Process process;
            try {
                process = new ProcessBuilder(cmd).redirectError(err.toFile()).start();
            } catch (IOException e) {
                throw new IOException("Could not run '" + command + "'. Is it installed and on the PATH?", e);
            }
            T result = null;
            IOException failure = null;
            try (InputStream out = process.getInputStream()) {
                process.getOutputStream().close();
                result = reader.read(out);
                out.transferTo(java.io.OutputStream.nullOutputStream());
            } catch (IOException e) {
                failure = e;
            } catch (RuntimeException e) {
                failure = new IOException("Could not read the output of " + command + ": " + e, e);
            }
            if (failure instanceof java.io.InterruptedIOException) {
                process.destroy();
                throw failure;
            }
            int exit;
            try {
                if (failure != null && !process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                    process.destroy();
                    throw failure;
                }
                exit = process.waitFor();
            } catch (InterruptedException e) {
                process.destroy();
                dispose(result);
                throw new java.io.InterruptedIOException("Cancelled");
            }
            if (exit != 0) {
                dispose(result);
                // What the tool says is more useful than the parse error that followed from it
                String message = Files.readString(err).strip();
                throw new IOException(message.isEmpty() ? command + " failed with exit code " + exit : message, failure);
            }
            if (failure != null) {
                throw failure;
            }
            return result;
        } finally {
            Files.deleteIfExists(err);
        }
    }

    private static void dispose(Object result) {
        if (result instanceof FileSource s) {
            s.release();
        }
    }
}
