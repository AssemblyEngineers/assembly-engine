# The command line for ASS-935

This contract covers what `ae` says when it cannot run a command line, what its help shows, and how it starts somebody off. It covers the text a person reads. With `--json` before the command word, a refused line keeps its exact bytes. Every exit status stays as it is, except that `ae help` and `-h` without `--json` now print help with status 0 instead of being refused with status 2.

Plain text is for people and may change in any release, also when it goes to a file or a pipe. A program that reads `ae` uses `--json`.

## What stays

- With `--json` a refused line prints the one line `AE1003 <cause>: ...` on standard error, as today, and no event.
- The six causes of AE1003, which cause a line has, and the order in which the rules of `ArgumentOrder` are read. The cause is for programs. The text can say more than the cause does, such as which option was given twice.
- A refused line exits with status 2 and runs nothing. Text goes to standard error.

The text of the catalog may change. `ae explain AE1003` prints its shorter entry with and without `--json`, and so does every other reader of the catalog. The fields of an entry stay the same.

## A refused line

The layout is the one `terminal-findings.md` sets for a finding with no place: a heading, then one or more lines of help.

```text
error[AE1003]: `ae` has no command `plna`.
  = help: Did you mean `ae plan`?
```

With `--short` only the heading is printed. Escape what was typed as that contract escapes untrusted text, and cut a word in the heading after 80 columns with an ASCII ellipsis. A word in a line to write is never cut.

The heading names the command and the word, option or value it is about. The help gives the line to write, or the help page that lists the choices. It never prints a cause such as `missing_option`.

| What is wrong | Heading | Help |
| --- | --- | --- |
| A word that names no command | `` `ae` has no command `plna`. `` | The suggestion, or `` Run `ae --help` for the commands. `` |
| A group with no command after it | `` `ae world` needs a command after it. `` | The commands of the group, in the order of its help. For a group with one command, its help page: `` Run `ae kit heights --help` to see how to write it. `` |
| An option the command does not take | `` `ae plan` has no option `--asembly`. `` | The suggestion, or `` Run `ae plan --help` for its options. `` |
| `--json` or `--short` after the command word | `` `--json` goes before the command. `` | `` Write `ae --json plan`. `` A group with nothing after it ends with `<command>` |
| `--short` and `--json` together, before a command with a short form | `` `--short` does not go with `--json`. `` | `Give one of them.` |
| `--stage` anywhere but right after `ae rollback` | `` `--stage` goes right after `ae rollback`. `` | The line in that order, with everything missing added |
| An option written as `--name=value` | `` `--assembly=house` has to be two words. `` | `` Write `--assembly house`. `` |
| Something required is left out | `` `ae check` needs `<receipt>` and `--snapshot <hash>`. `` | The line as typed with everything missing added as placeholders |
| An option with no value after it | `` `--assembly` needs a value. `` | The option with its placeholder |
| An option given twice | `` `--snapshot` is given twice. `` | `Give it once.` |
| A word the command does not take | `` `ae index verify` does not take `house`. `` | The usage line of the command |
| Options that do not go together | `` `--version` does not go with `--file`. `` | The usage line of the command |
| A value outside its form | `` `overworld` is not accepted for `--dimension`. `` | The form in words, with an example |

A line that leaves something out lists all of it at once: the id, the required options, options that are only given together and, where a command has several forms, the choice between them. The canonical line for `--json` keeps the shorter list it has today.

An option that is followed by another option of the same command has no value, even when the line would otherwise be complete: `ae component add --file --replace` is refused. So is one followed by such an option joined to a value, as in `--file --version=1.0.0`. A file with such a name can be written as `./--replace`. When the line has a second mistake, including a value outside its form, the text names the missing value and the cause for `--json` stays that of the second mistake.

A whole line that the help says to write is accepted once its placeholders are filled in, and keeps every word that was typed, so `--stage` stays in every such line of `ae rollback`. A word that a shell would not read as it is written is quoted, including one that starts with `=`. A word with a character that has to be escaped cannot be shown as it was typed, so the help then gives the usage line of the command instead of a line to write.

A usage line is the whole usage of the command, on one line, however its help page wraps it.

Every value form has one sentence that says what it accepts and one example that the form itself accepts, and the build checks both. A rule that several values break together, such as a lowest corner above the highest one, names those options.

A suggestion is a command of the same group or an option of the same command, chosen by the code that suggests names inside a design file. Two letters that changed places count as one mistake. With no single closest name there is no suggestion. `ae` never runs the suggested line.

