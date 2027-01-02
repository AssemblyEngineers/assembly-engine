package org.assemblyengine.engine.command;

import java.util.Optional;

/// The authoring API levels the `ae` at hand loads. The engine depends on no authoring module, so
/// whoever adds components says.
@FunctionalInterface
public interface AuthoringLevels {
  /// Why an authoring part built against the level cannot be loaded, or nothing when it can.
  Optional<String> refusal(String level);
}
