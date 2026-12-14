package org.assemblyengine.cli;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import org.assemblyengine.build.fixtures.OfferSchemas;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import tools.jackson.databind.JsonNode;

/// Identifies the schema of the transport that delivered a job result.
record OfferEnvelope(Transport transport, JsonNode result) {
  static final OfferSchemas SCHEMAS = load();

  private static OfferSchemas load() {
    try {
      return new OfferSchemas(Path.of(System.getProperty("assembly.engineDir")).getParent());
    } catch (IOException failed) {
      throw new UncheckedIOException(failed);
    }
  }

  /// The wire vocabulary is chosen by the caller, never guessed from the result.
  enum Transport {
    SERVE,
    STANDALONE;

    boolean accepts(JsonNode result) {
      return SCHEMAS.accepts(result, this == STANDALONE);
    }
  }

  static OfferEnvelope serve(JsonObject result) {
    return new OfferEnvelope(
        Transport.SERVE, AcceptanceMatrix.JSON.readTree(CanonicalJson.write(result)));
  }

  static OfferEnvelope standalone(JsonObject result) {
    return new OfferEnvelope(
        Transport.STANDALONE, AcceptanceMatrix.JSON.readTree(CanonicalJson.write(result)));
  }
}
