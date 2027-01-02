# Full heap fixtures

`cases.txt` contains `name|invariant|cli words|limit|computer|message` lines. The limit
is that of the Java heap and the computer column is its memory, both in MiB. `message`
is the message of the engine fault with that invariant when the command fills its heap,
or `<none>` for a command that keeps Java's own words. A `render-fits-in-memory` case
starts with the words the renderer gives for what did not fit.

`errors.txt` contains `name|kind|message` lines, where `message` is that of an
`OutOfMemoryError` and `kind` is `full` for a full heap and `other` for any other
error about memory.

`world/` is a made-up world of one assembly, whose one box of 131072 stone cells needs
more than 64 MiB to plan and less than 128 MiB. The sizes of `cases.txt` do not depend
on it.
