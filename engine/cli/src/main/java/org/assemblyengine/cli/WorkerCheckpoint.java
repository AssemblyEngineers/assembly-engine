package org.assemblyengine.cli;

import java.util.Optional;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.serve.Delivery;
import org.jspecify.annotations.Nullable;

/// The checkpoint from the delivery selected for an authoring request.
record WorkerCheckpoint(String snapshot, Delivery.Load load, JsonObject contents) {
  /// An explicitly named snapshot must match the generation retained when the request was taken.
  static Optional<WorkerCheckpoint> current(Delivery.Retained retained, @Nullable String named) {
    var snapshot = retained.snapshot();
    if (snapshot.isEmpty() || (named != null && !named.equals(snapshot.orElseThrow()))) {
      return Optional.empty();
    }
    return retained
        .load()
        .flatMap(load ->
            load.checkpoint()
                .map(checkpoint -> new WorkerCheckpoint(snapshot.orElseThrow(), load, checkpoint)));
  }
}
