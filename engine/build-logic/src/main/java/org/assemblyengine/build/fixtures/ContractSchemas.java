package org.assemblyengine.build.fixtures;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.dialect.Dialect;
import com.networknt.schema.dialect.Dialects;
import com.networknt.schema.keyword.NonValidationKeyword;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import org.assemblyengine.build.findings.Finding;
import org.assemblyengine.build.reference.ReferenceJson;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/// The JSON Schema 2020-12 documents of the contracts' `schemas` directory as the contract fixture
/// checks read them: each schema checked as a document before it validates anything, and the sync
/// protocol whose definitions several of them keep.
final class ContractSchemas {
  static final String DIRECTORY = "contracts/schemas";

  // Each schema is registered under an address of its own, so that its local references resolve.
  private static final String BASE = "https://assembly.invalid/schemas/";
  private static final String DIALECT = "https://json-schema.org/draft/2020-12/schema";
  private static final String COMPONENTS = "#/components/schemas/";
  private static final String DEFS = "#/$defs/";
  private static final ObjectMapper JSON = new ObjectMapper();

  private ContractSchemas() {}

  /// A schema file read as JSON and loaded as a validator.
  record Loaded(JsonNode document, Schema schema) {}

  /// A schema and the findings produced while reading it.
  record SchemaReading(Optional<Loaded> loaded, List<Finding> findings) {}

  /// The protocol document and findings from reading it.
  record ProtocolReading(Optional<JsonNode> protocol, List<Finding> findings) {}

  /// The schema document and finding location shared by reference checks.
  private record ReferenceContext(JsonNode document, String path, List<Finding> findings) {}

  /// The path of a schema file, relative to the repository.
  static String path(String name) {
    return DIRECTORY + "/" + name;
  }

  /// The sync protocol document, or empty with a finding when it is missing or is not YAML.
  static ProtocolReading protocol(Path repository) throws IOException {
    Path file = repository.resolve(SyncProtocolFixtures.CONTRACT);
    if (!Files.isRegularFile(file)) {
      return new ProtocolReading(
          Optional.empty(),
          List.of(
              new Finding(
                  SyncProtocolFixtures.CONTRACT, 0, "the sync protocol contract is missing")));
    }

    try {
      return new ProtocolReading(
          Optional.of(
              YAMLMapper.builder()
                  .build()
                  .readTree(Files.readString(file, StandardCharsets.UTF_8))),
          List.of());
    } catch (JacksonException e) {
      return new ProtocolReading(
          Optional.empty(),
          List.of(
              new Finding(
                  SyncProtocolFixtures.CONTRACT, 0, "is not YAML: " + e.getOriginalMessage())));
    }
  }

  /// Reads a schema of the contracts' `schemas` directory by its file name and reports a finding
  /// for each way it is not a JSON Schema 2020-12 document: not JSON, another dialect, a reference
  /// to nothing under `$defs`, a keyword value the dialect does not allow, or a keyword the dialect
  /// does not know. The loaded value is empty when the validator cannot load it; a schema with an
  /// unknown keyword loads, so the caller can check it further, but a caller treats it as broken.
  static SchemaReading load(Path repository, String name) throws IOException {
    String path = path(name);
    Path file = repository.resolve(path);
    if (!Files.isRegularFile(file)) {
      return new SchemaReading(
          Optional.empty(), List.of(new Finding(path, 0, "the schema is missing")));
    }
    return read(path, name, Files.readAllBytes(file));
  }

