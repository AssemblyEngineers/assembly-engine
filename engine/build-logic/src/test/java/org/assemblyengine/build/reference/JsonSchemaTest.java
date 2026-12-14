package org.assemblyengine.build.reference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The schema subset the finding-catalog check validates with, run against the checked-in
/// `findings.schema.json` so a catalog that breaks it is caught for the right reasons.
class JsonSchemaTest {
  private static final String ENTRY =
      "\"name\": \"bind.member\", \"owner\": \"kernel\", \"severity\": \"error\", \"downgradable\": false, "
          + "\"causes\": [\"missing\"], \"message\": \"m\", \"remedy\": \"r\", "
          + "\"explanation\": \"e\", \"example\": \"x\"";

  @Test
  void theCheckedInCatalogMatchesItsSchema() throws IOException, ReferenceJson.Refused {
    Path repository = Path.of(System.getProperty("assembly.engineDir")).getParent();

    assertEquals(
        List.of(),
        schema()
            .validate(
                "c",
                ReferenceJson.parse(
                    Files.readAllBytes(repository.resolve(FindingCatalog.CATALOG)))));
  }

  @Test
  void everyWayAnEntryBreaksTheSchemaIsReported() throws IOException, ReferenceJson.Refused {
    String catalog =
        "{\n"
            + "\"AE2003\": {"
            + ENTRY
            + "},\n"
            + "\"AE9001\": {"
            + ENTRY
            + "},\n"
            + "\"AE2004\": {"
            + ENTRY.replace("\"error\"", "\"loud\"").replace("[\"missing\"]", "[\"a\", \"a\"]")
            + "},\n"
            + "\"AE2005\": {"
            + ENTRY.replace("\"m\"", "\"\"").replace("\"bind.member\"", "\"Bind\"")
            + ", \"extra\": 1},\n"
            + "\"AE2006\": {\"name\": \"bind.x\", \"causes\": []}\n"
            + "}\n";

    List<String> messages =
        schema().validate("c", parse(catalog)).stream()
            .map(f -> f.line() + " " + f.message())
            .toList();

    assertContains(messages, "3 the key /AE9001 must match");
    assertContains(messages, "4 /AE2004/severity must be one of");
    assertContains(messages, "4 /AE2004/causes/1 repeats item 0");
    assertContains(messages, "5 /AE2005/name must match");
    assertContains(messages, "5 /AE2005/message must be at least 1 characters long");
    assertContains(messages, "5 /AE2005/extra is not allowed");
    assertContains(messages, "6 /AE2006 is missing owner");
    assertContains(messages, "6 /AE2006/causes must have at least 1 items");
    // The eight above, and the six other members AE2006 is missing.
    assertEquals(14, messages.size(), messages.toString());
  }

  @Test
  void aSchemaWithAKeywordTheSubsetLacksIsRefused() {
    var refused =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                JsonSchema.of(
                    parse(
                        "{\"$schema\": \"https://json-schema.org/draft/2020-12/schema\", \"oneOf\": []}")));

    assertTrue(
        refused.getMessage().contains("the keyword oneOf is not supported"), refused.getMessage());
  }

  @Test
  void aSchemaOfAnotherDialectIsRefused() {
    assertThrows(
        IllegalArgumentException.class,
        () -> JsonSchema.of(parse("{\"$schema\": \"http://json-schema.org/draft-07/schema#\"}")));
  }

  private static JsonSchema schema() throws IOException, ReferenceJson.Refused {
    Path repository = Path.of(System.getProperty("assembly.engineDir")).getParent();
    return JsonSchema.of(
        ReferenceJson.parse(Files.readAllBytes(repository.resolve(FindingCatalog.SCHEMA))));
  }

  private static ReferenceJson.Json parse(String text) throws ReferenceJson.Refused {
    return ReferenceJson.parse(text.getBytes(StandardCharsets.UTF_8));
  }

  private static void assertContains(List<String> messages, String prefix) {
    assertTrue(
        messages.stream().anyMatch(m -> m.startsWith(prefix)),
        "expected " + prefix + " in " + messages);
  }
}
