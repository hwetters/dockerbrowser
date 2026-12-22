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

import javax.imageio.ImageIO;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.JToolBar;
import javax.swing.SwingConstants;
import java.awt.BorderLayout;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Locale;

/** Shows one file as text, hex dump or picture. */
final class ViewerPanel extends JPanel {

    static final int TEXT_LIMIT = 5 << 20;
    private static final int PICTURE_LIMIT = 50 << 20;
    private static final long MAX_PIXELS = 50_000_000;
    /** Swing gets unusably slow with very long lines. */
    private static final int LINE_LIMIT = 10_000;

    enum Mode {
        /** Whatever suits the content. */
        AUTO, TEXT, HEX
    }

    /** Text form of a file's first {@link #TEXT_LIMIT} bytes. */
    record Text(String text, String encoding, boolean binary, String note) {
    }

    /** Everything that needs reading, prepared off the event thread. */
    record Loaded(Content content, Text text, BufferedImage picture) {
    }

    private final Content content;
    private final TextArea textArea;
    private final HexView hex;
    private final JTabbedPane tabs = new JTabbedPane();
    private final JTextField findField = new JTextField(24);
    private final JLabel status = new JLabel(" ");
    private final String lowerText;
    private final String summary;

    ViewerPanel(Loaded f, Mode mode) {
        super(new BorderLayout());
        content = f.content;
        textArea = new TextArea(f.text.text);
        lowerText = f.text.text.toLowerCase(Locale.ROOT);
        hex = new HexView(content, null, HexView.newScrollModel());

        tabs.addTab("Text", textArea.inScrollPane(i -> i + 1));
        tabs.addTab("Hex", hex.withScrollBar());
        if (f.picture != null) {
            tabs.addTab("Picture", new JScrollPane(new JLabel(new ImageIcon(f.picture), SwingConstants.CENTER)));
        }
        tabs.setSelectedIndex(switch (mode) {
            case TEXT -> 0;
            case HEX -> 1;
            case AUTO -> f.picture != null ? 2 : f.text.binary ? 1 : 0;
        });

        JTextField goTo = new JTextField(10);
        goTo.setToolTipText("Line number for text; offset for hex (decimal, or hexadecimal with 0x)");
        goTo.addActionListener(e -> goTo(goTo.getText().strip()));
        findField.setToolTipText("In the hex tab, bytes can be given as 0x7f454c46");
        findField.addActionListener(e -> findNext());
        JButton next = new JButton(Ui.action("Find next", this::findNext));
        JToolBar bar = new JToolBar();
        bar.setFloatable(false);
        bar.add(new JLabel(" Find: "));
        bar.add(findField);
        bar.add(next);
        bar.addSeparator();
        bar.add(new JLabel("Go to: "));
        bar.add(goTo);

        summary = String.format("%,d bytes", content.size())
                + (f.text.binary ? ", binary" : ", " + f.text.encoding)
                + (f.picture != null ? ", " + f.picture.getWidth() + "×" + f.picture.getHeight() + " pixels" : "")
                + (f.text.note.isEmpty() ? "" : ". Text tab: " + f.text.note);
        status.setText(summary);
        status.setBorder(javax.swing.BorderFactory.createEmptyBorder(3, 8, 3, 8));
        add(bar, BorderLayout.PAGE_START);
        add(tabs);
        add(status, BorderLayout.PAGE_END);
        Ui.bind(this, WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, "ctrl F", findField::requestFocusInWindow);
        Ui.bind(this, WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, "F3", this::findNext);
    }

    void focusContent() {
        (tabs.getSelectedIndex() == 1 ? hex : textArea).requestFocusInWindow();
    }

    private void goTo(String s) {
        try {
            if (tabs.getSelectedIndex() == 1) {
                hex.show(Math.max(0, Math.min(Long.decode(s), content.size() - 1)), 1);
            } else {
                int line = Math.max(0, Math.min(Integer.parseInt(s) - 1, textArea.getLineCount() - 1));
                textArea.setCaretPosition(textArea.getLineStartOffset(line));
            }
            focusContent();
            status.setText(summary);
        } catch (NumberFormatException | javax.swing.text.BadLocationException e) {
            status.setText("Not a valid position: " + s);
        }
    }

