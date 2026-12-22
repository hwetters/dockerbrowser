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
package dockerbrowser.rebuild;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A build step as recorded in an image's history.
 *
 * @param instruction upper case, or empty if this is not from a Dockerfile
 * @param text        what follows the instruction; for RUN the command, without the shell
 * @param shell       for RUN, the shell with its options, such as {@code /bin/sh -c}
 * @param arguments   for RUN, build arguments as NAME=value
 */
record BuildStep(String recorded, boolean emptyLayer, String instruction, String text, String shell,
                 List<String> arguments) {

    private static final Pattern NOP = Pattern.compile("^(?:RUN )?/bin/sh -c #\\(nop\\)\\s+", Pattern.DOTALL);
    private static final Pattern INSTRUCTION = Pattern.compile("^(ADD|ARG|CMD|COPY|ENTRYPOINT|ENV|EXPOSE|"
            + "HEALTHCHECK|LABEL|MAINTAINER|ONBUILD|RUN|SHELL|STOPSIGNAL|USER|VOLUME|WORKDIR)\\s+(.*)$",
            Pattern.DOTALL);
    private static final Pattern ARGUMENTS = Pattern.compile("^\\|(\\d+) (.*)$", Pattern.DOTALL);
    private static final Pattern ARGUMENT_START = Pattern.compile("(?:^| )[A-Za-z_][A-Za-z0-9_]*=");

    /** @param shell the image's shell, joined with spaces */
    static BuildStep parse(String recorded, boolean emptyLayer, String shell) {
        String s = recorded.strip().replaceFirst("\\s*# buildkit$", "");
        Matcher nop = NOP.matcher(s);
        String instruction = "";
        if (nop.find()) {
            s = s.substring(nop.end());
        } else if (s.startsWith("|") || s.startsWith("/bin/sh -c ")) {
            instruction = "RUN";
        }
        if (instruction.isEmpty()) {
            Matcher m = INSTRUCTION.matcher(s);
            if (!m.matches()) {
                return new BuildStep(recorded, emptyLayer, "", s, "", List.of());
            }
            instruction = m.group(1);
            s = m.group(2);
        }
        if (!instruction.equals("RUN")) {
            return new BuildStep(recorded, emptyLayer, instruction, s.strip(), "", List.of());
        }
        for (String sh : new String[]{"/bin/sh -c", shell}) {
            List<String> arguments = List.of();
            String command = s;
            Matcher a = ARGUMENTS.matcher(s);
            if (a.matches()) {
                int at = a.group(2).indexOf(" " + sh + " ");
                arguments = at < 0 ? null : split(a.group(2).substring(0, at), Integer.parseInt(a.group(1)));
                if (arguments == null) {
                    continue;
                }
                command = a.group(2).substring(at + 1);
            }
            if (!sh.isEmpty() && command.startsWith(sh + " ") && !command.substring(sh.length()).isBlank()) {
                return new BuildStep(recorded, emptyLayer, "RUN", command.substring(sh.length() + 1).strip(), sh,
                        arguments);
            }
        }
        // In exec form, or not understood: the arguments cannot be told apart
        return new BuildStep(recorded, emptyLayer, "", s, "", List.of());
    }

    /** Values may contain spaces; returns null if it is unclear where they end. */
    private static List<String> split(String s, int count) {
        List<Integer> starts = ARGUMENT_START.matcher(s).results().map(java.util.regex.MatchResult::start).toList();
        if (starts.size() != count) {
            return null;
        }
        List<String> result = new java.util.ArrayList<>();
        for (int i = 0; i < count; i++) {
            result.add(s.substring(starts.get(i), i + 1 < count ? starts.get(i + 1) : s.length()).strip());
        }
        return result;
    }
}
