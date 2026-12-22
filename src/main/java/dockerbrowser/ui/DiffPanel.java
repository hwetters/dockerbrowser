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

import dockerbrowser.compare.TextDiff;
import dockerbrowser.compare.TextDiff.Kind;
import dockerbrowser.compare.TextDiff.Row;
import dockerbrowser.vfs.Content;

import javax.swing.BorderFactory;
import javax.swing.BoundedRangeModel;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JToolBar;
import javax.swing.ScrollPaneConstants;
import java.awt.BorderLayout;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Side by side difference between two files, as text and as hex. */
final class DiffPanel extends JPanel {

    /** Prepared off the event thread. */
    record Loaded(Content left, Content right, ViewerPanel.Text leftText, ViewerPanel.Text rightText,
                  List<Row> rows, List<String> leftLines, List<String> rightLines, long firstDifference) {
    }

    private final Loaded data;
    private final JTabbedPane tabs = new JTabbedPane();
    private final JLabel status = new JLabel();
    private final List<Integer> changes = new ArrayList<>();
    private int change = -1;
    private TextArea leftArea;
    private JScrollPane leftScroll;
    private HexView leftHex;
    private HexView rightHex;

    DiffPanel(String leftTitle, String rightTitle, Loaded data) {
        super(new BorderLayout());
        this.data = data;
        for (int i = 0; i < data.rows.size(); i++) {
            if (data.rows.get(i).kind() != Kind.EQUAL && (i == 0 || data.rows.get(i - 1).kind() == Kind.EQUAL)) {
                changes.add(i);
            }
        }
        tabs.addTab("Text", split(leftTitle, rightTitle, createText()));
        tabs.addTab("Hex", split(leftTitle, rightTitle, createHex()));
        tabs.setSelectedIndex(data.leftText.binary() || data.rightText.binary() ? 1 : 0);

        JToolBar bar = new JToolBar();
        bar.setFloatable(false);
        bar.add(Ui.action("◀ Previous difference", () -> step(-1)));
        bar.add(Ui.action("Next difference ▶", () -> step(1)));
        tabs.addChangeListener(e -> bar.getComponent(0).setEnabled(tabs.getSelectedIndex() == 0));
        bar.getComponent(0).setEnabled(tabs.getSelectedIndex() == 0);

        status.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
        status.setText(summary());
        add(bar, BorderLayout.PAGE_START);
        add(tabs);
        add(status, BorderLayout.PAGE_END);
        Ui.bind(this, WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, "F7", () -> step(-1));
        Ui.bind(this, WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, "F8", () -> step(1));
    }

    private String summary() {
        if (data.firstDifference < 0) {
            return "The files are identical";
        }
        String s = changes.isEmpty() ? "Text looks equal, but bytes differ (see Hex)"
                : changes.size() + (changes.size() == 1 ? " change" : " changes") + " in text";
        String note = data.leftText.note().isEmpty() ? data.rightText.note() : data.leftText.note();
        return s + String.format("; first differing byte at 0x%X", data.firstDifference)
                + (note.isEmpty() ? "" : ". Text tab: " + note);
    }

    static Loaded load(Content left, Content right) throws IOException {
        ViewerPanel.Text l = ViewerPanel.decode(left);
        ViewerPanel.Text r = ViewerPanel.decode(right);
        List<String> ll = TextDiff.lines(l.text());
        List<String> rl = TextDiff.lines(r.text());
        return new Loaded(left, right, l, r, TextDiff.align(ll, rl), ll, rl,
                HexView.nextDifference(left, right, -1));
    }

