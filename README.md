<h1>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/images/assembly-engine-dark.svg">
    <img src="docs/images/assembly-engine-light.svg" alt="Assembly Engine" height="72">
  </picture>
</h1>

[![CI status](https://img.shields.io/github/actions/workflow/status/AssemblyEngineers/assembly-engine/verify.yml?branch=main&label=CI)](https://github.com/AssemblyEngineers/assembly-engine/actions/workflows/verify.yml?query=branch%3Amain)
[![Latest release](https://img.shields.io/github/v/release/AssemblyEngineers/assembly-engine?filter=!*api*&label=release&color=c93a28)](https://github.com/AssemblyEngineers/assembly-engine/releases)
[![Apache License 2.0](https://img.shields.io/github/license/AssemblyEngineers/assembly-engine?label=license&color=blue)](LICENSE)

Assembly Engine builds in Minecraft from code. You describe what should stand in the world in text
files. The engine compares that with the blocks already there, shows you every block it would
change, and makes the changes together. If you don't like the result, one command rolls it back.

[Website](https://assemblyengine.org) ·
[Your first plan](https://assemblyengine.org/docs/latest/guides/first-plan/) ·
[Documentation](https://assemblyengine.org/docs/latest/) ·
[Releases](https://github.com/AssemblyEngineers/assembly-engine/releases)

| Design | Plan | Apply |
| :---: | :---: | :---: |
| <img src="docs/images/world-design.svg" width="270" alt="Three pavilions and a bridge drawn as white outlines over a gray hillside"> | <img src="docs/images/world-plan.svg" width="270" alt="The same hillside with the blocks to change in color: ground in ochre, pavilions in red, the bridge in blue"> | <img src="docs/images/world-built.svg" width="270" alt="The finished hillside with three pavilions, a road and a bridge"> |
| Say what should exist. | See each block that would change. | Build it, or roll it back. |

## Install

With [Homebrew](https://brew.sh), on macOS or Linux:

```sh
brew install AssemblyEngineers/tap/ae
```

Without Homebrew, use the install script. It needs no administrator rights and no Java: copy
the command from [Install the CLI](https://assemblyengine.org/docs/latest/guides/first-plan/#install-the-cli).

`ae` runs on macOS and on Linux with glibc, on arm64 and x64. There is no Windows version yet.

To change a world, `ae` talks to a small mod on a Minecraft 1.20.1 server with Fabric.
[Connect a server](https://assemblyengine.org/docs/latest/guides/connect-a-server/) sets one up.
Players need no mod.

## What it looks like

This is a stone platform, ten blocks long and eight wide:

```
cells platform {
  box = { min = [3, -60, 4] max = [12, -60, 11] }
  block = "minecraft:polished_andesite"
}
```

Once your project is connected to a server, three commands take it into the world and out again:

- `ae plan` works out the 80 blocks to place and writes them to a plan you can inspect. The world
  stays as it is.
- `ae apply` makes the changes in the plan and writes a receipt. If the blocks there no longer
  match the ones you planned against, it stops and changes nothing.
- `ae rollback` uses the receipt to put back what was there before. It leaves blocks alone that
  have changed since, but doesn't count a swap between grass, mycelium and dirt as a change.

[Your first plan](https://assemblyengine.org/docs/latest/guides/first-plan/) walks through all of
it on a test world.

## Where to go next

- To design beside a 3D view, use [Assembly Studio](https://github.com/AssemblyEngineers/assembly-studio),
  the desktop app for the engine.
- To have a coding agent write the designs, read
  [Work with an agent](https://assemblyengine.org/docs/latest/guides/agents/). `ae --json`
  answers in JSON, and an agent's changes go through the same plan as yours.
- [Extensions](https://assemblyengine.org/extensions/) add new kinds of things to build, which can
  adapt to the ground they stand on. You can
  [write your own](https://assemblyengine.org/docs/latest/extensions/overview/) in Java.

## Status

Assembly Engine is under active development. Try it on a copy of your world first, and keep a
backup. Read the notes of a release before you update, since an older `ae` can't always read files
that a newer one wrote.

## Working on the engine

You need Java 25 and a C compiler. From a checkout, `./bin/ae --help` builds and runs the command,
and `./gradlew check` in `engine/` runs the checks.

- [Working on Assembly Engine](docs/development.md): layout, tests, packages and releases
- [The extension APIs](docs/extension-apis.md): versions and the newest calls
- [Upgrade notes](docs/upgrade-notes.md): what newer calls mean for files you already have
- [Contributor instructions](AGENTS.md): the rules of this repository

Report a bug or suggest an idea in the
[issues](https://github.com/AssemblyEngineers/assembly-engine/issues).

## License

[Apache License 2.0](LICENSE)
