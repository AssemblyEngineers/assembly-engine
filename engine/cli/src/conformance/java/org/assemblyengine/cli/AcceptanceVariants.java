package org.assemblyengine.cli;

import static org.assemblyengine.cli.AcceptanceMatrix.DATA;
import static org.assemblyengine.cli.AcceptanceMatrix.DESIGN;
import static org.assemblyengine.cli.AcceptanceMatrix.JOB;
import static org.assemblyengine.cli.AcceptanceMatrix.JSON;
import static org.assemblyengine.cli.AcceptanceMatrix.SOLUTION;
import static org.assemblyengine.cli.AcceptanceMatrix.STORE;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import org.assemblyengine.cli.AcceptanceMatrix.Fault;
import org.assemblyengine.cli.AcceptanceMatrix.History;
import org.assemblyengine.cli.AcceptanceMatrix.Moves;
import org.assemblyengine.cli.AcceptanceMatrix.Scenario;
import org.assemblyengine.cli.AcceptanceMatrix.Shape;
import org.junit.jupiter.api.DynamicTest;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// Generates single changes to a captured closed-document offer and pins the contract outcome.
record AcceptanceVariants(Path temporary, List<DynamicTest> tests) {
  private static final Scenario BASE =
      new Scenario(Shape.MIXED, Moves.BOTH, History.FRESH, Fault.VALID, Fault.VALID, "");

  /// Visits each endpoint separately: changing every URI at once would hide a missed binding.
  void generate() {
    var paths = new LinkedHashSet<String>();
    for (var endpoint : endpoints()) {
      spellings(endpoint);
      String[] parts = endpoint.path().split("/");
      for (int i = 0; i < parts.length; i++) {
        paths.add(String.join("/", java.util.Arrays.copyOf(parts, i + 1)));
        var varied = parts.clone();
        varied[i] = varied[i].toUpperCase(Locale.ROOT);
        add(
            "case " + endpoint + " " + i,
            endpoint.key().startsWith("solved") ? "unsupported" : "invalid_source",
            row -> endpoint.set(row, "file:/site/" + String.join("/", varied)));
      }
    }
    for (String path : paths) add("link " + path, "invalid_source", row -> row.put("linkAt", path));
    for (String path : List.of("data", "data/solved", "data/stores"))
      add("listed case " + path, "invalid_source", row -> row.put("renameAt", path));
    malformedMoves();
    distinctOffers();
    new OfferTableCases(temporary, tests).generate();
  }

  /// Each valid spelling must commit live and must match a separately captured retirement record.
  private void spellings(Endpoint endpoint) {
    String path = endpoint.path();
    int leaf = path.lastIndexOf('/') + 1;
    String escaped =
        path.substring(0, leaf)
            + "%"
            + Integer.toHexString(path.charAt(leaf))
            + path.substring(leaf + 1);
    for (String uri :
        List.of(
            "file:/site/" + escaped,
            "file:/site/./" + path,
            "FILE:/site/" + path,
            "file://localhost/site/" + path,
            "file://LoCaLhOsT/site/" + path,
            "file:///site/" + path)) {
      add(endpoint + " live " + uri, "accepted", row -> endpoint.set(row, uri));
      add(
          endpoint + " retired " + uri,
          "retired",
          row -> {
            endpoint.set(retireCapture(row), "file:/site/" + path);
            endpoint.set(row, uri);
          });
    }
    String within = "file:/site/data/%2e%2e/" + path;
    add(endpoint + " in-site traversal", "invalid_source", row -> endpoint.set(row, within));
    add(
        endpoint + " retired traversal",
        "retired",
        row -> {
          retireCapture(row);
          endpoint.set(row, within);
        });
    add(endpoint + " outside", "unsupported", row -> endpoint.set(row, "file:/site/../outside"));
    add(endpoint + " missing", "unsupported", row -> endpoint.set(row, null));
    add(endpoint + " malformed", "unsupported", row -> endpoint.set(row, "file:/site/%"));
  }

