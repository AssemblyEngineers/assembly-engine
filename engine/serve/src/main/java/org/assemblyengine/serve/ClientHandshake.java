package org.assemblyengine.serve;

import java.io.IOException;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.WorldLayout;

/// Checks the identifiers the client inspected before the session can recover files or run work.
final class ClientHandshake {
  private static final String FORMAT_REFUSAL =
      "This world uses world format 2, and the app that opened it doesn't support that. "
          + "Update the app. Your files are unchanged.";
  private final WorldLayout selected;

  ClientHandshake(WorldLayout selected) {
    this.selected = selected;
  }

  /// A client without the selected format needs an update. A different identity needs a new
  /// inspection.
  Optional<String> refusal(Params params) {
    Params ae = params.at("initializationOptions").at("ae");
    var features =
        new JsonArray(selected.features().stream().<JsonValue>map(JsonString::new).toList());
    if ((!selected.features().isEmpty() || ae.member("features").isPresent())
        && !ae.member("features").equals(Optional.of(features))) {
      return Optional.of("This world needs a newer client. Your files are unchanged.");
    }
    if (!ae.member("worldFormat").equals(Optional.of(new JsonInteger(2)))
        || !ae.string("world")
        || !ae.string("assembly")) {
      return Optional.of(FORMAT_REFUSAL);
    }
    if (!ae.member("world").equals(Optional.of(new JsonString(selected.world())))
        || !ae.member("assembly").equals(Optional.of(new JsonString(selected.assembly())))) {
      return Optional.of(
          "The selected world or assembly differs from the inspection. Your files are unchanged.");
    }
    return Optional.empty();
  }

  /// Reopen the selected root immediately before recovery in case the headers changed.
  JobLedger open() throws IOException {
    WorldLayout current = WorldLayout.open(selected.root());
    if (!current.world().equals(selected.world())
        || !current.assembly().equals(selected.assembly())
        || !current.features().equals(selected.features())) {
      throw new IOException("The world changed during initialization.");
    }
    var ledger = JobLedger.openWorld(current);
    try {
      org.assemblyengine.engine.Engine.recoverScene(current);
      return ledger;
    } catch (IOException failure) {
      ledger.close();
      throw failure;
    }
  }
}
