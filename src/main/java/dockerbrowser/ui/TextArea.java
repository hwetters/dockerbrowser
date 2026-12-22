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

import javax.swing.JComponent;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.UIManager;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Rectangle;
import java.util.function.IntFunction;
import java.util.function.IntUnaryOperator;

/** Read-only, unwrapped text with line numbers and optional line backgrounds. */
final class TextArea extends JTextArea {

    private IntFunction<Color> lineColor = line -> null;

    TextArea(String text) {
        super(text);
        setEditable(false);
        setOpaque(false);
        setTabSize(4);
        setCaretPosition(0);
        // Read-only areas hide the caret by default, which makes keyboard selection awkward
        addFocusListener(new java.awt.event.FocusAdapter() {
            @Override
            public void focusGained(java.awt.event.FocusEvent e) {
                getCaret().setVisible(true);
            }
        });
    }

    @Override
    public void updateUI() {
        super.updateUI();
        setFont(Ui.mono());
    }

    void setLineColor(IntFunction<Color> lineColor) {
        this.lineColor = lineColor;
    }

    int lineHeight() {
        return getRowHeight();
    }

    @Override
    protected void paintComponent(Graphics g) {
        Rectangle clip = g.getClipBounds();
        g.setColor(UIManager.getColor("Table.background"));
        g.fillRect(clip.x, clip.y, clip.width, clip.height);
        int h = getRowHeight();
        int top = getInsets().top;
        int last = Math.min(getLineCount() - 1, (clip.y + clip.height - top) / h);
        for (int i = Math.max(0, (clip.y - top) / h); i <= last; i++) {
            Color c = lineColor.apply(i);
            if (c != null) {
                g.setColor(c);
                g.fillRect(clip.x, top + i * h, clip.width, h);
            }
        }
        super.paintComponent(g);
    }

    /** @param number maps a row to its 1-based line number, or 0 for none */
    JScrollPane inScrollPane(IntUnaryOperator number) {
        JScrollPane pane = new JScrollPane(this);
        pane.setRowHeaderView(new Gutter(number));
        return pane;
    }

    private final class Gutter extends JComponent {
        private final IntUnaryOperator number;

        Gutter(IntUnaryOperator number) {
            this.number = number;
        }

        @Override
        public Dimension getPreferredSize() {
            int digits = Math.max(3, String.valueOf(TextArea.this.getLineCount()).length());
            return new Dimension(getFontMetrics(TextArea.this.getFont()).charWidth('0') * (digits + 2),
                    TextArea.this.getPreferredSize().height);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Rectangle clip = g.getClipBounds();
            g.setColor(UIManager.getColor("Panel.background"));
            g.fillRect(clip.x, clip.y, clip.width, clip.height);
            g.setColor(Ui.muted());
            g.setFont(TextArea.this.getFont());
            FontMetrics fm = g.getFontMetrics();
            int h = lineHeight();
            int top = TextArea.this.getInsets().top;
            int last = Math.min(TextArea.this.getLineCount() - 1, (clip.y + clip.height - top) / h);
            for (int i = Math.max(0, (clip.y - top) / h); i <= last; i++) {
                int n = number.applyAsInt(i);
                if (n > 0) {
                    String s = String.valueOf(n);
                    g.drawString(s, getWidth() - fm.charWidth('0') - fm.stringWidth(s), top + i * h + fm.getAscent());
                }
            }
        }
    }
}