  private void malformedMoves() {
    for (String malformed : List.of("null", "{}", "[null]", "[{}]", "[27]"))
      add(
          "malformed files " + malformed,
          "unsupported",
          row -> row.set("wireMoves", JSON.readTree(malformed)));
    add("missing files", "unsupported", row -> row.put("omitMoves", true));
    var complete =
        JSON.createObjectNode()
            .put("path", "flat")
            .put("oldUri", "file:///site/flat")
            .put("newUri", "file:///site/new")
            .put("fingerprint", "sha256:" + "a".repeat(64));
    for (String field : complete.propertyNames()) {
      var missing = complete.deepCopy();
      missing.remove(field);
      add("missing move " + field, "unsupported", row -> row.putArray("wireMoves").add(missing));
      var wrongType = complete.deepCopy().put(field, 17);
      add(
          "non-string move " + field,
          "unsupported",
          row -> row.putArray("wireMoves").add(wrongType));
    }
    add(
        "invalid move fingerprint",
        "unsupported",
        row -> row.putArray("wireMoves").add(complete.deepCopy().put("fingerprint", "short")));
    add(
        "duplicate move",
        "unsupported",
        row -> ((ArrayNode) row.get("companions")).add(row.path("companions").path(1).deepCopy()));
    add(
        "aliased destination",
        "invalid_source",
        row ->
            ((ObjectNode) row.path("companions").path(1))
                .put("destination", "file:/site/" + STORE + "%66lat"));
    add(
        "foreign owner",
        "invalid_source",
        row -> ((ObjectNode) row.path("companions").path(1)).put("path", "other/item"));
    add(
        "descending moves",
        "unsupported",
        row -> {
          var list = (ArrayNode) row.get("companions");
          list.add(list.remove(0));
        });
  }

  /// A different guard, job, ordered move set or staged fingerprint must not retire a live offer.
  private void distinctOffers() {
    add("retired across transports", "retired", row -> retireCapture(row).put("standalone", true));
    add(
        "standalone offer retired on serve",
        "retired",
        row -> {
          retireCapture(row);
          row.put("standalone", true);
        });
    add(
        "retired previous bytes differ",
        "accepted",
        row -> retireCapture(row).put("previous", "different"));
    add(
        "retired version differs",
        "accepted",
        row -> ((ObjectNode) retireCapture(row).get("openBuffer")).put("offeredVersion", 12));
    add(
        "retired job differs",
        "accepted",
        row -> retireCapture(row).put("offerJob", "b".repeat(64)));
    add(
        "retired moves differ",
        "accepted",
        row -> ((ArrayNode) retireCapture(row).get("companions")).remove(0));
    add(
        "retired staged bytes differ",
        "accepted",
        row ->
            ((ObjectNode) retireCapture(row).path("companions").path(0)).put("bytes", "different"));
  }

  private static ObjectNode retireCapture(ObjectNode row) {
    var capture = row.deepCopy();
    row.set("retiredOffer", capture);
    return capture;
  }

  private void add(String name, String expected, Consumer<ObjectNode> vary) {
    tests.add(
        dynamicTest(
            name,
            () -> {
              var row = BASE.row().put("previous", "original");
              Fault.CLOSED_BUFFER.apply(row);
              vary.accept(row);
              AcceptanceDiskReplay.compare(temporary, BASE, row.put("expectedOutcome", expected));
            }));
  }

  /// Identifies a fixture endpoint independently of its proposed URI.
  private record Endpoint(int move, String key, String path) {
    void set(ObjectNode row, String uri) {
      var object = move < 0 ? row : (ObjectNode) row.path("companions").path(move);
      object.put(key, uri);
    }
  }

  private static List<Endpoint> endpoints() {
    return List.of(
        new Endpoint(-1, "designUri", DESIGN),
        new Endpoint(-1, "solvedSource", SOLUTION),
        new Endpoint(-1, "solvedDestination", DATA),
        new Endpoint(0, "source", JOB + "/store/flat"),
        new Endpoint(0, "destination", STORE + "flat"),
        new Endpoint(1, "source", JOB + "/store/rail/item"),
        new Endpoint(1, "destination", STORE + "rail/item"));
  }
}
