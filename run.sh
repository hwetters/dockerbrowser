#!/usr/bin/env bash
# Starts Docker Browser, building it first if the jar is missing or older than the sources.
# Usage: ./run.sh [LEFT [RIGHT]]   where each is a directory, podman:IMAGE, docker:IMAGE or registry:HOST/IMAGE
#
# Docker Browser - browses and compares local files and container images
# Copyright © 2026 Henrik Wetterström
#
# This program is free software: you can redistribute it and/or modify
# it under the terms of the GNU General Public License as published by
# the Free Software Foundation, either version 3 of the License, or
# (at your option) any later version.
#
# This program is distributed in the hope that it will be useful,
# but WITHOUT ANY WARRANTY; without even the implied warranty of
# MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
# GNU General Public License for more details.
#
# You should have received a copy of the GNU General Public License
# along with this program.  If not, see <https://www.gnu.org/licenses/>.
#
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail

root="$(cd -- "$(dirname -- "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)"
jar="$root/target/dockerbrowser.jar"

if [[ ! -f "$jar" || -n "$(find "$root/pom.xml" "$root/src/main" -newer "$jar" -print -quit)" ]]; then
    echo "Building..." >&2
    mvn -q -f "$root/pom.xml" -DskipTests package
fi

# Run a copy: Java loads classes when they are first needed, so rebuilding the jar would break a running application
copy="$(mktemp -d "${TMPDIR:-/tmp}/dockerbrowser.XXXXXXXX")"
trap 'rm -rf -- "${copy:?}"' EXIT
cp -- "$jar" "$copy/dockerbrowser.jar"
java -jar "$copy/dockerbrowser.jar" "$@"
