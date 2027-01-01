package org.assemblyengine.cli;

import picocli.CommandLine.Command;

/// `ae component`: the commands on the components a site locks, `add` and `remove`.
@Command(
    name = "component",
    description = "Adds components to the world's lock or removes them from it.",
    subcommands = {ComponentAddCommand.class, ComponentRemoveCommand.class},
    // A command word is required; picocli would write it before `--help` as an option.
    customSynopsis = "ae component COMMAND [--help]",
    preprocessor = ArgumentOrder.CommandWord.class)
final class ComponentCommand {}
