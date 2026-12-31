package org.assemblyengine.cli;

import picocli.CommandLine.Command;

/// `ae prune`: removes stored files that nothing in the site needs. The word after `prune` says
/// which files.
@Command(
    name = "prune",
    description = "Removes stored files that nothing in the world needs.",
    subcommands = {PruneSnapshotsCommand.class, PruneSceneCommand.class},
    synopsisSubcommandLabel = "COMMAND",
    preprocessor = ArgumentOrder.CommandWord.class)
final class PruneCommand {}
