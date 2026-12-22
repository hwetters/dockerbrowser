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

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Random access, read-only file content. Must be closed. */
public abstract class Content implements Closeable {

    public abstract long size();

    /** Reads up to {@code len} bytes at {@code pos}; returns -1 at the end. */
    public abstract int read(long pos, byte[] buf, int off, int len) throws IOException;

    @Override
    public void close() throws IOException {
    }

    /** Fills as much of {@code buf} as possible and returns the number of bytes read (0 at the end). */
    public int readFully(long pos, byte[] buf) throws IOException {
        int n = 0;
        while (n < buf.length) {
            int r = read(pos + n, buf, n, buf.length - n);
            if (r < 0) {
                break;
            }
            n += r;
        }
        return n;
    }

    public byte[] head(int max) throws IOException {
        byte[] buf = new byte[(int) Math.min(max, size())];
        int n = readFully(0, buf);
        return n == buf.length ? buf : java.util.Arrays.copyOf(buf, n);
    }

    /** A section of a file on disk. The file is held open until close. */
    public static Content ofFile(Path file, long offset, long size) throws IOException {
        FileChannel ch = FileChannel.open(file, StandardOpenOption.READ);
        return new Content() {
            @Override
            public long size() {
                return size;
            }

            @Override
            public int read(long pos, byte[] buf, int off, int len) throws IOException {
                if (pos >= size) {
                    return -1;
                }
                return ch.read(ByteBuffer.wrap(buf, off, (int) Math.min(len, size - pos)), offset + pos);
            }

            @Override
            public void close() throws IOException {
                ch.close();
            }
        };
    }

    public static Content ofBytes(byte[] data) {
        return new Content() {
            @Override
            public long size() {
                return data.length;
            }

            @Override
            public int read(long pos, byte[] buf, int off, int len) {
                if (pos >= data.length) {
                    return -1;
                }
                int n = (int) Math.min(len, data.length - pos);
                System.arraycopy(data, (int) pos, buf, off, n);
                return n;
            }
        };
    }

    /** Reads at most {@code max} bytes of a stream whose length is not known, such as a /proc file. */
    static Content ofStream(InputStream in, int max) throws IOException {
        return ofBytes(in.readNBytes(max));
    }
}
