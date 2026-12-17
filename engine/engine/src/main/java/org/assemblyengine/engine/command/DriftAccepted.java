package org.assemblyengine.engine.command;

import java.util.Optional;

/// The drifted records retired, and the acceptance file if any.
public record DriftAccepted(long accepted, Optional<String> acceptance) {}
