# termix-pipe

Where a session and its terminal view meet: the engine puts shell output into a pipe by id, the view reads
it on its own thread.

- `BytePipe`: above 1 MB it pauses the engine, below 256 KB it goes on.
- `TermixPipes`: the pipes of the app, by id.
