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
package dockerbrowser;

import dockerbrowser.compare.Comparison;
import dockerbrowser.compare.Comparison.Status;
import dockerbrowser.compare.TextDiff;
import dockerbrowser.vfs.Content;
import dockerbrowser.vfs.Entry;
import dockerbrowser.vfs.ImageSource;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorOutputStream;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.stream.Collectors;
import java.util.zip.GZIPOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ImageTest {

    /** Builds tar archives. */
    static final class Tar {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final TarArchiveOutputStream out = new TarArchiveOutputStream(bytes, "UTF-8");

        Tar() {
            out.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
        }

        Tar file(String name, byte[] data, int mode) throws IOException {
            TarArchiveEntry e = new TarArchiveEntry(name);
            e.setSize(data.length);
            e.setMode(mode);
            out.putArchiveEntry(e);
            out.write(data);
            out.closeArchiveEntry();
            return this;
        }

        Tar file(String name, String text) throws IOException {
            return file(name, text.getBytes(UTF_8), 0644);
        }

        Tar dir(String name) throws IOException {
            out.putArchiveEntry(new TarArchiveEntry(name + "/"));
            out.closeArchiveEntry();
            return this;
        }

        Tar link(String name, String target, byte type) throws IOException {
            TarArchiveEntry e = new TarArchiveEntry(name, type);
            e.setLinkName(target);
            out.putArchiveEntry(e);
            out.closeArchiveEntry();
            return this;
        }

        byte[] done() throws IOException {
            out.close();
            return bytes.toByteArray();
        }
    }

    private static ImageSource image(byte[]... layers) throws IOException {
        Tar t = new Tar();
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < layers.length; i++) {
            t.file("l" + i + ".tar", layers[i], 0644);
            names.append(i == 0 ? "" : ",").append("\"id").append(i).append("/layer.tar\"");
            t.link("id" + i + "/layer.tar", "../l" + i + ".tar", TarConstants.LF_SYMLINK);
        }
        t.file("c.json", "{\"history\":[{\"created_by\":\"ADD base\"},{\"created_by\":\"ENV x\",\"empty_layer\":true},"
                + "{\"created_by\":\"RUN two\"}]}");
        t.file("manifest.json", "[{\"Config\":\"c.json\",\"Layers\":[" + names + "]}]");
        return ImageSource.read(new ByteArrayInputStream(t.done()), "test", n -> { });
    }

    private static String text(ImageSource s, String path) throws IOException {
        try (Content c = s.open(s.resolve(path))) {
            return new String(c.head(1000), UTF_8);
        }
    }

    private static String names(ImageSource s, String dir) throws IOException {
        return s.list(dir).stream().map(Entry::name).collect(Collectors.joining(" "));
    }

    @Test
    void mergesLayersAndWhiteouts() throws IOException {
        ImageSource s = image(
                new Tar().dir("./etc").file("./etc/a", "a1").file("./etc/b", "b1")
                        .dir("opt").file("opt/old", "x").file("dir/f", "f").file("keep", "k").done(),
                new Tar().file("etc/a", "a2").file("etc/.wh.b", "")
                        // The opaque marker comes last but must not hide this layer's own file
                        .file("opt/new", "n").file("opt/.wh..wh..opq", "")
                        .file("dir", "now a file").done());
        assertEquals("a", names(s, "/etc"));
        assertEquals("a2", text(s, "/etc/a"));
        assertEquals(2, s.resolve("/etc/a").layer());
        assertEquals(1, s.resolve("/keep").layer());
        assertEquals("new", names(s, "/opt"));
        assertEquals("now a file", text(s, "/dir"));
        assertEquals("RUN two", s.layerCommand(2));

        ImageSource.LayerInfo one = s.layers().get(0);
        ImageSource.LayerInfo two = s.layers().get(1);
        assertEquals("5 0 0", one.added() + " " + one.changed() + " " + one.removed());
        // Changed: etc/a. Added: opt/new and dir. Removed: etc/b, opt/old and dir/f.
        assertEquals("2 1 3", two.added() + " " + two.changed() + " " + two.removed());
        assertEquals(7, one.size());
        assertEquals(one.size() + two.size(), two.imageSize());
        assertTrue(s.isFromLayer(s.resolve("/etc"), 2));
        assertFalse(s.isFromLayer(s.resolve("/etc/a"), 1));
        assertFalse(s.isFromLayer(s.resolve("/keep"), 2));
        s.release();
    }

    @Test
    void keepsOldVersions() throws IOException {
        ImageSource s = image(
                new Tar().file("etc/a", "a1").file("app/secret", "key").file("d/x", "xx").file("d/y", "y")
                        .file("orig", "linked").link("hard", "orig", TarConstants.LF_LINK).done(),
                new Tar().file("etc/a", "a2").file("app/.wh.secret", "").file(".wh.orig", "").done(),
                new Tar().file("etc/a", "a3").file("d/.wh..wh..opq", "").file("d/x", "new").done());
        assertEquals(List.of("/app/secret 1 2 true", "/d/x 1 3 false", "/d/y 1 3 true", "/etc/a 1 2 false",
                        "/etc/a 2 3 false", "/orig 1 2 true"),
                s.oldVersions("/").stream().map(v -> v.entry().path() + " " + v.entry().layer() + " " + v.endedBy()
                        + " " + v.deleted()).toList());
        assertEquals("key", text(s.open(s.oldVersions("/app").getFirst())));
        List<ImageSource.OldVersion> a = s.oldVersions("/etc/a");
        assertEquals(2, a.size());
        assertEquals("a1", text(s.open(a.get(0))));
        assertEquals("a2", text(s.openReplacement(a.get(0))));
        assertEquals("a3", text(s.openReplacement(a.get(1))));
        assertEquals("a3", text(s, "/etc/a"));
        assertThrows(IOException.class, () -> s.openReplacement(s.oldVersions("/app/secret").getFirst()));
        assertTrue(s.oldVersions("/et").isEmpty());
        // Without "orig", whose data is still used by "hard"
        assertEquals(3 + 2 + 1 + 2 + 2, s.spaceOf(s.oldVersions("/")));
        s.release();
    }

    private static String text(Content content) throws IOException {
        try (content) {
            return new String(content.head(1000), UTF_8);
        }
    }

    @Test
    void shortensBuildSteps() {
        assertEquals("apk add x && y", shorten("RUN /bin/sh -c apk add x   \t&& y # buildkit"));
        assertEquals("CMD [\"sh\"]", shorten("/bin/sh -c #(nop)  CMD [\"sh\"]"));
        assertEquals("make", shorten("RUN |2 A=1 B=x y /bin/sh -c make # buildkit"));
        assertEquals("COPY a b", shorten("COPY a b # buildkit"));
    }

    private static String shorten(String command) {
        return new ImageSource.LayerInfo(1, command, java.time.Instant.EPOCH, 0, 0, 0, 0, 0).shortCommand();
    }

    @Test
    void followsLinksInsideImage() throws IOException {
        ImageSource s = image(
                new Tar().dir("usr").dir("usr/bin").file("usr/bin/sh", "shell")
                        .link("bin", "usr/bin", TarConstants.LF_SYMLINK)
                        .link("abs", "/bin/sh", TarConstants.LF_SYMLINK)
                        .link("escape", "../../../usr/bin/sh", TarConstants.LF_SYMLINK)
                        .link("loop", "loop", TarConstants.LF_SYMLINK)
                        .link("hard", "usr/bin/sh", TarConstants.LF_LINK).done(),
                new Tar().file("bin/extra", "via symlink").done());
        assertEquals("/usr/bin", s.resolve("/bin").path());
        assertEquals("shell", text(s, "/abs"));
        assertEquals("shell", text(s, "/escape"));
        assertEquals("shell", text(s, "/hard"));
        assertEquals("via symlink", text(s, "/usr/bin/extra"));
        assertThrows(IOException.class, () -> s.resolve("/loop"));
        s.release();
    }

    @Test
    void readsCompressedAndEmptyLayers() throws IOException {
        ByteArrayOutputStream gz = new ByteArrayOutputStream();
        try (OutputStream o = new GZIPOutputStream(gz)) {
            o.write(new Tar().file("g", "gzip").done());
        }
        ByteArrayOutputStream zst = new ByteArrayOutputStream();
        try (OutputStream o = new ZstdCompressorOutputStream(zst)) {
            o.write(new Tar().file("z", "zstd").done());
        }
        ImageSource s = image(gz.toByteArray(), new byte[1024], zst.toByteArray());
        assertEquals("gzip", text(s, "/g"));
        assertEquals("zstd", text(s, "/z"));
        s.release();
    }

    @Test
    void rejectsOtherArchives() throws IOException {
        byte[] tar = new Tar().file("x", "y").done();
        IOException e = assertThrows(IOException.class,
                () -> ImageSource.read(new ByteArrayInputStream(tar), "bad", n -> { }));
        assertTrue(e.getMessage().contains("manifest.json"));
    }

    @Test
    void comparesTrees() throws IOException {
        ImageSource a = image(new Tar().file("same", "1").file("size", "1").file("bytes", "abc")
                .file("d/mode", "m").file("gone/x", "1").file("gone/y", "22")
                .link("ln", "a", TarConstants.LF_SYMLINK).done());
        ImageSource b = image(new Tar().file("same", "1").file("size", "12").file("bytes", "abX")
                .file("d/mode", "m".getBytes(UTF_8), 0755).file("new", "1")
                .link("ln", "b", TarConstants.LF_SYMLINK).done());
        Comparison c = Comparison.run(a, "/", b, "/", p -> { });
        assertEquals(List.of("bytes CHANGED", "d/mode METADATA", "gone ONLY_LEFT", "ln CHANGED",
                        "new ONLY_RIGHT", "size CHANGED"),
                c.differences().stream().map(d -> d.path() + " " + d.status().name()).toList());
        assertEquals(1, c.identical());
        assertTrue(c.differences().get(0).detail().endsWith("0x2"));
        assertEquals(Status.CONTAINS, c.statusOf(true, "/d"));
        assertEquals(Status.ONLY_LEFT, c.statusOf(true, "/gone/x"));
        assertNull(c.statusOf(true, "/same"));
        Comparison sub = Comparison.run(a, "/d", b, "/", p -> { });
        assertEquals("/mode", sub.counterpart(true, "/d/mode"));
        assertEquals("/d/x/y", sub.counterpart(false, "/x/y"));
        assertEquals("/", sub.counterpart(true, "/d"));
        assertEquals("/dx", sub.counterpart(true, "/dx"));
        a.release();
        b.release();
    }

    @Test
    void alignsText() {
        List<String> l = List.of("a", "b", "c", "d", "e");
        List<String> r = List.of("a", "x", "c", "e", "f");
        String s = TextDiff.align(l, r).stream()
                .map(x -> x.left() + ":" + x.right() + x.kind().name().charAt(0)).collect(Collectors.joining(" "));
        assertEquals("0:0E 1:1C 2:2E 3:-1R 4:3E -1:4A", s);
        assertEquals(5, TextDiff.align(l, l).size());
        assertEquals(3, TextDiff.align(List.of("a", "a"), List.of("a", "a", "a")).size());
    }
}
