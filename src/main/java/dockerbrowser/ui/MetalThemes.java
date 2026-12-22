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

import javax.swing.plaf.ColorUIResource;
import javax.swing.plaf.FontUIResource;
import javax.swing.plaf.metal.DefaultMetalTheme;
import javax.swing.plaf.metal.MetalTheme;
import javax.swing.plaf.metal.OceanTheme;
import java.awt.Color;
import java.awt.Font;

/** Metal's own theme, and a flat one that can be dark and take an accent colour. */
final class MetalThemes {

    static final Color OCEAN_BLUE = new Color(0x6382BF);

    private MetalThemes() {
    }

    /** @param accent null for the default */
    static MetalTheme create(boolean dark, Color accent, int zoom) {
        FontUIResource font = new FontUIResource(Font.DIALOG, Font.PLAIN, Math.max(1, Math.round(12 * zoom / 100f)));
        return !dark && accent == null ? new Ocean(font) : new Tinted(dark, accent == null ? OCEAN_BLUE : accent, font);
    }

    private static final class Ocean extends OceanTheme {
        private final FontUIResource font;

        Ocean(FontUIResource font) {
            this.font = font;
        }

        @Override
        public FontUIResource getControlTextFont() {
            return font;
        }

        @Override
        public FontUIResource getSystemTextFont() {
            return font;
        }

        @Override
        public FontUIResource getUserTextFont() {
            return font;
        }

        @Override
        public FontUIResource getMenuTextFont() {
            return font;
        }

        @Override
        public FontUIResource getSubTextFont() {
            return font;
        }
    }

    private static final class Tinted extends DefaultMetalTheme {
        private final FontUIResource font;
        /** Metal's names for the background of text and lists, and for the text. */
        private final ColorUIResource white;
        private final ColorUIResource black;
        private final ColorUIResource[] primary;
        private final ColorUIResource[] secondary;

        Tinted(boolean dark, Color accent, FontUIResource font) {
            this.font = font;
            white = new ColorUIResource(dark ? 0x2B2D30 : 0xFFFFFF);
            black = new ColorUIResource(dark ? 0xDDDFE2 : 0x202020);
            primary = new ColorUIResource[]{
                    new ColorUIResource(Ui.mix(accent, black, 0.3)),
                    new ColorUIResource(Ui.mix(accent, white, 0.45)),
                    new ColorUIResource(Ui.mix(accent, white, 0.65))};
            secondary = dark
                    ? new ColorUIResource[]{new ColorUIResource(0x6B6F75), new ColorUIResource(0x55595E),
                            new ColorUIResource(0x3C3F42)}
                    : new ColorUIResource[]{new ColorUIResource(0x80868C), new ColorUIResource(0xBFC4C9),
                            new ColorUIResource(0xEEEEEE)};
        }

        @Override
        public ColorUIResource getInactiveControlTextColor() {
            return new ColorUIResource(Ui.mix(black, secondary[2], 0.55));
        }

        @Override
        public ColorUIResource getMenuDisabledForeground() {
            return getInactiveControlTextColor();
        }

        @Override
        public String getName() {
            return "Tinted";
        }

        @Override
        protected ColorUIResource getWhite() {
            return white;
        }

        @Override
        protected ColorUIResource getBlack() {
            return black;
        }

        @Override
        protected ColorUIResource getPrimary1() {
            return primary[0];
        }

        @Override
        protected ColorUIResource getPrimary2() {
            return primary[1];
        }

        @Override
        protected ColorUIResource getPrimary3() {
            return primary[2];
        }

        @Override
        protected ColorUIResource getSecondary1() {
            return secondary[0];
        }

        @Override
        protected ColorUIResource getSecondary2() {
            return secondary[1];
        }

        @Override
        protected ColorUIResource getSecondary3() {
            return secondary[2];
        }

        @Override
        public FontUIResource getControlTextFont() {
            return font;
        }

        @Override
        public FontUIResource getSystemTextFont() {
            return font;
        }

        @Override
        public FontUIResource getUserTextFont() {
            return font;
        }

        @Override
        public FontUIResource getMenuTextFont() {
            return font;
        }

        @Override
        public FontUIResource getSubTextFont() {
            return font;
        }
    }
}
