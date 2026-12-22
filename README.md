# Docker Browser

[![Build](https://github.com/hwetters/dockerbrowser/actions/workflows/build.yml/badge.svg)](https://github.com/hwetters/dockerbrowser/actions/workflows/build.yml)

A two-panel, read-only file manager (Java 21, Swing) for the local filesystem and for
Docker and Podman images, with image comparison.

![Two images side by side after a comparison: green is only in one of them, yellow has differences inside](docs/comparison.png)

## Download

Get `dockerbrowser.jar` from the [latest release](https://github.com/hwetters/dockerbrowser/releases/latest).
With Java 21 or later, start it with:

    java -jar dockerbrowser.jar

## Build and run

    ./run.sh

This builds the jar when needed (without running the tests) and starts it. By hand:

    mvn package
    java -jar target/dockerbrowser.jar

Or without building the jar, which is handy during development:

    mvn compile exec:java
    mvn compile exec:java -Dexec.args="podman:nginx:alpine /etc"

Each panel can be given a start location: a directory, `podman:IMAGE`, `docker:IMAGE` or
`registry:HOST/IMAGE` (without a host, Docker Hub is used).

    ./run.sh podman:nginx:alpine podman:nginx:latest

For local images, the `docker` / `podman` command must be on the PATH and usable by your user.

## Keys

| Key | Action |
|---|---|
| Enter, Backspace | Open / parent directory |
| Tab | Switch panel |
| letters | Jump to name |
| F3 / F4 | View file / view as hex |
| Ctrl+O | Open the file in another application |
| Ctrl+F | Find files by name in the active panel |
| F5 | Refresh |
| F6 | Find the selected file or directory at the same path in the other panel |
| F7 | Compare the files selected in the two panels |
| F8 | Compare the complete images in the two panels |
| Shift+F8 | Compare the current directories (any combination of image and local) |
| Ctrl+H | Show or hide hidden files (names starting with a dot, and those listed in the settings) |
| Ctrl+, | Settings |
| Ctrl+D | Add or remove a bookmark for the selected file or directory |
| Right-click, Shift+F10 | Context menu |
| Escape | Close a viewer or comparison window |

Directories are bold and in the accent colour; choosing an accent colour in the settings also tints the
files. After a comparison the panels are instead coloured: green = only on this side, red = content differs,
purple = permissions/owner differ, yellow = directory with differences inside.

Bookmarks (marked ★) are opened from the Bookmarks menu, in the active panel; the image is loaded
if needed. They are stored in `~/.config/dockerbrowser/bookmarks.json`.

## Finding files

**File > Find files…** searches the active panel's image or the local filesystem, from the current directory
down; right-click a directory to search only that. Use wildcards (`*.conf`, `lib?.so`; plain text finds names containing it) or a regular expression.
Enter or double-click shows a result in the panel; F3 views it. Hidden files are included and symlinks are not
followed. `/proc` and `/sys` of the local filesystem are only searched when starting there.

## Opening in other applications

**Open with…** determines a file's MIME type from its name and content, and lists the desktop's applications
for it, the default one first. A file from an image is opened as a read-only copy, removed when Docker Browser
exits; a local file is opened itself, so the application can change it. This needs the `gio` command (GLib).

## Settings

**File > Settings…** has the look and feel, light or dark mode, accent colour and size; the default
filters and sorting of the panels; what they show at startup; and which kinds of differences a
comparison shows at first. The GNOME (GTK) look follows the desktop's theme for light or dark and sizes. Locations given on the command line take precedence over those in the settings.

## Layers

The list next to an image's path limits the panel to what comes from one layer; directories are
kept if they contain something from it. Files that a later layer replaced or removed are not shown.
**Image info** summarises each layer: its size, the image size so far, the number of files added,
changed and removed, and the build step. Double-click a layer to show only that one in the panel.

A file that a later layer replaced or deleted is still in the image. **Image info** lists all of
them, to find wasted space or leftover secrets; right-click a file or directory in the panel for
those at that place. They can be viewed, and compared with what replaced them.

## Recreating a Dockerfile

**File > Create Dockerfile…** writes a Dockerfile, with the files it needs, that recreates the active panel's
image. Open the image it is based on in the other panel to start from that; otherwise it starts from scratch.

![A Dockerfile for Tomcat, starting from Ubuntu](docs/dockerfile.png)

| Method | Result |
|---|---|
| Recorded build steps | Runs the original commands again and copies what `COPY` and `ADD` added. The most readable, but downloads may have changed. Only from scratch, or from an image that this one was really built on. |
| Install packages, copy the rest | Installs the packages (apt, apk, RPM) missing from the base image in their current version, and copies other differing files. RPM needs the `rpm` command. |
| Copy all differences | Exactly the same files, but without telling where they came from. |

Files are put in a tar archive when needed to keep owners, permissions and links. Build steps recorded in an
image are commands by whoever made it, so read the Dockerfile before building it.

## Registries

**Registry** searches Docker Hub and quay.io, and opens images from there or from any other registry
without `docker pull`: nothing is added to the local image store. ghcr.io has no search, so enter the
full name (`owner/image`).

Use **Add…** for a private registry. If it does not allow listing its repositories, enter the full
repository name. Logins made with `docker login` or `podman login` are used automatically; one entered
in the application is kept in memory only. Certificates must be trusted by Java. For multi-platform
images, the variant for this computer's architecture is opened.

Added registries are stored in `~/.config/dockerbrowser/registries.json`, without credentials.

## How it works

Local images are read with `docker|podman image save`; no container is created and nothing is
written to the engine. Layers are unpacked to `~/.cache/dockerbrowser` (about the size of
the image, removed on exit) and merged in memory, including whiteouts and symlinks.

Comparison is by content. Timestamps are ignored, and permissions/owner are compared only
between two images.

## License

Copyright © 2026 Henrik Wetterström

This program is free software: you can redistribute it and/or modify it under the terms of the GNU General
Public License as published by the Free Software Foundation, either version 3 of the License, or (at your
option) any later version. It is distributed WITHOUT ANY WARRANTY; see [LICENSE](LICENSE) for details.

The built jar includes these libraries under their own licenses: Apache Commons (Compress and what it needs),
Gson, FlatLaf and java-diff-utils (Apache License 2.0), and [zstd-jni](licenses/zstd-jni.txt) with
[Zstandard](licenses/zstd.txt) (BSD).
