package org.assemblyengine.cli;

import picocli.CommandLine.Command;

/// Commands that inspect a kit.
@Command(
    name = "kit",
    description = "Inspects a kit.",
    subcommands = {KitHeightsCommand.class},
    synopsisSubcommandLabel = "COMMAND",
    preprocessor = ArgumentOrder.CommandWord.class)
final class KitCommand {}
