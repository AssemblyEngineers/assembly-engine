# Folders of a world while a command writes

A command that solves or saves an offer writes and deletes files in the world's solver store. Another program with access to the world can rename one of those folders in the meantime and put a link in its place. This contract keeps such a swap from leading the command to a file outside the world.

It covers `data/stores`, `data/solved`, `.ae-world/bindings` and `.ae-world/jobs` with everything below them, and the folders between them and the world. In an older site, `.ae` takes the place of `.ae-world`.

## The promise

The path of the world is trusted when a command starts. Below it, the command follows no link to a folder or a file. Nothing another program does to the name of a folder leads it to read, write or delete a file outside the world.

The command holds every folder from the world down to the one it works in until its work there is done. Holding keeps the promise in one of two ways:

- Every operation is relative to the open folder. A folder that was moved is still the one the command works in.
- The folder cannot be renamed, deleted or turned into a link while it is held, so its path stays true. Another program that tries is refused for that time.

A command that cannot hold a folder refuses before it writes anything there, and never continues without the protection. Files it wrote before the refusal follow the rules for an interrupted command.

Commands that only read a design, such as `ae check`, don't need to hold folders and work on every file system.

## Several commands at once

Holding never keeps a second `ae` command from working in the same world. An editor session and a command in a terminal can hold the same folder at once.

| Folder | Who uses it |
| --- | --- |
| The world, `data`, `data/stores` and the stores in it, `data/solved`, `.ae-world`, `.ae-world/bindings` | Any number of commands read them. Accepting a solve writes there under the accept lock. |
| `.ae-world/jobs` | Every session keeps its ledger here. Commands create and delete job folders and replace the record of the last stale solve. |
| `.ae-world/jobs/<job>` and everything below | One command. |

## Code that runs during a solve

An extension's code, or a program it starts, can create, replace and delete files in the folder of its own job while the command holds it. It cannot rename, delete or replace that folder on a system that refuses such changes to a held folder.

## Windows

Windows keeps the promise in the second way. The command opens each folder itself, without following a link, and allows others to read and write in it but not to delete or rename it. Two things need care:

- Java does not report a junction as a symbolic link. Ask the open folder whether it is a link, not its path.
- Windows can turn an empty folder into a junction even while it is held. A folder with something in it cannot become one. A folder above the one in use always holds the next one. In the folder in use, the command keeps a file open that nobody can delete.

Take these steps in the folder in use, so that there is no moment without protection:

1. Open it and allow others only to read. Nobody can turn it into a link now.
2. Refuse if it is a link.
3. Create the kept file and hold it open without allowing its deletion. A ledger that the session already holds this way serves as the kept file of `.ae-world/jobs`.
4. Open the folder a second time, allow others to read and write, and close the first handle. Files in it can be replaced only from here on.

Delete the kept file before releasing the folder. One that an interrupted command left behind is treated as scratch and never as part of an offer.

Virus scanners, search and file windows can have a folder open for a moment in a way that prevents holding it. So can a second `ae` command that takes the steps above at the same time. Try a fixed number of times with a fixed pause, without reading the clock, and then refuse with the path of the folder.

A scanner can also have the kept file open when it is to be deleted. Use the same tries there. A kept file that still cannot be deleted stays behind as scratch and does not change the result of the command.

## Supported file systems

A file system is supported when it refuses the changes above, gives every folder an identity that survives a rename, and can make a change to a folder durable.

| On Windows | Supported | Reason |
| --- | --- | --- |
| NTFS and ReFS on a disk of this computer | yes | |
| exFAT | no | It gives folders no lasting identity. |
| A network share | no | It cannot make a change to a folder durable. |
| Any other | no | It has not been tested. |

A share reports the file system of the computer behind it, so the name `NTFS` alone is not enough. Ask whether the folder is remote as well.

On an unsupported file system a command that would write to the solver store refuses before its first write. The refusal names the file system, or says that the world is on a network share, and advises keeping the world on an NTFS disk of this computer.

## Tests

The same tests run on every supported system. They swap the folder in use, each folder above it and the world, before and between the operations of a command. They accept a refusal or a file in the right folder, and never a file outside.

On Windows they also cover a junction in place of an empty folder, two commands in one folder, a folder that another program keeps open, a separate program working in the folder of a job, and an unsupported file system.
