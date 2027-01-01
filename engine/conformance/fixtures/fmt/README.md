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

## Files and forms

`R-FMT-1`. A run of `ae fmt` with no file argument formats `site.ae`, the design files of the site
and each regular file under the site's `data/` directory whose name ends in `.aekit`, whether or not
a member of an element names it. Nothing under `data/solved/` or `data/stores/` is read or written,
and no member of a kit can name a file there: the first holds solved files, and the second is a
solver's private store, which fingerprints guard. A link is not followed, so a kit that is a link,
or that lies behind one, is left alone. Nothing under `.ae/` is read or written, since a locked
library's files are fixed by its digest.

`R-FMT-2`. A design file is written in the canonical form of a design file, and a kit in that of a
kit (`R-KIT-21` of the [kit fixtures](../kits/README.md)). The run reads no registry, extension or
lock. A design file with a syntax finding, and a kit that is not UTF-8 or does not match the
grammar, has no canonical form. One such file refuses the run with its findings, and nothing is
written. A kit with any other finding, a number outside its range among them, is formatted.

`R-FMT-3`. Files are read in ascending code point order of their paths relative to the site, design
files and kits together. `total` and `files` count both, `rewritten` lists the paths written, and
`--check` gives each file that is not in canonical form its `AE1002`.

`R-FMT-4`. `ae fmt [--check] [<file>...]` with one or more files reads and formats only those, each
once, in the order of `R-FMT-3`. `--check` can stand before, between or after them. A file is named
by the path the run with no file argument lists it by: relative to the site, with `/` between
segments and no `.` or `..` segment. An argument that is no such path is the usage error
`AE1003 invalid_value`, found before any event, and nothing is written. A path that starts with a
dash cannot be an argument, since it is read as an option, and a run with no file argument formats
such a file.

`R-FMT-5`. The language server formats a document whose URI's path ends in `.aekit` in the canonical
form of a kit, from the text the client holds open. It does so for a kit that is a data file of the
site. A kit that is not open, or does not have a canonical form, gets no edit: the first is `-32602`
and the second an empty list. No file of a locked library is edited, since its lock entry holds the
digest of its files: formatting one, design file or kit, open or not, answers an empty list. A
compile reads the open text of a kit (`R-LSP-179`), and "A kit in an editor" in the kits README says
what else the server does with one. After a parse error the text of an open kit is asked for again,
as that of any open document is.

## Help

The `help-` cases pin help, which every command shares (`R-HELP-1` to
`R-HELP-5`). A line without `--json` that asks for help prints the help of the command its words
reached on standard output, in the plain form that a run whose standard output is no terminal
prints, and exits 0 with no event. `-h` asks for help wherever `--help` does, and `ae help`
followed by command words prints the help of the command they name (`R-HELP-5`). With `--json`,
each of these lines is a usage error.

`start-no-world` pins `ae` with nothing after it in a folder with no world: it prints where to start
on standard error and exits 2. `--json` alone is a usage error.

## Version

`R-VERSION-1`. A line without `--json` whose `--version` stands where the command word of `ae` is
due prints `ae`, a space and the version of the tool on one line of standard output, and exits 0
with no event. Whatever follows it is not read. The version is three whole numbers joined by dots.
No case pins the number, since it changes with each release.

`R-VERSION-2`. With `--json`, or after the word of a command that does not take it, `--version` is
the usage error `AE1003 unknown_option`. `ae component add` takes an option of the same name.
`version-json-unknown-option` pins the first.
