package org.assemblyengine.engine.core;

/// A named site in a finding or an expansion chain.
public record Origin(String label, SourceRange range) {}