    private void findNext() {
        String s = findField.getText();
        if (s.isEmpty()) {
            findField.requestFocusInWindow();
        } else if (tabs.getSelectedIndex() == 1) {
            byte[] pattern;
            try {
                pattern = s.startsWith("0x") ? HexFormat.of().parseHex(s.substring(2).replace(" ", ""))
                        : s.getBytes(StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                status.setText("Not valid hexadecimal bytes: " + s);
                return;
            }
            status.setText("Searching…");
            long from = hex.foundAt() + 1;
            Ui.run(() -> {
                long at = HexView.find(content, pattern, from);
                return at < 0 && from > 0 ? HexView.find(content, pattern, 0) : at;
            }, at -> {
                if (at >= 0) {
                    hex.show(at, pattern.length);
                }
                status.setText(at < 0 ? "Not found: " + s : String.format("Found at 0x%X", at));
            }, e -> status.setText(Ui.message(e)));
        } else {
            tabs.setSelectedIndex(0);
            String needle = s.toLowerCase(Locale.ROOT);
            int at = lowerText.indexOf(needle, textArea.getSelectionEnd());
            if (at < 0) {
                at = lowerText.indexOf(needle);
            }
            if (at < 0) {
                status.setText("Not found: " + s);
            } else {
                int end = Math.min(at + s.length(), textArea.getDocument().getLength());
                textArea.requestFocusInWindow();
                textArea.select(Math.min(at, end), end);
                status.setText(summary);
            }
        }
    }

    // ---- Loading ----

    static Loaded load(String name, Content content) throws IOException {
        return new Loaded(content, decode(content), picture(name, content));
    }

    private static BufferedImage picture(String name, Content content) {
        if (!name.toLowerCase(Locale.ROOT).matches(".*\\.(png|jpe?g|gif|bmp)") || content.size() > PICTURE_LIMIT) {
            return null;
        }
        try (var in = ImageIO.createImageInputStream(new ByteArrayInputStream(content.head(PICTURE_LIMIT)))) {
            var readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                return null;
            }
            var reader = readers.next();
            try {
                reader.setInput(in);
                // Check first: a tiny file can claim enormous dimensions
                return (long) reader.getWidth(0) * reader.getHeight(0) > MAX_PIXELS ? null : reader.read(0);
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            return null; // Damaged picture; text and hex still work
        }
    }

    static Text decode(Content content) throws IOException {
        byte[] data = content.head(TEXT_LIMIT);
        String note = data.length < content.size() ? "only the first " + Ui.humanSize(TEXT_LIMIT) + " are shown" : "";
        String text;
        String encoding;
        boolean binary = false;
        if (data.length >= 2 && (data[0] & 0xff) + (data[1] & 0xff) == 0xff + 0xfe
                && ((data[0] & 0xff) == 0xff || (data[0] & 0xff) == 0xfe)) {
            text = new String(data, StandardCharsets.UTF_16);
            encoding = "UTF-16";
        } else {
            binary = isBinary(data);
            text = binary ? null : strictUtf8(data);
            encoding = "UTF-8";
            if (text == null) {
                text = new String(data, StandardCharsets.ISO_8859_1);
                encoding = "ISO-8859-1";
            }
        }
        if (binary) {
            text = text.replaceAll("[\\x00-\\x08\\x0b-\\x1f\\x7f-\\x9f]", ".");
        }
        String broken = breakLongLines(text);
        if (broken.length() != text.length()) {
            note += (note.isEmpty() ? "" : "; ") + "very long lines are broken up";
        }
        return new Text(broken, encoding, binary, note);
    }

    private static boolean isBinary(byte[] data) {
        int n = Math.min(data.length, 8192);
        int control = 0;
        for (int i = 0; i < n; i++) {
            int b = data[i] & 0xff;
            if (b == 0) {
                return true;
            }
            if (b < 32 && b != '\n' && b != '\r' && b != '\t' && b != '\f' && b != 27) {
                control++;
            }
        }
        return control > n / 20;
    }

    /** Returns null if invalid; a character cut off at the very end is dropped. */
    private static String strictUtf8(byte[] data) {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder();
        CharBuffer out = CharBuffer.allocate(data.length);
        CoderResult r = decoder.decode(ByteBuffer.wrap(data), out, false);
        return r.isError() ? null : out.flip().toString();
    }

    private static String breakLongLines(String s) {
        StringBuilder out = null;
        int copied = 0;
        int lineStart = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == '\n') {
                lineStart = i + 1;
            } else if (i - lineStart >= LINE_LIMIT && !Character.isLowSurrogate(s.charAt(i))) {
                if (out == null) {
                    out = new StringBuilder(s.length() + s.length() / LINE_LIMIT + 1);
                }
                out.append(s, copied, i).append('\n');
                copied = i;
                lineStart = i;
            }
        }
        return out == null ? s : out.append(s, copied, s.length()).toString();
    }
}
