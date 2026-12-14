package org.assemblyengine.cli;

import picocli.CommandLine.Command;

/// `ae assets`: the commands that build the files renders and scene tiles read. `build` is the one
/// it has.
@Command(
    name = "assets",
    description = "Builds the files that renders and scene tiles read.",
    subcommands = {AssetsBuildCommand.class},
    synopsisSubcommandLabel = "COMMAND",
    preprocessor = ArgumentOrder.CommandWord.class)
final class AssetsCommand {}
