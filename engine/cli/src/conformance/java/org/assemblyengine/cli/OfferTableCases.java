package org.assemblyengine.cli;

import static org.assemblyengine.cli.AcceptanceMatrix.JOB;
import static org.assemblyengine.cli.AcceptanceMatrix.JSON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.assemblyengine.cli.AcceptanceMatrix.Fault;
import org.assemblyengine.cli.AcceptanceMatrix.History;
import org.assemblyengine.cli.AcceptanceMatrix.Moves;
import org.assemblyengine.cli.AcceptanceMatrix.Scenario;
import org.assemblyengine.cli.AcceptanceMatrix.Shape;
import org.junit.jupiter.api.DynamicTest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// Drives schema, model and locked disk acceptance from each member of the published offer table.
record OfferTableCases(Path temporary, List<DynamicTest> tests) {
  private static final Path OFFER_FIELDS =
      Path.of("src", "conformance", "resources", "solve-offer-fields.txt");
  private static final Scenario BASE =
      new Scenario(Shape.EMPTY, Moves.READ_ONLY, History.FRESH, Fault.VALID, Fault.VALID, "");
  private static final Map<String, String> TYPES =
      new java.util.TreeMap<>(
          Map.of(
              "boolean",
              "false",
              "integer",
              "7",
              "fraction",
              "1.5",
              "string",
              "\"value\"",
              "array",
              "[]",
              "object",
              "{}",
              "null",
              "null"));
  private static final Map<String, String> LOCATIONS =
      new java.util.TreeMap<>(
          Map.of(
              "result",
              "",
              "edit",
              "/edit",
              "solved",
              "/edit/documentChanges/0",
              "store",
              "/edit/documentChanges/1",
              "move",
              "/edit/documentChanges/1/files/0"));

  /// Matches the table to a complete standalone example, which includes every transport member.
  void generate() {
    try {
      var example =
          (ObjectNode)
              JSON.readTree(Files.readString(PrivateStoreScenario.GOLDEN.resolve("wire.json")))
                  .get("result");
      var rows = Files.readAllLines(OFFER_FIELDS);
      var covered = new HashSet<String>();
      for (String line : rows) {
        if (!line.matches("^\\| (result|edit|solved|store|move) \\| `.*")) continue;
        String[] cells = line.split(" \\| ", -1);
        String scope = cells[0].substring(2);
        String key = cells[1].replace("`", "");
        assertTrue(covered.add(scope + "." + key));
        var field = new Field(scope, key, cells[2], cells[3]);
        if (cells[4].startsWith("Transport schema only")) metadata(example, field);
        else {
          types(example, field);
          bounds(example, field);
        }
      }
      checkCoverage(example, covered);
    } catch (IOException failed) {
      throw new UncheckedIOException(failed);
    }
  }

  /// Locations describe containment only. The table supplies the required fields and allowed types.
  private record Field(String scope, String key, String type, String grammar) {
    ObjectNode parent(ObjectNode result) {
      return (ObjectNode) result.at(LOCATIONS.get(scope));
    }

    JsonNode value(ObjectNode result) {
      return parent(result).get(key);
    }

    /// Reads a numeric bound from the grammar row, independently of either implementation.
    int bound(int index) {
      return java.util.regex.Pattern.compile("-?[0-9]+")
          .matcher(grammar)
          .results()
          .skip(index)
          .mapToInt(m -> Integer.parseInt(m.group()))
          .findFirst()
          .orElseThrow();
    }

    String label() {
      return scope + "." + key;
    }
  }

  private void checkCoverage(ObjectNode example, Set<String> covered) {
    for (var scope : LOCATIONS.keySet()) {
      var keys = example.at(LOCATIONS.get(scope)).propertyNames();
      for (String key : keys) assertTrue(covered.remove(scope + "." + key), scope + "." + key);
      add(
          example,
          scope + " extra member",
          false,
          false,
          r -> ((ObjectNode) r.at(LOCATIONS.get(scope))).put("extra", true));
    }
    assertTrue(covered.isEmpty(), covered.toString());
  }

  private void types(ObjectNode example, Field f) {
    add(example, f.label() + " absent", false, false, r -> f.parent(r).remove(f.key));
    for (var t : TYPES.entrySet()) {
      if (f.type.startsWith(t.getKey()) && !t.getKey().equals("null")) continue;
      boolean nullable = t.getKey().equals("null") && f.type.endsWith("or null");
      add(
          example,
          f.label() + " " + t.getKey(),
          nullable,
          nullable,
          r -> f.parent(r).set(f.key, JSON.readTree(t.getValue())));
    }
  }

