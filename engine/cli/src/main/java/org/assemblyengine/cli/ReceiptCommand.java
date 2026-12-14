package org.assemblyengine.cli;

import picocli.CommandLine.Command;

/// `ae receipt`: the commands on what a receipt store keeps beside the receipts, of which there is
/// one, `note`.
@Command(
    name = "receipt",
    description = "Records what was looked at before a live apply or rollback.",
    subcommands = ReceiptNoteCommand.class,
    synopsisSubcommandLabel = "COMMAND",
    preprocessor = ArgumentOrder.CommandWord.class)
final class ReceiptCommand {}
