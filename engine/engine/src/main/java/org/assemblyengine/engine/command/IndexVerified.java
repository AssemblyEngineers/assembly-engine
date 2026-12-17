package org.assemblyengine.engine.command;

import java.util.Optional;

/// An ownership index that agrees with its contract.
public record IndexVerified(long files, Optional<String> receipt, long records) {}
