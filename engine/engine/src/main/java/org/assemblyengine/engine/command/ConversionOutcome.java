package org.assemblyengine.engine.command;

import java.util.Optional;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.layout.WorldView;

/// What a confirmed conversion, undo or recovery did.
///
/// @param result the canonical result, whose reason can quote a design
/// @param refusal what refused the operation, for a reader that must not get a quote of the design,
///   or empty when nothing did
public record ConversionOutcome(JsonObject result, Optional<WorldView.Invalid> refusal) {}
