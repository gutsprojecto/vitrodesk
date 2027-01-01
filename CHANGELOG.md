# Changelog

VitroDesk grew out of [Termix Mobile](https://github.com/Termix-SSH/Mobile) 2.2.0 and counts its own versions. What came before is in the [Termix Mobile changelog](https://github.com/Termix-SSH/Mobile/blob/main/CHANGELOG.md).

## 0.9.3

### Fixed

- Closing a session from its menu no longer ends the app

## 0.9.2

### Changed

- A tap with the finger brings up the keyboard on screen also in tmux and Claude Code, and its switch in the bar stays with a real keyboard attached
- Backups are called `.vitrodeskbackup`. The older `.termixbackup` files can still be restored
- The question for the tmux session says what goes on without the connection and what ends with it
- A short message tells when files are downloaded or uploaded
- The light of the open session fits into the frame around its server

### Fixed

- Fast scrolling in tmux no longer breaks in the middle of the screen
- Programs that draw their screen in one go are shown in one go
- Messages that belong to nothing you clicked open in the middle
- The terminal follows a changed display size at once

## 0.9.1

### Changed

- Terminals grow out of the server you pick, slide when you switch, and go back into the bar when you close them
- A line runs around the letters of a session while it connects
- The second half of a split view slides in, and pages fade over
- Scrolling moves by pixels, also with the wheel. What tmux, vim or Claude Code scroll glides to its new place
- Menus and windows are frosted glass and grow out of the point you clicked
- The right mouse button opens a menu of the app in the terminal, with Shift also in tmux
- A tap with the finger opens a link, also in tmux and Claude Code

### Fixed

- The clock in the status bar stays readable when the app is light and the device dark

## 0.9.0

### Changed

- New name, VitroDesk, and a new icon in ice blue, white or dark
- The whole interface is new and written in Kotlin; the app is less than half as big
- Windows open where you clicked, and pages no longer jump
- The bell of a session is a dot at its letters instead of a flash
- A session is called like the tmux session you pick
- Holding a key for accents and the autocorrection of the keyboard reach the terminal
- After several wrong PINs each further one takes longer
- Tunnels listen on the tablet itself only

### Fixed

- The mouse pointer over a menu or window is the plain one, also with a terminal behind it
- Scrolling works in every session
- Importing servers keeps the passwords the file does not hold
- A full disk on the server no longer damages the file being saved
- Shortcuts work with every on screen keyboard

### Removed

- RDP for now, Mosh, hosts by QR code or link, and the status and snippet widgets
