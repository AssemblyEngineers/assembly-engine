# New versions of `ae`

This contract covers how `ae` learns that a newer version is out, when it says so, and what `ae update` does. `ae` never installs anything by itself.

## The releases file

One static JSON file names the newest version of each product:

```json
{"format": "releases-1", "releases": {"ae": "0.7.0"}}
```

- The address is `https://assemblyengine.org/releases.json`. The variable `AE_RELEASES` names another one, for a mirror or a test. Only an https address is accepted, or an http address whose host is `localhost`, `127.0.0.1` or `[::1]`. Any other value gives no answer, and `ae` contacts nobody. The fixed address enters the code only when the file is public. Until then `ae` without the variable makes no request and prints no notice.
- `ae` reads the entry `ae` and ignores every other entry and field.
- A version is three numbers separated by periods, such as `0.7.0`. Each number has one to six digits and no leading zero. Versions are compared number by number.
- The file changes as the last step of a release, when the downloads are public. A file that is behind costs people a notice and breaks nothing.

The request is one `GET` with the headers `Host` and `User-Agent: ae`. It has no query, no cookie, and nothing about the version, the system, the person or the world. The host sees the network address, as with any request.

Only status 200 with at most 4,096 bytes of JSON in this format and a valid `ae` version counts as an answer. Everything else is no answer, including a redirect. The time limit covers the whole request, from looking up the host to the last byte.

The answer is not trusted. `ae` takes only the checked number from it, and prints only its own text.

## The notice

After a command, `ae` can write one line on standard error:

```text
ae 0.7.0 is out. Run `ae update` to install it, or `ae update --notice off` to hide this.
```

A copy from Homebrew says `brew upgrade ae` in place of `ae update`.

`ae` makes the request for a notice only when all of these hold:

- Standard input, standard output and standard error are each a terminal, and the variable `CI` is unset or empty.
- The line has no `--json`, and its command is not `update`.
- The command finished with status 0. Its output is already written.
- The copy was installed by the install script or by Homebrew. Any other copy belongs to the program or person that put it there, so it stays silent.
- The notice is not turned off.
- No request was made yet on this day, in UTC. `ae` records the day before it makes the request, and makes none when it cannot record it.

The request has one second. It can hold the prompt back for that long, once a day. Without an answer, or when the version is not newer, `ae` prints nothing. The exit status never changes. Two commands that end at the same moment can both ask.

## The files

| File | macOS | Linux |
| --- | --- | --- |
| `settings.json` | `~/Library/Application Support/Assembly Engine` | `$XDG_CONFIG_HOME/assembly-engine`, by default `~/.config/assembly-engine` |
| `update-check.json` | `~/Library/Caches/Assembly Engine` | `$XDG_CACHE_HOME/assembly-engine`, by default `~/.cache/assembly-engine` |

`settings.json` holds the setting. Any program may read it:

```json
{"format": "engine-settings-1", "updateNotice": false}
```

`ae update --notice off` and `ae update --notice on` write it. Without the file the notice is on. With a file that `ae` cannot read, the notice is off, since the file may be there to turn it off.

`update-check.json` holds the day of the last request, as `{"format": "update-check-1", "day": "2027-01-01"}`. It can be deleted at any time. A file that cannot be read counts as missing.

The day decides only whether the notice is due. No clock reaches a plan, a finding or any other output.

## `ae update`

`ae update` asks the releases file at once, whatever the day and the setting, with a time limit of ten seconds. When there is nothing newer it says so and exits with status 0. Otherwise it shows what would happen and asks:

```text
ae 0.6.1 -> 0.7.0
Release notes: https://github.com/AssemblyEngineers/assembly-engine/releases/tag/ae-0.7.0
Install it? [y/N]
```

Only `y` or `yes` installs. Any other answer changes nothing and exits with status 0. `ae update --yes` installs without asking, and is required when standard input or standard output is no terminal.

Installing runs the install script that came with the running copy, for the new version and the same folders. The script:

1. downloads `SHA256SUMS` and the package of that exact version, over https only, redirects included;
2. checks the package against `SHA256SUMS`;
3. runs the new `ae --version`, which must print the new version;
4. moves the new version beside the old one, and switches the `ae` link in one step.

A failure or an interruption before the switch leaves the old version in use. The old version stays installed after the switch, and `ae update` ends with the command that goes back to it. It deletes no version.

`ae update` takes no `--json`. Such a line is refused like `ae --json --version`.

### Which copies it updates

The install script writes the path of the link it made to the file `command-link` in the folder of versions. A copy is the script's when the file `command-link` beside it names a link that leads to this copy. A copy is Homebrew's when its real path has a folder `Cellar` above it.

`ae update` refuses in these cases with the finding AE8031, changes nothing and exits with the status of a refusal:

| Cause | When | Help |
| --- | --- | --- |
| `homebrew` | Homebrew installed this copy. | Run `brew upgrade ae`. |
| `other_copy` | Neither the script nor Homebrew installed this copy. | Update it the way it was installed. |
| `no_answer` | The releases file gave no answer. | Check the connection and try again. |
| `no_terminal` | Nobody can be asked, and `--yes` is missing. | Run `ae update --yes`. |
| `not_installed` | The script failed. Its own message is printed before. | The old version is still in use. |

## What the checks prove

`SHA256SUMS` proves that the package arrived as the release lists it. It does not prove who made the release: it comes from the same place as the package, so somebody who can replace one can replace both. That part rests on https and on who can publish releases of this repository.

Packages of `ae` have no signature of their own. On macOS the Java runtime inside is signed by the maker of that Java, which says nothing about `ae`. Once releases are signed, step 2 also checks that the new copy has the same signer as the running one.
