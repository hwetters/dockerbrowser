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

import dockerbrowser.ui.MainPanel;
import dockerbrowser.ui.Ui;

import javax.swing.JFrame;
import javax.swing.SwingUtilities;

public final class Main {

    private Main() {
    }

    /** Arguments: up to two locations, each a directory, {@code podman:IMAGE},
     * {@code docker:IMAGE} or {@code registry:HOST/IMAGE}. */
    public static void main(String[] args) {
        System.setProperty("awt.useSystemAAFontSettings", "on");
        SwingUtilities.invokeLater(() -> {
            MainPanel main = MainPanel.create();
            JFrame frame = new JFrame("Docker Browser");
            frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            frame.setJMenuBar(main.createMenuBar());
            frame.setContentPane(main);
            frame.setSize(Ui.scale(1280), Ui.scale(800));
            frame.setLocationRelativeTo(null);
            frame.setVisible(true);
            main.start(args);
        });
    }
}
