# Asset archive build fixtures

These conformance fixtures cover asset builds. A case is one run of `ae assets build`
or of its help: the command line, the working directory it starts from, and its standard output,
standard error, exit status and finding lines and, for a
run that finishes, the archive it writes. Every file here is exact bytes, so `.gitattributes` turns
off line-ending conversion for the directory. No file holds an asset of the game or of a mod: every
entry is invented text that says which source it comes from.

## Layout

`findings.txt` is read by the finding catalog check, which wants a fixture that expects each code:
it holds one line for each cause of `AE7020` that some case refuses a run with, in order of cause,
without a path or a position. The fixture check holds it to the cases.

Every other directory but `base` is a case. A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | The sections below |
| `inputs/` | Files laid over `base/inputs/` to make the working directory of the run; absent for a case that reads no source |

`case.txt` is a list of sections. A section starts at a line `== name` and holds the lines up to the
next such line, each with its line feed.

| Section | Holds |
|---|---|
| `shows` | What the case shows, citing the requirements it verifies; required |
| `command` | The arguments after `ae`, one per line, an empty line in the middle being an empty argument; required |
| `exit` | The exit status; required |
| `stdout` | Standard output, byte for byte; absent when empty. For a run that fails to write, the events up to the failure and then one `failed` event of an I/O failure, whose words are the engine's own |
| `stderr` | Standard error, byte for byte; absent when empty |
| `findings` | For a case without `--json` that refuses, the finding lines it prints, in order: code, cause, `-` for the path and `-` for the position |
| `archive` | For a run that finishes, the fingerprint of the archive on the first line, then one line for each entry in order: its name, a space, and its text, or `zeros:` and the count of its zero bytes |
| `line` | For the help of `ae`, the line it must hold for `assets` |
| `needs` | What the machine must have for the case, one need to a line: `case-insensitive file system`, `symbolic links` or `not running as root`. A conformance test skips a case whose need the machine lacks, and the gate's model works the case out for a machine that has it. The gate refuses a need the case does not use: a case-insensitive need must change the answer when case counts, a symbolic-links need needs a `~symlink` file, a not-root need needs a `~unreadable` or `~unlistable` one, a case that holds such a file must name its need, and no other need is known |

A conformance test runs every case in a copy of `base/inputs/` with the case's `inputs/` laid over
it, expects every file outside the `--out` path to be as it began, and for a run that finishes
unzips the archive and compares its entries and the fingerprint of its bytes with `archive`. A run
that refuses or fails writes no file, and a scratch file left in the folder of `--out` fails the
case.

## Sources

A folder of `inputs/` whose name ends in `.jar` or `.zip` stands for the zip file of the files
below it, which a conformance test writes before the run, one entry for each file, named by the
file's path in the folder. A source needs no order, and a conformance test writes every entry
deflated, so a jar nested in a jar is as small as its content allows. A case may rely on that:
`nested-too-deep-though-too-large` has a jar of 268,435,457 zero bytes at level 9 below eight jars,
and the entry of the jar at level 2 is about a thousand bytes deflated but would be past the nested
bound stored. The model of the gate gives a jar that is a folder no size, so it does not check this.
A file below a source that is in such a folder of its own is a zip file inside the first, so
`m.jar/META-INF/jars/l.jar/x` makes the jar `l.jar` an entry of `m.jar`. A file that is not in such
a folder is a plain file, and a plain file named for a jar is not a zip file.

Seven conventions make what a folder cannot hold:

| Name | Stands for |
|---|---|
| A file name ending in `#` and digits | Another entry of the name before the `#`, so `x.json` and `x.json#2` are two entries named `x.json` |
| A file name ending in `~zeros` | An entry of the name before it, as many zero bytes as the decimal number in the file, so a bound can be reached without a large file. A nested jar of the size of a bound is such a file, which no zip file is |
| A file name ending in `~symlink` | A symbolic link of the name before it, to the path in the file, relative to the folder of the link |
| A file name ending in `~unreadable` | A file of the name before it that the conformance test makes unreadable to the process, with a mode that refuses it |
| A file name ending in `~unlistable` | A folder of the name before it that the conformance test makes unlistable to the process, with a mode that refuses it |
| A path name `~dot` or `~dotdot` | `.` or `..`, which a folder cannot be named |
| A folder of that name, `.jar` or `.zip` | A zip file, as above |

## The base inputs

