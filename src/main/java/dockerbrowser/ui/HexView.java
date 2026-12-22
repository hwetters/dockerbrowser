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
package dockerbrowser.ui;

import dockerbrowser.vfs.Content;

import javax.swing.BoundedRangeModel;
import javax.swing.DefaultBoundedRangeModel;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JScrollBar;
import javax.swing.UIManager;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;

/**
 * Hex dump that reads only what is visible, so file size does not matter. Two views sharing
 * a scroll model, each given the other's content, make a hex diff.
 */
final class HexView extends JComponent {

    private static final int COLUMNS = 16;

    private final Content content;
    private final Content other;
    private final BoundedRangeModel scroll;
    private long foundAt = -1;
    private int foundLength;

    /** @param other content to highlight differences against, or null */
    HexView(Content content, Content other, BoundedRangeModel scroll) {
        this.content = content;
        this.other = other;
        this.scroll = scroll;
        updateUI(); // JComponent does not call this by itself
        setFocusable(true);
        scroll.addChangeListener(e -> repaint());
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                updateRange();
            }
        });
        addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                requestFocusInWindow();
            }
        });
        addMouseWheelListener(e -> move((long) e.getWheelRotation() * 3));
        Ui.bind(this, WHEN_FOCUSED, "UP", () -> move(-1));
        Ui.bind(this, WHEN_FOCUSED, "DOWN", () -> move(1));
        Ui.bind(this, WHEN_FOCUSED, "PAGE_UP", () -> move(-scroll.getExtent()));
        Ui.bind(this, WHEN_FOCUSED, "PAGE_DOWN", () -> move(scroll.getExtent()));
        Ui.bind(this, WHEN_FOCUSED, "HOME", () -> scroll.setValue(0));
        Ui.bind(this, WHEN_FOCUSED, "END", () -> scroll.setValue(scroll.getMaximum()));
    }

    static BoundedRangeModel newScrollModel() {
        return new DefaultBoundedRangeModel(0, 1, 0, 1);
    }

    JPanel withScrollBar() {
        JScrollBar bar = new JScrollBar();
        bar.setModel(scroll);
        JPanel p = new JPanel(new BorderLayout());
        p.add(this);
        p.add(bar, BorderLayout.LINE_END);
        return p;
    }

    /** Scrolls to an offset and highlights {@code length} bytes there. */
    void show(long offset, int length) {
        foundAt = offset;
        foundLength = length;
        long row = offset / COLUMNS;
        if (row < scroll.getValue() || row >= (long) scroll.getValue() + scroll.getExtent()) {
            scroll.setValue((int) Math.min(Integer.MAX_VALUE, Math.max(0, row - scroll.getExtent() / 3)));
        }
        repaint();
    }

    long foundAt() {
        return foundAt;
    }

    private long dataSize() {
        return other == null ? content.size() : Math.max(content.size(), other.size());
    }

    private void move(long rows) {
        scroll.setValue((int) Math.max(0, Math.min(scroll.getMaximum(), scroll.getValue() + rows)));
    }

    private void updateRange() {
        int rows = (int) Math.max(1, Math.min(Integer.MAX_VALUE, (dataSize() + COLUMNS - 1) / COLUMNS));
        int visible = Math.min(rows, Math.max(1, getHeight() / getFontMetrics(getFont()).getHeight()));
        scroll.setRangeProperties(Math.min(scroll.getValue(), rows - visible), visible, 0, rows, false);
    }

    @Override
    public void updateUI() {
        setFont(Ui.mono());
    }

    private int addressDigits() {
        return Math.max(8, Long.toHexString(dataSize()).length());
    }

    /** Text column of a byte in the hex part; there is an extra gap after eight bytes. */
    private int hexColumn(int i) {
        return addressDigits() + 2 + i * 3 + (i >= 8 ? 1 : 0);
    }

    private int asciiColumn(int i) {
        return hexColumn(COLUMNS) + 1 + i;
    }

    @Override
    public Dimension getPreferredSize() {
        FontMetrics fm = getFontMetrics(getFont());
        return new Dimension(fm.charWidth('0') * (asciiColumn(COLUMNS) + 2), fm.getHeight() * 30);
    }

    @Override
    protected void paintComponent(Graphics g) {
        g.setColor(UIManager.getColor("Table.background"));
        g.fillRect(0, 0, getWidth(), getHeight());
        g.setFont(getFont());
        Object hints = java.awt.Toolkit.getDefaultToolkit().getDesktopProperty("awt.font.desktophints");
        if (hints instanceof java.util.Map<?, ?> map) {
            ((java.awt.Graphics2D) g).addRenderingHints(map);
        }
        FontMetrics fm = g.getFontMetrics();
        int cw = fm.charWidth('0');
        int h = fm.getHeight();
        int rows = getHeight() / h + 1;
        long start = (long) scroll.getValue() * COLUMNS;
        byte[] mine = new byte[rows * COLUMNS];
        byte[] theirs = other == null ? null : new byte[rows * COLUMNS];
        int n;
        int m = 0;
        try {
            n = content.readFully(start, mine);
            if (other != null) {
                m = other.readFully(start, theirs);
            }
        } catch (IOException e) {
            g.setColor(UIManager.getColor("Label.foreground"));
            g.drawString(Ui.message(e), cw, h);
            return;
        }
        for (int row = 0; row * COLUMNS < Math.max(n, m); row++) {
            int y = row * h;
            char[] line = new char[asciiColumn(COLUMNS)];
            java.util.Arrays.fill(line, ' ');
            for (int i = 0; i < COLUMNS; i++) {
                int at = row * COLUMNS + i;
                long offset = start + at;
                boolean found = foundAt >= 0 && offset >= foundAt && offset < foundAt + foundLength;
                boolean differs = other != null && at < Math.max(n, m)
                        && (at >= n || at >= m || mine[at] != theirs[at]);
                if (found || differs) {
                    g.setColor(found ? Ui.found() : Ui.byteDifference());
                    g.fillRect(cw + hexColumn(i) * cw - cw / 2, y, cw * 3, h);
                    g.fillRect(cw + asciiColumn(i) * cw, y, cw, h);
                }
                if (at < n) {
                    int b = mine[at] & 0xff;
                    line[hexColumn(i)] = Character.forDigit(b >> 4, 16);
                    line[hexColumn(i) + 1] = Character.forDigit(b & 15, 16);
                    line[asciiColumn(i)] = b >= 32 && b < 127 ? (char) b : '.';
                }
            }
            g.setColor(Ui.muted());
            g.drawString(String.format("%0" + addressDigits() + "x", start + row * COLUMNS), cw, y + fm.getAscent());
            g.setColor(UIManager.getColor("Label.foreground"));
            g.drawChars(line, 0, line.length, cw, y + fm.getAscent());
        }
    }

    // ---- Searching ----

    /** Offset of the pattern at or after {@code from}, or -1. */
    static long find(Content c, byte[] pattern, long from) throws IOException {
        if (pattern.length == 0) {
            return -1;
        }
        byte[] buf = new byte[(1 << 16) + pattern.length - 1];
        for (long pos = from; ; pos += 1 << 16) {
            int n = c.readFully(pos, buf);
            outer:
            for (int i = 0; i <= n - pattern.length; i++) {
                for (int k = 0; k < pattern.length; k++) {
                    if (buf[i + k] != pattern[k]) {
                        continue outer;
                    }
                }
                return pos + i;
            }
            if (n < buf.length) {
                return -1;
            }
        }
    }

    /**
     * Start of the next differing range after {@code after}, or -1 if there is none. The range
     * that {@code after} itself is in is skipped; pass -1 to find the first one.
     */
    static long nextDifference(Content a, Content b, long after) throws IOException {
        long size = Math.max(a.size(), b.size());
        long common = Math.min(a.size(), b.size());
        byte[] ba = new byte[1 << 16];
        byte[] bb = new byte[1 << 16];
        boolean skipping = after >= 0;
        for (long pos = Math.max(0, after); pos < common; pos += ba.length) {
            int n = Math.min(a.readFully(pos, ba), b.readFully(pos, bb));
            for (int i = 0; i < n && pos + i < common; i++) {
                boolean differs = ba[i] != bb[i];
                if (differs && !skipping) {
                    return pos + i;
                }
                skipping &= differs;
            }
        }
        return common < size && after < common && !skipping ? common : -1;
    }
}