    private static JSplitPane split(String leftTitle, String rightTitle, JComponent[] sides) {
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, titled(leftTitle, sides[0]),
                titled(rightTitle, sides[1]));
        split.setResizeWeight(0.5);
        return split;
    }

    private static JComponent titled(String title, JComponent c) {
        JLabel label = new JLabel(title);
        label.setToolTipText(title);
        label.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
        JPanel p = new JPanel(new BorderLayout());
        p.add(label, BorderLayout.PAGE_START);
        p.add(c);
        // Equal halves, however wide the content is
        p.setPreferredSize(new java.awt.Dimension(Ui.scale(500), Ui.scale(500)));
        p.setMinimumSize(new java.awt.Dimension(Ui.scale(50), 0));
        return p;
    }

    private JComponent[] createText() {
        leftArea = area(true);
        TextArea rightArea = area(false);
        leftScroll = leftArea.inScrollPane(i -> data.rows.get(i).left() + 1);
        JScrollPane rightScroll = rightArea.inScrollPane(i -> data.rows.get(i).right() + 1);
        for (JScrollPane p : List.of(leftScroll, rightScroll)) {
            p.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_ALWAYS);
        }
        synchronize(leftScroll.getVerticalScrollBar(), rightScroll.getVerticalScrollBar());
        synchronize(leftScroll.getHorizontalScrollBar(), rightScroll.getHorizontalScrollBar());
        return new JComponent[]{leftScroll, rightScroll};
    }

    private TextArea area(boolean left) {
        List<String> lines = left ? data.leftLines : data.rightLines;
        StringBuilder text = new StringBuilder();
        for (Row row : data.rows) {
            int n = left ? row.left() : row.right();
            // One appended newline per row keeps rows and lines aligned
            text.append(n < 0 ? "" : lines.get(n)).append('\n');
        }
        if (!text.isEmpty()) {
            text.setLength(text.length() - 1);
        }
        TextArea area = new TextArea(text.toString());
        area.setLineColor(i -> {
            if (i >= data.rows.size()) {
                return null;
            }
            Row row = data.rows.get(i);
            return Ui.background(row.kind(), (left ? row.left() : row.right()) < 0);
        });
        return area;
    }

    /** Keeps two bars together, letting the one with the longer range go further. */
    private static void synchronize(JScrollBar a, JScrollBar b) {
        boolean[] busy = new boolean[1];
        a.addAdjustmentListener(e -> follow(a, b, busy));
        b.addAdjustmentListener(e -> follow(b, a, busy));
    }

    private static void follow(JScrollBar from, JScrollBar to, boolean[] busy) {
        if (!busy[0]) {
            busy[0] = true;
            to.setValue(from.getValue());
            busy[0] = false;
        }
    }

    private JComponent[] createHex() {
        BoundedRangeModel scroll = HexView.newScrollModel();
        leftHex = new HexView(data.left, data.right, scroll);
        rightHex = new HexView(data.right, data.left, scroll);
        return new JComponent[]{leftHex.withScrollBar(), rightHex.withScrollBar()};
    }

    void showFirst() {
        if (data.firstDifference >= 0) {
            showHex(data.firstDifference);
        }
        if (!changes.isEmpty()) {
            change = -1;
            stepText(1);
        }
    }

    private void step(int direction) {
        if (tabs.getSelectedIndex() == 0) {
            stepText(direction);
        } else if (direction > 0) {
            long from = leftHex.foundAt();
            Ui.run(() -> HexView.nextDifference(data.left, data.right, from), at -> {
                if (at < 0) {
                    status.setText("No more differences");
                } else {
                    showHex(at);
                    status.setText(String.format("Difference at 0x%X", at));
                }
            }, e -> status.setText(Ui.message(e)));
        }
    }

    private void stepText(int direction) {
        int next = change + direction;
        if (next < 0 || next >= changes.size()) {
            status.setText(changes.isEmpty() ? summary() : "No more differences");
            return;
        }
        change = next;
        JScrollBar bar = leftScroll.getVerticalScrollBar();
        bar.setValue(changes.get(change) * leftArea.lineHeight() - bar.getVisibleAmount() / 3);
        status.setText("Change " + (change + 1) + " of " + changes.size() + " · " + summary());
    }

    private void showHex(long at) {
        leftHex.show(at, 1);
        rightHex.show(at, 1);
    }
}
