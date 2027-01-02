# The guide and the design check for ASS-1130

This contract covers `ae guide` and `ae validate`. Together they let a person or a coding agent who knows nothing about Assembly Engine write a design and find out whether it is right, with a terminal alone. It covers the next public release.

Both commands only read. They work offline, contact no server, start no solver and write nothing below the world: no lock, no job, no plan and no stored copy.

## What `ae guide` prints

| Command | What it prints |
| --- | --- |
| `ae guide` | The language on one page, the order of work, and one line for every kind the world can use |
| `ae guide <kind>...` | Every member of each named kind, in the order given |
| `ae guide --all` | The page of `ae guide`, then every kind in full |

`--all` together with a kind is a usage error, because the two ask for different things.

The first line names the version of `ae` and, in a world, the id and version of every extension in the world's `uses` list. An extension whose jar states no version is named with the words `version unknown`, and one that is not installed with the words `not installed`.

The command runs in a folder without a world too. It then describes the language and the kinds that every world has, and says how to create a world. In a world it describes the kinds of the extensions named in the world's `uses` list. An extension that is locked and not in use cannot be written in a design, so the guide leaves it out.

Everything about a kind comes from the declarations of the components that the world has installed. The Engine names no extension and holds no text about one. A kind or member without a description is printed without one.

The guide does not read the design files. It works while a design file is broken, because that is when it is needed. A lock or a component that cannot be read refuses the command with the finding that any other command gives.

### The page on the language

The page answers, in this order:

1. Which files hold a design, that files in subfolders count, that a new file is found by itself, and that a design file outside the folder of the assembly is not read.
2. How an element is written, with one example: a kind, a name, members with `=`, no comma between members, commas between the items of a list, and comments with `#`.
3. How names look, and that a name is used once in an assembly, over all its files and kinds.
4. That a position is `[x, y, z]` in blocks of the world with y up, and that a box holds both of its corners.
5. What happens where two elements want the same cell, in one file and in two.
6. Templates and named rows, with one example.
7. Which commands to use, in the order of work, and which of them change something.

Every statement on the page that a design can break has a test that writes such a design and compares the result with the statement. Each example on the page is compiled by a test.

The page and the line for each built-in kind stay under 6,000 bytes. A reader without much room reads them first and then only the kinds needed.

### A kind in full

A kind starts with its name and the extension that declares it, followed by its summary if it has one. Then come its members in the order of the declaration. Required members are marked as required. Each member gives its type in the words the editor uses, its default, its limits with their unit, its choices, when it applies, and its description. The fields of a record are listed below the member in the same way, and no list is shortened. A member that the solver fills in says so. When a list of records can also be written as nested blocks, the guide shows the words.

The guide ends each kind with an example. Without one from the declaration it prints the required members with placeholders and says that it is a pattern and not a recommendation. Limits that are only the edges of the number type are left out.

For `settings` the guide lists every group that the extensions in use declare.

A kind that nobody declares is refused with AE8032, one finding for each such name, and nothing else is printed. The remedy names `ae guide`, which lists the kinds. When two extensions in use declare a kind of the same name, both are printed, each with its extension.

## What `ae validate` checks

`ae validate [--assembly <name>] [--snapshot <hash>] [--registry <hash>]` checks the design files of the assembly in the way the editor does while a person types, and prints every finding in the form that [terminal-findings.md](terminal-findings.md) fixes for `ae plan`.

Without `--snapshot` and `--registry` it needs no stored world and no server. It ends with what it checked and what it could not check, in plain words:

```text
No problems found in assembly `bay`.
Checked: the locked extensions, the design files, the names that refer to other elements.
Not checked:
- the block packs against the server's blocks (needs --registry)
- block names, cells that two files both want and the blocks in the world (needs --snapshot and --registry)
```

With both stored files it makes every check of the editor, and the lines follow. A selector that matches nothing, matches more than one file or names a file that cannot be used is a finding, and the checks that need the file are listed as not made.

A check that could not run because an earlier one found a problem is listed as not checked, with the words `after the problems above are fixed`. The command never says that it found no problem without saying what it left out.

The exit code is 1 when at least one finding is an error, and 0 otherwise. Warnings alone do not fail the command. Neither does an element that only waits for a solve: it is written correctly, although it holds back the plan.

## Where the commands are named

`guide` and `validate` stand under the heading Design of `ae --help`, with `guide` first. After creating a world, `ae world create` names `ae guide` for writing a design and `ae validate` for checking it. The help of `ae fmt` and `ae fix` says that they do not check kinds and members, and names `ae validate`.

## With `--json`

[schemas/guide-events.schema.json](schemas/guide-events.schema.json) fixes the events of both commands. The guide's finished event holds the same facts as the text, with the page as one string. `page` is left out when kinds are named. `ae guide` gives each kind by its name, extension and summary, and a request for named kinds or `--all` adds the members, notes and example.

The finished event of `ae validate` holds every finding in the order of the text, each with its `standing` (`error`, `warning` or `pending`), and the state of each check with the stored files it lacks. `valid` is false when a finding is an error. A design with errors ends with `finished` as well, because the check itself was made. Only the exit code and `valid` say that it found problems.

Plain text may change in any release, as [command-line.md](command-line.md) says.

## Verification

Compare the guide in an empty folder, in a world without extensions, and in a world with the example extension, as text and as events. Cover an unknown kind, one kind name in two extensions, a locked extension that is not in use, a broken design file, a broken lock and an extension without a version. Check that the folder of the world has the same files and bytes before and after both commands.

For `ae validate` cover a clean design, a warning alone, a finding in each check, a misspelled block with and without `--registry`, two files that want one cell, and an unknown assembly.
