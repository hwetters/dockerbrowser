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

import dockerbrowser.ImageTest.Tar;
import dockerbrowser.compare.Comparison;
import dockerbrowser.rebuild.Rebuild;
import dockerbrowser.rebuild.Rebuild.Method;
import dockerbrowser.vfs.ImageSource;
import org.apache.commons.compress.archivers.tar.TarConstants;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class RebuildTest {

    private static final String BASE_STEPS = "{'created_by':'/bin/sh -c #(nop) ADD file:1 in / '},"
            + "{'created_by':'/bin/sh -c #(nop)  CMD [\\'sh\\']','empty_layer':true}";
    private static final String BASE_CONFIG = "'Env':['PATH=/bin'],'Cmd':['sh']";

    @TempDir
    Path temp;

    /** @param json with single quotes for double ones */
    private static ImageSource image(String label, String config, String history, String diffIds, byte[]... layers)
            throws IOException {
        String json = "{'config':{" + config + "},'history':[" + history + "],'rootfs':{'diff_ids':[" + diffIds + "]}}";
        List<ImageSource.Layer> sources = java.util.Arrays.stream(layers)
                .map(l -> (ImageSource.Layer) () -> new ByteArrayInputStream(l)).toList();
        return ImageSource.read(label, json.replace("\\'", "\\\"").replace('\'', '"'), sources, n -> { });
    }

    private static byte[] baseLayer() throws IOException {
        return new Tar().dir("etc").file("etc/a", "a1").file("etc/gone", "x").dir("bin").file("swap", "file").done();
    }

    private static ImageSource base() throws IOException {
        return image("docker:base:1", BASE_CONFIG, BASE_STEPS, "'sha256:1'", baseLayer());
    }

    private static final String STEPS = BASE_STEPS
            + ",{'created_by':'ENV V=1 W=a b','empty_layer':true}"
            + ",{'created_by':'RUN |1 X=y z /bin/sh -c set -e;     echo \\'a    b\\'     # no # buildkit'}"
            + ",{'created_by':'COPY conf /etc/ # buildkit'}"
            + ",{'created_by':'bazel build'}";
    private static final String CONFIG = "'Env':['PATH=/bin','V=1','W=a b','M=$x\\n\\nRUN evil'],"
            + "'Entrypoint':['/run'],'User':'app','ExposedPorts':{'80/tcp':{}}";

    private static ImageSource derived() throws IOException {
        return image("docker:app:2", CONFIG, STEPS, "'sha256:1','sha256:2','sha256:3','sha256:4'", baseLayer(),
                new Tar().file("made", "by run").done(),
                new Tar().dir("etc").file("etc/conf", "c").done(),
                new Tar().file("etc/.wh.gone", "").file("etc/a", "a2").file(".wh.swap", "").dir("swap")
                        .file("swap/in", "i").link("ln", "/etc/a", TarConstants.LF_SYMLINK).done());
    }

    @Test
    void writesRecordedSteps() throws IOException {
        ImageSource base = base();
        ImageSource app = derived();
        assertTrue(Rebuild.isBuiltOn(app, base));
        assertFalse(Rebuild.isBuiltOn(base, app));
        assertEquals(Method.STEPS, Rebuild.methods(app, base).getFirst());
        Rebuild.Result r = Rebuild.create(app, base, Method.STEPS, s -> { });
        assertEquals("""
                # Recreates docker:app:2
                # Written by Docker Browser: recorded build steps
                FROM base:1
                ENV V="1"
                ENV W="a b"

                ARG X="y z"
                RUN set -e; \\
                    echo "a \\
                   b"     # no

                # Layer 3: COPY conf /etc/ # buildkit
                #   /etc/conf
                COPY layer-3/ /

                # Layer 4: bazel build
                RUN ["rm", "-rf", "--", \\
                    "/etc/gone", \\
                    "/swap"]
                #   /etc/a
                #   /swap/in
                #   /ln
                ADD layer-4.tar /

                ENV M="\\$x RUN evil"
                EXPOSE 80/tcp
                USER app
                ENTRYPOINT ["/run"]
                """, r.dockerfile());

        Path dir = temp.resolve("out");
        Rebuild.save(r, dir, s -> { });
        assertEquals("c", Files.readString(dir.resolve("layer-3/etc/conf")));
        assertEquals(r.dockerfile(), Files.readString(dir.resolve("Dockerfile")));
        assertThrows(IOException.class, () -> Rebuild.save(r, dir, s -> { }));
        base.release();
        app.release();
    }

    /** What the Dockerfile does, applied by hand. */
    @Test
    void copiesAllDifferences() throws IOException {
        ImageSource base = base();
        ImageSource app = derived();
        Rebuild.Result r = Rebuild.create(app, base, Method.FILES, s -> { });
        assertTrue(r.dockerfile().contains("\"/swap\"]"), r.dockerfile());
        assertTrue(r.dockerfile().contains("\"/etc/gone\"]"), r.dockerfile());
        Path dir = temp.resolve("out");
        Rebuild.save(r, dir, s -> { });
        ImageSource rebuilt = image("rebuilt", "", "", "", baseLayer(),
                new Tar().file(".wh.swap", "").file("etc/.wh.gone", "").done(),
                Files.readAllBytes(dir.resolve("files.tar")));
        Comparison c = Comparison.run(app, "/", rebuilt, "/", d -> { });
        assertEquals(List.of(), c.differences());

        Rebuild.Result scratch = Rebuild.create(app, null, Method.FILES, s -> { });
        assertTrue(scratch.dockerfile().contains("FROM scratch\n"));
        assertFalse(scratch.dockerfile().contains("\nRUN"), scratch.dockerfile());
        base.release();
        app.release();
        rebuilt.release();
    }

    private static byte[] dpkg(String status, String states, String... files) throws IOException {
        Tar t = new Tar().dir("usr/bin").file("usr/bin/apt-get", "").link("bin", "usr/bin", TarConstants.LF_SYMLINK)
                .file("var/lib/dpkg/status", status).file("var/lib/apt/extended_states", states)
                .file("var/lib/dpkg/info/tool.list", "/.\n/bin\n/bin/tool\n/etc/tool.conf\n")
                .file("var/lib/dpkg/info/libx:amd64.list", "/usr\n/usr/lib\n/usr/lib/libx.so\n");
        for (String f : files) {
            t.file(f, "content of " + f);
        }
        return t.done();
    }

    @Test
    void installsPackages() throws IOException {
        String installed = "Status: install ok installed\nArchitecture: amd64\nVersion: 1\n";
        String old = "Package: old\n" + installed;
        ImageSource base = image("docker:base:1", "", "", "'sha256:1'", dpkg(old, ""),
                new Tar().file("etc/os-release", "ID=x\nVERSION_ID=\"2\"\n").done());
        ImageSource app = image("docker:app:1", "", "", "'sha256:9'",
                dpkg(old + "\nPackage: tool\n" + installed + "\nPackage: libx\n" + installed + "\nPackage: $(evil)\n"
                                + installed, "Package: libx\nAuto-Installed: 1\n",
                        "usr/bin/tool", "etc/tool.conf", "usr/lib/libx.so", "app/mine"),
                new Tar().file("etc/os-release", "ID=x\nVERSION_ID=\"1\"\n").done());
        assertEquals(List.of(Method.PACKAGES, Method.FILES), Rebuild.methods(app, base));
        Rebuild.Result r = Rebuild.create(app, base, Method.PACKAGES, s -> { });
        assertTrue(r.dockerfile().contains("--no-install-recommends \\\n        tool \\\n    && rm"), r.dockerfile());
        assertFalse(r.dockerfile().contains("evil"));
        List<String> copied = r.artifacts().stream().flatMap(a -> a.files().stream())
                .map(f -> f.path()).filter(p -> p.lastIndexOf('/') > 0).toList();
        assertEquals(List.of("/app/mine", "/etc/os-release", "/etc/tool.conf", "/usr/lib"), copied);
        assertTrue(r.notes().getFirst().startsWith("The image is x 1, but the base image is x 2."), r.notes().toString());
        base.release();
        app.release();
    }
}
