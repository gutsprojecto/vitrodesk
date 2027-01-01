# termix-terminal

The terminal view: [libghostty-vt](https://github.com/ghostty-org/ghostty) reads what the server sends, a
Canvas renderer draws it. The code started as
[expo-libghostty](https://github.com/arcboxlabs/expo-libghostty) 0.8.1 and came here through
[Termix Mobile](https://github.com/Termix-SSH/Mobile) (see NOTICE and LICENSE).

- Output comes through a pipe (`termix-pipe`) and is read off the main thread. A terminal that is not
  seen keeps reading and draws nothing.
- Keyboard: IME, hardware keys, sticky Ctrl and Alt. Pasting several lines asks first.
- Selection, links (OSC 8 and plain ones), search, scrollback, mouse reporting, OSC 52 copy.
- `TerminalView` is what the app uses; what it wants to know comes through its open functions.

`libghostty-vt` is not in git: `scripts/fetch-ghostty.sh` gets the build pinned in `ghostty.lock.json` and
checks it, `scripts/build-native-fdroid.sh` makes it from source.