  /// Attach grammar probes to every member with that grammar, never just to one representative URI
  /// or guard.
  private void bounds(ObjectNode example, Field f) {
    if (f.grammar.startsWith("File URI")) {
      uris(example, f);
      return;
    }
    if (f.grammar.startsWith("Fingerprint") || f.grammar.startsWith("Job:")) {
      digests(example, f);
      return;
    }
    switch (f.grammar.substring(0, f.grammar.indexOf(' '))) {
      case "Version:" -> versions(example, f);
      case "Store" -> storePaths(example, f);
      case "Directory:" -> storeDirectories(example, f);
      case "Literal" -> {
        string(example, f, f.grammar.split("`", -1)[1], true, true);
        string(example, f, "unknown", false, false);
      }
      case "Moves:" -> moves(example, f);
      case "Operations:" -> operations(example, f);
      case "Edit" -> {
        /* Its object members have their own rows. */
      }
      default -> throw new AssertionError(f.label());
    }
  }

  private void digests(ObjectNode example, Field f) {
    String prefix = f.grammar.startsWith("Job:") ? "" : "sha256:";
    for (String d :
        List.of(
            "a".repeat(63), "a".repeat(65), "A".repeat(64), "g".repeat(64), "a".repeat(64) + "\n"))
      string(example, f, prefix + d, false, false);
    string(example, f, "wrong:" + "0".repeat(64), false, false);
    string(example, f, prefix + "0".repeat(64), true, true);
  }

  private void versions(ObjectNode example, Field f) {
    long min = f.bound(0), max = f.bound(1);
    for (long n : List.of(min - 1, min, 0L, max, max + 1)) {
      boolean valid = n >= min && n <= max;
      add(example, "version " + n, valid, valid, r -> f.parent(r).put(f.key, n));
    }
    add(
        example,
        "version fractional syntax with integer value",
        true,
        false,
        r -> f.parent(r).put(f.key, 1.0));
  }

  private void storePaths(ObjectNode example, Field f) {
    int limit = f.bound(1);
    for (String p :
        List.of(
            "",
            ".",
            "..",
            "A",
            "0a",
            "a-b",
            "a.",
            "a.b.c",
            "Owner/a",
            "x.y/a",
            "/a",
            "a/",
            "a//b",
            "a/b/c",
            "a\\b",
            "a/" + "b".repeat(limit + 1),
            "b".repeat(limit + 1),
            "a\n")) string(example, f, p, false, false);
    for (String p : List.of("a", "a.0_", "a/" + "b".repeat(limit), "a".repeat(limit)))
      string(example, f, p, true, true);
  }

  private void storeDirectories(ObjectNode example, Field f) {
    for (String p :
        List.of(
            "",
            "Data/stores/a",
            "data/stores/",
            "data/stores/.a",
            "data/stores/A",
            "data/stores/a..b",
            "data/stores/a/",
            "data/stores/a.0",
            "data/stores/a-b",
            "data/stores/a\n")) string(example, f, p, false, false);
    for (String p : List.of("data/stores/a", "data/stores/a.b_0"))
      string(example, f, p, true, true);
  }

  /// Tests transport-only fields against the schema without giving them an offer identity.
  private void metadata(ObjectNode example, Field field) {
    if (field.key.equals("refused")) {
      add(
          example,
          "wrong transport envelope",
          false,
          false,
          r -> {
            if (r.has("refused")) r.remove("refused");
            else r.putNull("refused");
          });
    } else types(example, field);
    for (var transport : OfferEnvelope.Transport.values()) {
      switch (field.key) {
        case "outcome" -> {
          for (String outcome : List.of("stopped", "failed", "cancelled")) {
            if (outcome.equals("cancelled") && transport == OfferEnvelope.Transport.STANDALONE)
              continue;
            metadataCase(
                example,
                transport,
                "result.outcome " + outcome,
                "unsupported",
                r -> r.put("outcome", outcome).putNull("edit"));
          }
        }
        case "files" -> {
          metadataCase(
              example, transport, "result.files empty", "retired", r -> r.putArray("files"));
          metadataCase(
              example,
              transport,
              "result.files unrelated artifacts",
              "retired",
              r -> r.putArray("files").add(JOB + "/other").add(JOB + "/unused"));
        }
        case "report" -> {
          metadataCase(
              example,
              transport,
              "result.report fractional stop coordinate",
              "retired",
              r ->
                  r.set(
                      "report",
                      JSON.readTree(
                          """
                          {"summary":"","stops":[{"reason":"r","box":{"min":[1.0,2,3],"max":[4,5,6]}}]}
                          """)));
          metadataCase(
              example,
              transport,
              "result.report lone surrogate",
              "retired",
              r -> r.withObject("report").set("summary", JSON.readTree("\"x\\uD800\"")));
        }
        case "refused" -> refused(example, transport);
        default -> throw new AssertionError(field.label());
      }
    }
  }

