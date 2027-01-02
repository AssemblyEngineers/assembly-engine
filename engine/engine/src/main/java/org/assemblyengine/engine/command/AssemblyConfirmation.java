package org.assemblyengine.engine.command;

import java.util.Optional;

/// An absent fingerprint requests a preview. A supplied value must be checked even if malformed.
public record AssemblyConfirmation(Optional<String> fingerprint) {}
