# termix-display

The view for remote desktops. The engine draws each changed rectangle into a frame by id, and the view shows it.

- `FrameBuffer`: the pixels, and what changed since the view last drew.
- `TermixFrames`: the frames of the app, by id.