`base/inputs/client.jar` is the client jar of the version `1.20.1` and is what every case starts
with. Its `version.json` has the `id` `1.20.1`. It gives three entries to the archive, the block
state, the model and the texture of `minecraft:stone`, and holds five that the archive does not
take: a language file, a loot table, a class, `pack.mcmeta`, and `version.json` itself. A case that
needs a client of another shape names another jar of its own, such as `server.jar`.

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `usage-missing-command` | `R-ASSETS-4`, `R-ASSETS-6` | `ae assets` alone is `missing_command` |
| `usage-unknown-option-after-assets` | `R-ASSETS-4`, `R-ASSETS-6` | An option where the command is due is `unknown_option` |
| `usage-unknown-command` | `R-ASSETS-4`, `R-ASSETS-6` | A word that is not `build` is `unknown_command` |
| `usage-unexpected-argument` | `R-ASSETS-4`, `R-ASSETS-6` | A word where an option is due is `unexpected_argument` |
| `usage-unknown-option` | `R-ASSETS-4`, `R-ASSETS-6` | An option the command lacks is `unknown_option`, before the missing options |
| `usage-second-game` | `R-ASSETS-3`, `R-ASSETS-4`, `R-ASSETS-6` | A second `--game` is `unexpected_argument`, though its value is bad too |
| `usage-second-without-value` | `R-ASSETS-3`, `R-ASSETS-4`, `R-ASSETS-6` | A second `--out` with no value is `unexpected_argument`, not `missing_option` |
| `usage-second-mods` | `R-ASSETS-3`, `R-ASSETS-4`, `R-ASSETS-6` | A second `--mods` is `unexpected_argument` |
| `usage-option-without-value` | `R-ASSETS-4`, `R-ASSETS-6` | An option with no value is `missing_option` |
| `usage-missing-game` | `R-ASSETS-3`, `R-ASSETS-4`, `R-ASSETS-6` | No `--game` is `missing_option` |
| `usage-missing-client` | `R-ASSETS-3`, `R-ASSETS-4`, `R-ASSETS-6` | No `--client` is `missing_option` |
| `usage-missing-out` | `R-ASSETS-3`, `R-ASSETS-4`, `R-ASSETS-6` | No `--out` is `missing_option` |
| `usage-game-bad-character` | `R-ASSETS-4`, `R-ASSETS-5`, `R-ASSETS-6` | A `/` in a game version is `invalid_value` |
| `usage-game-too-long` | `R-ASSETS-4`, `R-ASSETS-5`, `R-ASSETS-6` | 65 characters are one too many |
| `usage-game-non-ascii` | `R-ASSETS-4`, `R-ASSETS-5`, `R-ASSETS-6` | An Arabic-Indic digit is no digit of a game version |
| `usage-empty-client` | `R-ASSETS-4`, `R-ASSETS-5`, `R-ASSETS-6` | An empty value is `invalid_value` |
| `usage-help-as-value` | `R-ASSETS-4`, `R-ASSETS-5`, `R-ASSETS-6`, `R-HELP-1` | `--help` after `--game` is its value |
| `usage-json-after-assets` | `R-ASSETS-3`, `R-ASSETS-4`, `R-ASSETS-6` | `--json` after `assets` is an unknown option |
| `usage-json-help` | `R-ASSETS-4`, `R-ASSETS-6`, `R-HELP-3` | With `--json`, `--help` is an unknown option |
| `usage-invalid-before-unknown` | `R-ASSETS-4`, `R-ASSETS-5`, `R-ASSETS-6` | The leftmost problem decides: a bad value before an unknown option |
| `usage-unknown-before-invalid` | `R-ASSETS-4`, `R-ASSETS-6` | The leftmost problem decides: an unknown option before a bad value |
| `help-build` | `R-ASSETS-31`, `R-HELP-1`, `R-HELP-2` | The help of `ae assets build` |
| `help-assets` | `R-ASSETS-32`, `R-HELP-1`, `R-HELP-2` | The help of `ae assets` |
| `help-root` | `R-ASSETS-33`, `R-HELP-2` | The line `ae --help` holds for `assets` |
| `vanilla-only` | `R-ASSETS-1`, `R-ASSETS-2`, `R-ASSETS-7`, `R-ASSETS-14`, `R-ASSETS-26`, `R-ASSETS-27`, `R-ASSETS-28` | Only the client: three entries taken, five not, as a JSON stream |
| `vanilla-only-text` | `R-ASSETS-2`, `R-ASSETS-28` | The same run prints `built:` and the path |
| `names-taken` | `R-ASSETS-7` | A dot in a name, another namespace and a deep path are taken |
| `names-skipped` | `R-ASSETS-7` | Thirteen names that are not taken, each for another reason |
| `colormaps-are-textures` | `R-ASSETS-17`, `R-ASSETS-18` | A pack's grass colormap replaces the client's like any texture |
| `mods-order` | `R-ASSETS-14`, `R-ASSETS-17` | Mods are ordered by code point of their names, so `a.jar` wins over `B.jar` |
| `mods-ignored` | `R-ASSETS-1`, `R-ASSETS-14` | A text file, `X.JAR`, a `.zip` and a jar below a folder are not read as mods |
| `mods-folder-without-jars` | `R-ASSETS-14` | A folder with no jar gives no mod |
| `mod-without-assets` | `R-ASSETS-1`, `R-ASSETS-25` | A mod with only code is listed with `supplied` 0 |
| `packs-order` | `R-ASSETS-3`, `R-ASSETS-5`, `R-ASSETS-17` | Packs are ordered by their options, and `-b.zip` is a value, not an option |
| `all-sources` | `R-ASSETS-3`, `R-ASSETS-17`, `R-ASSETS-25`, `R-ASSETS-26` | Client, mod and pack replace one texture, with the options in another order |
| `replacement-is-whole` | `R-ASSETS-18` | A pack's block state, model and texture replace the client's whole |
| `nested-fabric-forge` | `R-ASSETS-15`, `R-ASSETS-17`, `R-ASSETS-27` | Nested jars of both folders, in order, and the jars that are none |
| `nested-between-mods` | `R-ASSETS-15`, `R-ASSETS-17` | The order of mods and their nested jars, and no nested jar in a client or a pack |
| `nested-four-levels` | `R-ASSETS-16` | A mod nesting a library nesting a module nesting a jar, as Create does, is read to level 4 |
| `nested-eight-levels` | `R-ASSETS-16` | The jar at level 8 supplies |
| `nested-depth-first` | `R-ASSETS-15`, `R-ASSETS-17` | A nested jar with a jar of its own is read before its sibling |
| `nested-jar-at-the-bound` | `R-ASSETS-35` | A nested jar of exactly 268,435,456 bytes is not too large |
| `nested-jar-past-the-bound` | `R-ASSETS-35` | One byte more is `nested_too_large` |
| `mods-hidden-files` | `R-ASSETS-14` | `._a.jar` and a sound `.b.jar` are not mods |
| `mods-missing-before-packs` | `R-ASSETS-22` | A missing mods folder is found before a missing pack |
| `unreadable-source` | `R-ASSETS-27`, `R-ASSETS-34` | A source the system refuses ends the run with exit status 4, before a refusal |
| `unreadable-mods-folder` | `R-ASSETS-34` | A `--mods` folder the system refuses to list ends the run with exit status 4 and no `progress` |
| `entry-findings-in-reading-order` | `R-ASSETS-19` | Entries too large are ordered by source, then by name |
| `output-is-input-hides-a-bound` | `R-ASSETS-21` | `output_is_input` is given alone |
| `bound-refusal-beats-write-failure` | `R-ASSETS-22`, `R-ASSETS-29` | A bound refuses the run before the write is tried |
| `output-is-a-mod-place-by-case` | `R-ASSETS-21` | `Mods` and `mods` are one folder on a file system that ignores case |
| `output-is-a-mod-place-by-link` | `R-ASSETS-21` | A symbolic link to the mods folder leads to it |
| `nested-jar-without-a-stem` | `R-ASSETS-15` | `META-INF/jars/.jar` is a nested jar: its name is four characters that end in `.jar` |
| `output-names-a-mod-by-case` | `R-ASSETS-21` | `--out mods/A.JAR` names the mod `mods/a.jar` on a file system that ignores case |
| `client-absolute-path` | `R-ASSETS-8` | An absolute path names the file it names |
| `names-read-only-where-read` | `R-ASSETS-10` | A nested jar name twice in a pack and `version.json` twice in a mod are accepted |
| `client-version-nested-member-twice` | `R-ASSETS-11` | A member name twice below the top of `version.json` |
| `usage-empty-out` | `R-ASSETS-4`, `R-ASSETS-5`, `R-ASSETS-6` | An empty `--out` is `invalid_value` |
| `usage-empty-mods` | `R-ASSETS-4`, `R-ASSETS-5`, `R-ASSETS-6` | An empty `--mods` is `invalid_value` |
| `usage-empty-pack` | `R-ASSETS-4`, `R-ASSETS-5`, `R-ASSETS-6` | An empty `--pack` is `invalid_value` |
| `usage-second-client` | `R-ASSETS-3`, `R-ASSETS-4`, `R-ASSETS-6` | A second `--client` is `unexpected_argument` |
| `usage-unknown-command-with-help` | `R-ASSETS-4`, `R-ASSETS-6`, `R-HELP-1` | `ae assets frob --help` prints no help |
| `help-after-options` | `R-ASSETS-31`, `R-HELP-1`, `R-HELP-2` | `--help` after other options asks for help |
| `entry-order` | `R-ASSETS-24` | The entries are ordered by whole name, not by folder |
| `out-replaces-a-file` | `R-ASSETS-23` | A file at `--out` is replaced |
| `out-in-mods-not-a-jar` | `R-ASSETS-21` | `--out` in the mods folder, not ending in `.jar`, is allowed |
| `game-of-64-characters` | `R-ASSETS-5` | The longest game version is accepted |
| `entry-at-bound` | `R-ASSETS-19` | A texture of 67,108,864 bytes is kept |
| `entry-past-bound` | `R-ASSETS-19` | A texture one byte past it refuses the run |
| `entries-past-bound-twice` | `R-ASSETS-19`, `R-ASSETS-20` | Two textures too large are two findings, and the total is not judged |
| `total-at-bound` | `R-ASSETS-20` | Entries that hold exactly 536,870,912 bytes are kept |
| `total-past-bound` | `R-ASSETS-20` | One byte more refuses the run |
| `replaced-large-entries` | `R-ASSETS-19`, `R-ASSETS-20` | Entries a pack replaces count toward neither bound |
| `refused-source-hides-bounds` | `R-ASSETS-22` | A refused source hides a bound the others would break |
| `client-missing` | `R-ASSETS-8` | A missing client |
| `client-not-a-zip` | `R-ASSETS-9` | A client that is a text file |
| `client-is-a-folder` | `R-ASSETS-9` | A client that is a folder |
| `client-duplicate-entry` | `R-ASSETS-10` | A model twice in the client |
| `client-duplicate-version` | `R-ASSETS-10` | `version.json` twice |
| `client-duplicate-unread-name` | `R-ASSETS-10` | A class twice is no reason to refuse |
| `client-duplicate-before-no-version` | `R-ASSETS-10`, `R-ASSETS-22` | A duplicate is found before a missing `version.json` |
| `client-no-version-entry` | `R-ASSETS-11` | No `version.json` |
| `client-version-not-json` | `R-ASSETS-11` | `version.json` that is no JSON |
| `client-version-not-an-object` | `R-ASSETS-11` | `version.json` that is an array |
| `client-version-no-id` | `R-ASSETS-11` | `version.json` with no `id` |
| `client-version-id-not-a-string` | `R-ASSETS-11` | An `id` that is a number |
| `client-version-member-twice` | `R-ASSETS-11` | A member name twice |
| `client-wrong-game` | `R-ASSETS-12` | A client of another version, though `--game` is the start of its `id` |
| `client-wrong-game-longer` | `R-ASSETS-12` | A `--game` that starts with the `id` of the client is another version |
| `client-wrong-game-by-case` | `R-ASSETS-12` | An `id` and a `--game` that differ in case are two versions |
| `client-wrong-game-before-no-assets` | `R-ASSETS-12`, `R-ASSETS-22` | A wrong version is found before no assets |
| `client-no-assets` | `R-ASSETS-13` | The jar of a server |
| `mods-folder-missing` | `R-ASSETS-8` | A `--mods` path with nothing at it |
| `mods-is-a-file` | `R-ASSETS-8` | A `--mods` path that is a file |
| `refusals-in-reading-order` | `R-ASSETS-8`, `R-ASSETS-9`, `R-ASSETS-10`, `R-ASSETS-12`, `R-ASSETS-22`, `R-ASSETS-27`, `R-ASSETS-29` | Nine findings in the order of reading, as a JSON stream |
| `mod-not-a-zip-slash` | `R-ASSETS-9` | A mod named with a single `/` after a `--mods` value that ends in one |
| `nested-too-deep` | `R-ASSETS-16` | A jar at level 9 is refused and not read |
| `nested-too-deep-though-too-large` | `R-ASSETS-16` | A jar at level 9 past 268,435,456 bytes is `nested_too_deep`: the level is judged first |
| `mod-duplicate-nested-name` | `R-ASSETS-10` | A nested jar name twice |
| `output-is-the-client` | `R-ASSETS-21` | `--out` is the client jar |
| `output-is-the-client-respelled` | `R-ASSETS-21` | The same through `.` and `..` |
| `output-is-the-client-json` | `R-ASSETS-21`, `R-ASSETS-27` | The same as a JSON stream: `started` and `refused`, no `progress` |
| `output-is-input-before-unreadable-sources` | `R-ASSETS-21`, `R-ASSETS-34` | `output_is_input` is given alone though the mods folder cannot be listed and a pack cannot be read |
| `output-is-a-dot-file-in-mods` | `R-ASSETS-14`, `R-ASSETS-21` | `--out mods/.x.jar` is not a mod place: the run finishes |
| `output-is-a-pack` | `R-ASSETS-21` | `--out` is a pack |
| `output-is-a-mod-place` | `R-ASSETS-21`, `R-ASSETS-22` | `--out` where a mod would be, found alone though a pack is missing |
| `write-failure` | `R-ASSETS-27`, `R-ASSETS-30` | The folder of `--out` does not exist: `failed`, exit status 4 |
| `refusal-beats-write-failure` | `R-ASSETS-22`, `R-ASSETS-29` | A refusal comes before the write is tried |
