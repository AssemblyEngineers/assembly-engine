package org.assemblyengine.build.fixtures;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.dialect.Dialects;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/// The two published job-result envelopes, loaded once per repository under test.
public final class OfferSchemas {
  private final Schema live;
  private final Schema saved;

  public OfferSchemas(Path repository) throws IOException {
    Path directory = repository.resolve(ContractSchemas.DIRECTORY);
    live = result(directory, "serve-job.schema.json");
    saved = result(directory, "solve-events.schema.json");
  }

  /// Checks the complete result, including metadata excluded from retirement identity.
  public boolean accepts(JsonNode value, boolean standalone) {
    return (standalone ? saved : live).validate(value).isEmpty();
  }

  private static Schema result(Path directory, String name) throws IOException {
    String address = "https://assembly.invalid/schemas/" + name;
    var documents = Map.of(address, Files.readString(directory.resolve(name)));
    var schema =
        SchemaRegistry.withDialect(Dialects.getDraft202012(), b -> b.schemas(documents))
            .getSchema(SchemaLocation.of(address + "#/$defs/result"));
    schema.initializeValidators();
    return schema;
  }
}