  /// Refusal metadata has different shapes in the two transports, with or without an offered edit.
  private void refused(ObjectNode example, OfferEnvelope.Transport transport) {
    metadataCase(
        example,
        transport,
        "result.refused transport shape",
        "retired",
        r -> {
          if (transport == OfferEnvelope.Transport.SERVE) r.remove("refused");
          else r.putNull("refused");
        });
    for (String reason : List.of("content_modified", "store_modified")) {
      metadataCase(
          example,
          transport,
          "result.refused " + reason,
          "unsupported",
          r -> {
            r.putNull("edit");
            if (transport == OfferEnvelope.Transport.SERVE)
              r.putObject("refused").put("reason", reason);
            else r.put("refused", reason);
          });
    }
  }

  /// Retires the unmodified offer on the other transport before replaying the variant.
  private void metadataCase(
      ObjectNode example,
      OfferEnvelope.Transport transport,
      String name,
      String outcome,
      Consumer<ObjectNode> mutate) {
    tests.add(
        dynamicTest(
            "offer table: " + transport + " " + name,
            () -> {
              boolean standalone = transport == OfferEnvelope.Transport.STANDALONE;
              var result = forTransport(example, transport);
              mutate.accept(result);

              var other =
                  standalone ? OfferEnvelope.Transport.SERVE : OfferEnvelope.Transport.STANDALONE;
              var row = BASE.row().put("standalone", standalone).put("expectedOutcome", outcome);
              row.putObject("retiredOffer")
                  .put("standalone", !standalone)
                  .set("wireOffer", forTransport(example, other));
              compare(transport, result, true, row);
            }));
  }

  private static ObjectNode forTransport(ObjectNode example, OfferEnvelope.Transport transport) {
    var result = example.deepCopy();
    if (transport == OfferEnvelope.Transport.SERVE) result.remove("refused");
    else result.putNull("refused");
    return result;
  }

  private void operations(ObjectNode example, Field f) {
    for (String wire :
        List.of("[]", "[null]", "[1]", "[false]", "[1.5]", "[\"x\"]", "[[]]", "[{}]"))
      add(
          example,
          "operations " + wire,
          false,
          false,
          r -> f.parent(r).set(f.key, JSON.readTree(wire)));
    for (String wire : TYPES.values())
      add(
          example,
          "second operation " + wire,
          false,
          false,
          r -> ((ArrayNode) f.value(r)).set(1, JSON.readTree(wire)));
    add(example, "store first", false, false, r -> ((ArrayNode) f.value(r)).remove(0));
    add(example, "solved only", true, true, r -> ((ArrayNode) f.value(r)).remove(1));
    // The schema takes both, since an offer of several members holds several solved files and no
    // schema states their order. The client has to refuse them.
    add(
        example,
        "third operation",
        true,
        false,
        r -> ((ArrayNode) f.value(r)).add(f.value(r).get(0).deepCopy()));
    add(
        example,
        "second solved",
        true,
        false,
        r -> ((ArrayNode) f.value(r)).set(1, f.value(r).get(0).deepCopy()));
  }