`ae prune scene` keeps its one cause for `--json`, and its text names the real mistake.

## Asking for help

Without `--json` these print the same help as `--help`, on standard output, with status 0:

- `-h` wherever `--help` asks for help. As the value of an option it stays that value.
- `ae help`, and `ae help` followed by the words of a command, such as `ae help world create`. A word after `help` that names no command is refused as above.

Help has no JSON or short form. An option after `help` is refused, as in `` `--json` does not go with `help`. ``, with the line to write, here `` Write `ae help plan`. `` That line leaves out the options and keeps the other words if they name a command. If they don't, it is `` Write `ae help`. `` Every refused `ae help` line has the cause `unknown_command`.

With `--json` anywhere on the line all of them are refused. `--help` is read as today: refused after a `--json` that stands before the command word, and still asking for help beside one that stands later. A `-h` refused beside a later `--json` reads `` `-h` does not go with `--json`. `` with `Give one of them.`, since a line with `--json` moved would be refused too. `help` is not a command of a group, so `ae world help` is refused, with `ae world --help` as the help.

## `ae` alone

`ae` with nothing after it prints where to start, on standard error, with status 2. It looks for a world from the folder it is in, and never loads an extension, contacts a server or writes. With `--json` it is refused as today.

In a folder with no world here or above:

```text
There is no world in this folder.

Create one:       ae world create --help
All commands:     ae --help
First steps:      https://assemblyengine.org/
```

In a world the first line names the world and its assemblies, and the first command is the likely next step. The first row that fits decides:

| The world | Next step |
| --- | --- |
| It has no stored snapshot | `ae fetch snapshot --servers ../servers.json --help` |
| It has no stored registry dump | `ae fetch registry --servers ../servers.json --help` |
| It has both | `ae plan` with the name of the assembly |

After a fetch comes the row `Connect a server:` with the address of the guide for the version of `ae` in use, and below it that the row is for a world without a servers file yet. `ae` does not look for that file, because it belongs to the machine and both fetch commands name it with `--servers`.

To learn whether a snapshot or a registry dump is stored, stop at the first file that has the name of one. Do not open it, and do not list the rest.

A world that is there and cannot be opened, such as a site from before worlds or a world with an interrupted conversion, is no reason to fail. The first line is `` There is a world here that `ae` cannot open. ``, and the reason every other command gives follows it. After an empty line come the rows `All commands:` and `First steps:`. Do not offer to create a world there.

## Help

`ae --help` lists the commands in the order of the work, under headings:

| Heading | Commands |
| --- | --- |
| Start a world | `world`, `component` |
| Read the server | `info`, `fetch`, `query` |
| Design | `fmt`, `fix`, `kit`, `solve`, `explain` |
| Plan and look | `plan`, `assets`, `render` |
| Change the world | `receipt`, `apply`, `check`, `rollback`, `index` |
| Keep it small | `prune` |
| Keep ae current | `update` |
| For other programs | `batch`, `lsp`, `serve` and any other command that speaks a protocol |

A command under no heading fails the build, so a new one cannot be forgotten. The help ends with the address of the first steps.

The help of every command ends with one example that the command line accepts. The build parses each example. Names of worlds, assemblies and extensions in examples are invented. The help of `plan`, `render`, `receipt note`, `apply` and `check` ends with the command that usually follows. The help of `apply` says that a live apply needs a receipt note and a dry run does not.

## Outside a world, and names the world does not have

A command that needs a world and finds none says that there is no world in this folder or above it, and names `ae world create`. An unknown assembly lists the assemblies the world has. Both keep their code, cause, exit status and JSON message.

## Looking at a world

`ae world inspect` without `--json` says in plain lines what the world is and whether it can be opened. With `--json`, before or after the command words, it prints the object that `worlds.md` describes, with the same bytes as before. Both exit with status 0 whatever they find, since the answer is the result. Both only read.

The plain form also finds a world above the folder it is in. It then ends with the folder of the world and says to go there, since the paths start at that folder and `ae world recover` and `ae world convert` work only in it. `--json` reads exactly the folder it is given.

```text
This is the world `hall`.

Assembly `bay` in minecraft:overworld, from 0,-1,0 to 15,15,15
```

Every assembly has a line, in the order of the object. What follows depends on the world:

