<div align="center">

<img src="./assets/brand/logo.svg" width="120" alt="VitroDesk logo" />

<h1>VitroDesk</h1>

<p>Tablet SSH workstation for Android, made for a mouse, a hardware keyboard and tmux</p>

<p>
  <img src="https://img.shields.io/badge/platform-Android-0098DC?style=flat&labelColor=1a1a1a" />
  <img src="https://img.shields.io/badge/based%20on-Termix%20Mobile-0098DC?style=flat&labelColor=1a1a1a" />
  <img src="https://img.shields.io/badge/license-Apache%202.0-0098DC?style=flat&labelColor=1a1a1a" />
</p>

</div>

<br />

<div align="center"><img src=".github/readme/terminal.jpg" alt="A session in VitroDesk: git history, code and logs in tmux, with the floating bar at the left" /></div>

<br />

## Overview

VitroDesk is a fork of [Termix Mobile](https://github.com/Termix-SSH/Mobile), tuned for working on an Android tablet like on a laptop: a Bluetooth keyboard, a mouse or trackpad, and long running tmux sessions on your own servers.

It connects straight from the tablet, with no server needed. Hosts, keys and snippets stay in an encrypted database on the device. Everything in Termix Mobile that needs a Termix server is removed, and so are the usage statistics. The app is now written in Kotlin with Jetpack Compose, on top of the SSH engine in Rust and the terminal engine in C++ that came from Termix Mobile.

> VitroDesk is an independent fork and is not affiliated with or supported by the Termix project. Please do not send VitroDesk issues to the Termix repos.

<br />

## Thank you, Termix

VitroDesk would not exist without the work of the [Termix](https://github.com/Termix-SSH) team. Termix Mobile brought the native terminal built on Ghostty, the SFTP file manager, the host tools and almost everything else this app is made of, all open source under Apache 2.0. The interface is new, the engines below it are still largely theirs.

If you like the app, please give [Termix Mobile](https://github.com/Termix-SSH/Mobile) a star and consider [supporting Termix](https://donate.termix.site/).

<br />

## What VitroDesk adds

### Mouse and trackpad

- Smooth scrolling by pixels, also with the wheel, and text that tmux scrolls glides to its new place.
- Drag to select (also into the scrollback, with auto scroll at the edge), double click for a word, triple click for a line, Shift+click to extend the selection.
- Right click menu with copy, paste and open link at the pointer, middle click pastes.
- tmux, vim and other programs get press, drag and release of every button, so pane borders, selections and scrollbars work. Shift+click always selects in the app, even while a program uses the mouse.
- Text and hand pointers, and the touchpad counts as a mouse.

### Hardware keyboard

- Dead keys and accents: for example AltGr+2, then u types ü, on layouts that type the accent as a dead key or as a plain character.
- AltGr types the symbols of your layout, Left Alt stays Alt for the shell.
- Keyboard shortcuts for tabs and font size, and the on screen key row can be hidden with one tap.

### Links

- A plain mouse click opens a link (can be turned off), Ctrl+click and the right click menu work too.
- Long addresses that wrap over several lines are found as a whole, without joining tmux panes.
- A tap with the finger opens a link everywhere, also in tmux and Claude Code. With the mouse it is Shift+click there.

### Made for tmux

- The terminal never changes size when app UI shows or hides, so tmux does not redraw. One floating bar at the left holds the pages, the open sessions and the tools. Closed, each session is two letters; opening it slides the page over.
- The host list slides over the terminal and the text reflows only once.
- Clipboard writes from programs (OSC 52) are guarded: the same text is ignored, nothing overwrites what you just copied, and a switch turns them off.

### Look and feel

- Colored frosted glass, the terminal as a floating island, rounded corners and the Inter font.
- Terminals grow out of the server you pick, slide when you switch and go back into the bar when you close them. Windows and menus are frosted glass and open right where you clicked. All of it follows the animation setting of Android.
- 12 designs, an accent color of your own, and an icon in ice blue, white or dark.
- The bell of a session is a small dot at its letters, so one in the background can call for you.

### Lean

- No usage statistics or telemetry.
- No accounts, sync, plugins or push.
- arm64 only, about 28 MB instead of 145 MB for Termix Mobile.

<br />

## What it looks like

| | |
| --- | --- |
| <img src=".github/readme/home.jpg" alt="Home with the servers" /> | <img src=".github/readme/files.jpg" alt="Files of a server" /> |
| <img src=".github/readme/docker.jpg" alt="Docker containers" /> | <img src=".github/readme/designs.jpg" alt="12 designs, an accent color and the app icon" /> |

<div align="center"><img src=".github/readme/light.jpg" alt="The light look, with a dark terminal" /></div>

<br />

## What is in it

- Native terminal with themes, pinch to zoom, find, history search, tmux attach, password and sudo fill.
- Tabs you can rename and split, sessions that keep running in the background and reconnect.
- SFTP file manager with transfers of whole folders and an editor.
- Host metrics, Docker, systemd and OpenRC services, tunnels, and snippets for many hosts at once.
- VNC and Telnet. RDP is planned.
- Hosts with folders, saved logins, jump hosts, import from SSH config and Wake-on-LAN.
- Ed25519 and ECDSA key generation, PuTTY keys can be read.
- App lock with fingerprint and PIN, encrypted backups, a home screen widget and a quick settings tile, English and German.

<br />

## Installation

1. Download the APK from the [latest release](https://github.com/gutsprojecto/vitrodesk/releases/latest) on your tablet.
2. Open it and allow the installation from your browser or file manager.
3. Add a host, or bring your `~/.ssh/config` in Settings, Security & data, Import servers.

It runs on 64 bit ARM devices with Android 8 or newer. Updates install over the version you have, your hosts stay. To check that an APK comes from here, `apksigner verify --print-certs` has to show this SHA-256 of the certificate:

```text
90f7f9d493f4f991bdfb28be92ac0287424769de39bf7637d63eb9b4c483c3a1
```

### Build it yourself

With JDK 21 and the Android SDK:

```sh
sh scripts/fetch-ghostty.sh                      # the terminal core, once
sh modules/termix-ssh/scripts/build-android.sh   # the SSH engine, needs Rust, cargo-ndk and the NDK
./gradlew :app:assembleRelease                   # needs a debug.keystore in this folder
# app/build/outputs/apk/release/app-release.apk
```

<br />

## License

Apache License 2.0, like Termix Mobile. See [LICENSE](LICENSE). VitroDesk is changed throughout compared to Termix Mobile: the whole interface is new and written in Kotlin. What changed with each version is in the [changelog](CHANGELOG.md).
