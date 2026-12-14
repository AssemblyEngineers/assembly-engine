# Fmt fixtures

Behavior fixtures for `ae fmt` and for the command line it shares with every command: the event
stream, the finding line, and the exit status. These cases specify the JSON event shape.

## Layout

A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows |
| `command.txt` | The arguments after `ae`, one per line; empty for none |
| `site/` | The working directory before the run; left out when the command does not read it |
| `after/` | The files that differ from `site/` after the run; absent when nothing changes |
| `stdout.txt` | Standard output, byte for byte; absent when empty |
| `stderr.txt` | Standard error, byte for byte; absent when empty |
| `exit.txt` | The exit status |
| `findings.txt` | For a case without `--json`, the finding lines it prints, in order: code, cause, path or `-`, line:column or `-` |

A conformance test in `cli` runs every case in a copy of `site/`.

## Shapes

With `--json`, standard output holds one canonical JSON object per line, and each has an `event`
member. A stream is `started`, one `progress` per file read, then exactly one of `finished`,
`refused` or `failed`.

| Event | Members besides `event` |
|---|---|
| `started` | `command`, `mode` (`rewrite` or `check`) |
| `progress` | `done`, `total` |
| `finished` | `files`, `rewritten` (the paths written) |
| `refused` | `findings`, each with `cause`, `code`, `message` and, when placed, `path`, and `line` and `column` for a position; `name` when the message names a part |
| `failed` | `fault`, with `kind` `engine` (`invariant`, `message`) or `io` (`path`, `message`) |

Without `--json`, a refusal prints one finding line per finding on standard output, a failure
prints a fault line on standard error, and a command that finishes prints
`files: <n>, rewritten: <n>`. A usage error prints one finding line on standard error and no event.
A finding line is `code kind [at place]: message`, where the kind is the cause and the place is
`path:line:column`, or the path alone for a whole file.

## Help

The `help-` cases pin help, which every command shares (`R-HELP-1` to
`R-HELP-5`). A line without `--json` that asks for help prints the help of the command its words
reached on standard output, in the plain form that a run whose standard output is no terminal
prints, and exits 0 with no event. With `--json`, and for `-h` and `help`, the line is a usage error
as before.