| The world | What the text adds |
| --- | --- |
| It opens, and the object gives a reason | The reason |
| It has unfinished work | The operation and its path, what has to wait, and `ae world settle` |
| It is a site from before worlds | The name of the site and the message every command gives for it |
| A conversion or its undo was interrupted | Which of them, the path, and `ae world recover` |
| It cannot be opened | `` There is a world here that `ae` cannot open. ``, then the path and the reason |
| It cannot be opened, and the reason is `Expected format 2.` or `Expected an empty list of supported features.` | The same, and that either the world needs a newer `ae` or the file is damaged |
| There is none here or above | The text other commands give, which names `ae world create` |

Names and paths are escaped as in every other text.

## The catalog

The remedy and explanation of AE1003 become short. They say what the code means and point to `ae --help` and `ae <command> --help`, and they carry no list of commands, which went out of date twice. `ae explain` labels the example of every code as the input that causes the finding.

The help of a finding never shows `\n` in place of a line break. A step with an example of several lines prints them as lines.

## Order of the work

1. Refused lines, asking for help, and the catalog entry of AE1003.
2. `ae` alone, and the help.
3. Outside a world, unknown assemblies, the label in `ae explain`, and line breaks in the help of a finding.

## A list without its `]`

Reading stops at the next member, at the next nested block or at `}`, and the finding keeps that place, its code and its cause. The explanation marks the open `[` as a related place, which gives its line, and says what the `]` belongs before. The summary names the line as well, except where a `}` follows the last item directly: there it stays `` Expected `]` to close the list. `` An open list inside an open list marks both.

The advice is left out where another mistake is more likely: if a `]` closes the list further on, if the file has more `{` than `}` or fewer, or if reading would still stop at the same place with the `]` and a line break added. A list whose next item is a list, as in `[[0, 1 [2, 3]]`, is not recognized either, since a comma can be missing there as well. Nor is a member or block whose first name stands on an earlier line than the place where reading stops, since that name can be the last item of the list. In these cases the explanation does not point to the list.

## Verification

Count the fixtures with an AE1003 line before changing any, with and without `--json`, and give both numbers in the pull request. A fixture with `--json` that changes outside the catalog entry is a fault.

Pin every row of the table in both text forms, and check in the same test that the line with `--json` still has its old bytes. Cover a wrong value for every form, every command with everything left out, and controls, wide characters and a very long word in what was typed. Generate the tests that walk all commands from the command model, so that a new command is covered without being listed.

## A full heap

A command that runs once and fills its Java heap ends with exit status 3 and writes one line to standard error. For `ae plan` with its usual limit the line is:

```
engine fault fits-in-memory: This command used all of its 6144 MiB of Java memory. A large snapshot is the usual cause. Run it again with more, for example AE_PLAN_MAX_HEAP=12g, but less than this computer has, or use a snapshot of a smaller area.
```

- The number is the limit in force, in MiB.
- `ae plan` and `ae batch` name `AE_PLAN_MAX_HEAP` with twice the limit as the example, in `g` when that is a whole number of GiB and else in `m`. When twice the limit is more than the memory of the computer, the last sentence is `Use a snapshot of a smaller area.` and gives no example.
- Every other command ends with `Use a snapshot of a smaller area.` and names no setting.
- With `--json`, standard output also gets the `failed` event, with an engine fault whose invariant is `fits-in-memory` and whose message is that of the line. `ae batch` writes no event of its own, since its standard output carries the replies.
- `ae render` keeps its invariant `render-fits-in-memory` and its first words, which say what did not fit, and goes on with the limit and the way out: `engine fault render-fits-in-memory: the heap cannot hold the top view's drawing. This command used all of its 6144 MiB of Java memory. Use a snapshot of a smaller area.`
- When the helper process fills its heap while the solver runs, also under `ae batch`, the finding is AE8026 as for any failed solver. The summary of its report is `The solver ran out of memory. Use a snapshot of a smaller area.` The report is saved, so it names neither the limit nor a setting. A helper that fills its heap before or after the solver's run, for example while it reads the captured design, still ends as a worker fault or an I/O failure and doesn't name memory.

Only a full heap counts, which Java reports as `Java heap space` or `GC overhead limit exceeded`. Other errors about memory, such as `unable to create native thread` or a full direct buffer memory, keep their text. `ae lsp` and `ae serve` run many requests in one process and keep theirs too.

The text is built as soon as the command line has been read, since building it with a full heap can fail. A heap that fills before that ends with Java's own words.

The fixtures under `engine/conformance/fixtures/full-heap/` pin the text for each kind of command and limit.
