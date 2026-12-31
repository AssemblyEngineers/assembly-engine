package org.assemblyengine.cli;

import picocli.CommandLine.Command;

/// `ae index`: the commands on the site's ownership index, `verify`, `diff` and `accept-drift`.
@Command(
    name = "index",
    description = "Verifies the world's ownership index, or finds and accepts its drift.",
    subcommands = {IndexVerifyCommand.class, IndexDiffCommand.class, IndexAcceptDriftCommand.class},
    synopsisSubcommandLabel = "COMMAND",
    preprocessor = ArgumentOrder.CommandWord.class)
final class IndexCommand {}