  /// Reads a schema from its bytes as `load` reads a schema file, with each finding placed at the
  /// path given: the way a check reads a schema that a contract not yet in force amends.
  ///
  /// @param path the path the findings are placed at
  /// @param name the file name the schema is registered under, so that its local references resolve
  static SchemaReading read(String path, String name, byte[] bytes) {
    var findings = new ArrayList<Finding>();
    try {
      ReferenceJson.parse(bytes);
    } catch (ReferenceJson.Refused refused) {
      findings.add(
          new Finding(
              path, refused.line(), "is not JSON of a value: refused at " + refused.getMessage()));
      return new SchemaReading(Optional.empty(), List.copyOf(findings));
    }

    JsonNode document = JSON.readTree(bytes);
    int before = findings.size();
    if (!document.path("$schema").isString()
        || !document.path("$schema").stringValue().equals(DIALECT)) {
      findings.add(new Finding(path, 0, "`$schema` must be " + DIALECT));
    }
    checkReferences(document, "", new ReferenceContext(document, path, findings));
    // A keyword with a value the dialect does not allow is no schema: the validator reads
    // `"required": "key"` as requiring nothing and `"minItems": -1` as no limit.
    var config = SchemaRegistryConfig.builder().locale(Locale.ROOT).build();
    Schema meta =
        SchemaRegistry.withDialect(Dialects.getDraft202012(), b -> b.schemaRegistryConfig(config))
            .getSchema(SchemaLocation.of(DIALECT));
    meta.validate(document)
        .forEach(
            e -> findings.add(new Finding(path, 0, "is not a JSON Schema 2020-12 document: " + e)));
    // The validator cannot load a document of another dialect, with a dangling reference or with
    // a keyword it cannot read.
    if (findings.size() != before) {
      return new SchemaReading(Optional.empty(), List.copyOf(findings));
    }
    // A keyword the dialect does not know validates nothing, so each one is reported: a misspelled
    // `minimum` would otherwise pass every fixture.
    var unknown = new TreeSet<String>();
    Dialect dialect =
        Dialect.builder(Dialects.getDraft202012())
            .unknownKeywordFactory((keyword, context) -> {
              unknown.add(keyword);
              return new NonValidationKeyword(keyword);
            })
            .build();
    String text = new String(bytes, StandardCharsets.UTF_8);
    SchemaRegistry registry =
        SchemaRegistry.withDialect(
            dialect, b -> b.schemas(Map.of(BASE + name, text)).schemaRegistryConfig(config));
    Schema schema = registry.getSchema(SchemaLocation.of(BASE + name));
    schema.initializeValidators();
    for (String keyword : unknown) {
      findings.add(
          new Finding(
              path, 0, "uses `" + keyword + "`, which is not a JSON Schema 2020-12 keyword"));
    }
    return new SchemaReading(Optional.of(new Loaded(document, schema)), List.copyOf(findings));
  }

  // Every `$ref` must name a schema under `$defs`.
  private static void checkReferences(JsonNode node, String pointer, ReferenceContext context) {
    if (node.isObject()) {
      for (Map.Entry<String, JsonNode> member : node.properties()) {
        String at = pointer + "/" + member.getKey();
        if (member.getKey().equals("$ref") && member.getValue().isString()) {
          String ref = member.getValue().stringValue();
          if (!ref.startsWith(DEFS)
              || context
                  .document()
                  .path("$defs")
                  .path(ref.substring(DEFS.length()))
                  .isMissingNode()) {
            context
                .findings()
                .add(
                    new Finding(
                        context.path(),
                        0,
                        "the reference `" + ref + "` at " + at + " is not a schema under `$defs`"));
          }
        } else {
          checkReferences(member.getValue(), at, context);
        }
      }
    } else if (node.isArray()) {
      for (int i = 0; i < node.size(); i++) {
        checkReferences(node.get(i), pointer + "/" + i, context);
      }
    }
  }

  /// A schema with its descriptions and titles left out and the protocol's references written as
  /// references to `$defs`, so that a contract schema and the sync protocol compare by what they
  /// accept.
  static JsonNode shape(JsonNode node) {
    if (node.isObject()) {
      ObjectNode copy = JSON.createObjectNode();
      for (Map.Entry<String, JsonNode> member : node.properties()) {
        String key = member.getKey();
        JsonNode value = member.getValue();
        if ((key.equals("description") || key.equals("title")) && value.isString()) {
          continue;
        }
        if (key.equals("$ref") && value.isString() && value.stringValue().startsWith(COMPONENTS)) {
          copy.put(key, DEFS + value.stringValue().substring(COMPONENTS.length()));
        } else {
          copy.set(key, shape(value));
        }
      }
      return copy;
    }
    if (node.isArray()) {
      ArrayNode copy = JSON.createArrayNode();
      for (JsonNode element : node) {
        copy.add(shape(element));
      }
      return copy;
    }
    return node;
  }
}