  private void moves(ObjectNode example, Field f) {
    for (String wire : List.of("[null]", "[1]", "[false]", "[1.5]", "[\"x\"]", "[[]]", "[{}]"))
      add(example, "moves " + wire, false, false, r -> f.parent(r).set(f.key, JSON.readTree(wire)));
    add(
        example,
        "identical move",
        false,
        false,
        r -> ((ArrayNode) f.value(r)).add(f.value(r).get(0).deepCopy()));
    add(
        example,
        "descending moves",
        true,
        false,
        r -> {
          var a = (ArrayNode) f.value(r);
          a.add(a.remove(0));
        });
    int limit = f.bound(0);
    for (int count : List.of(0, 1, limit, limit + 1))
      add(
          example,
          "moves " + count,
          count <= limit,
          count <= limit,
          r -> {
            var original = (ObjectNode) f.value(r).get(0);
            var a = f.parent(r).putArray(f.key);
            for (int i = 0; i < count; i++)
              a.add(original.deepCopy().put("path", "a" + (1000 + i)));
          });
  }

  private void uris(ObjectNode example, Field f) {
    String path = f.value(example).asString().substring("file://".length());
    for (String head : List.of("file:", "file://", "file://localhost", "FILE://LocALhoST"))
      string(example, f, head + path, true, true);
    for (String head :
        List.of(
            "file://remote",
            "file://localhost:80",
            "file://user@localhost",
            "file://127.0.0.1",
            "file://localhoſt",
            "file://%6cocalhost",
            "https:")) string(example, f, head + path, false, false);
    for (String tail :
        List.of("/", "?", "?x", "#", "#x", "%", "%0", "%q0", "%00", "%2f", "%2F", " ", "\\", "é"))
      string(example, f, "file:" + path + tail, false, false);
    for (String bad : List.of("file:relative", "/site/a", "file://localhost", "file:/"))
      string(example, f, bad, false, false);
    for (String bad : List.of("%ff", "%c0%80", "%e2%82", "%ed%a0%80", "%f4%90%80%80"))
      string(example, f, "file:" + path + bad, true, false);
    for (String prefix : List.of("%5c", "%5C", "%25", "%252f", "%c3%a9", "%F0%9F%99%82"))
      string(example, f, "file:" + path.replace("/site/", "/site/" + prefix + "/"), true, true);
    string(example, f, "file:" + path.replace("/site/", "/outside/"), true, false);
    string(example, f, "file:" + path.replace("/site/", "/site/%2e/"), true, true);
    if (f.grammar.contains("decoded suffix")) {
      string(example, f, "file:/site/wrong", true, false);
      if (f.key.equals("oldUri")) {
        String jobs = "file:/site/.ae/jobs/";
        for (String job : List.of("0".repeat(63), "0".repeat(65), "A".repeat(64), "g".repeat(64)))
          string(example, f, jobs + job + "/solution", true, false);
        string(example, f, jobs + "b".repeat(64) + "/solutionX", true, false);
        string(example, f, jobs + "b".repeat(64) + "/%73olution", true, true);
      } else {
        String solved = "file:/site/data/solved/";
        for (String name : List.of("a", ".b", "a.", "a..b", "a.b.c", "A.b", "a.B", "1a.b", "a.1b"))
          string(example, f, solved + name, true, false);
        string(example, f, solved + "a_0%2Eb_9", true, true);
      }
    }
  }

  private void string(ObjectNode example, Field f, String s, boolean schema, boolean canonical) {
    add(
        example,
        f.label() + " = " + s.replace("\n", "<LF>"),
        schema,
        canonical,
        r -> f.parent(r).put(f.key, s));
  }

  /// Retirement isolates decode from all later checks while the disk comparison still verifies zero
  /// writes.
  private void add(
      ObjectNode example,
      String name,
      boolean schema,
      boolean canonical,
      Consumer<ObjectNode> mutate) {
    for (var transport : OfferEnvelope.Transport.values())
      tests.add(
          dynamicTest(
              "offer table: " + transport + " " + name,
              () -> {
                var result = forTransport(example, transport);
                boolean standalone = transport == OfferEnvelope.Transport.STANDALONE;
                mutate.accept(result);
                boolean versionAllowed =
                    !standalone || !result.at("/edit/documentChanges/0/version").isNumber();
                var row =
                    BASE.row()
                        .put("retired", true)
                        .put("standalone", standalone)
                        .put(
                            "expectedOutcome",
                            canonical && versionAllowed ? "retired" : "unsupported");
                compare(transport, result, schema && versionAllowed, row);
              }));
  }

  private void compare(
      OfferEnvelope.Transport transport, ObjectNode result, boolean schema, ObjectNode row)
      throws IOException {
    assertEquals(schema, transport.accepts(result), "published result schema");
    row.set("wireOffer", result);
    AcceptanceDiskReplay.compare(temporary, BASE, row);
  }
}
