package org.assemblyengine.cli;

import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DynamicTest;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// Builds independent acceptance inputs, not expected outcomes, for the in-memory and disk clients.
final class AcceptanceMatrix {
  static final ObjectMapper JSON = new ObjectMapper();
  static final String STORE = PrivateStoreSite.STORE + "/";
  static final String DESIGN = "track.ae";
  static final String DATA = "data/solved/rail.answer";
  static final String JOB = ".ae/jobs/" + "a".repeat(64);
  static final String SOLUTION = JOB + "/solution";
  static final String JOURNAL = ".ae/solver-store-accept.pending";

  private AcceptanceMatrix() {}

  /// Includes absence at each store boundary and both file/directory name collisions.
  enum Shape {
    NO_DATA,
    NO_STORES,
    NO_COMPONENT,
    EMPTY,
    FLAT,
    EMPTY_OWNER,
    OWNED,
    MIXED,
    FILE_AT_OWNER,
    OWNER_AT_FLAT;

    /// Builds the complete store as it existed when the solver captured its precondition.
    ObjectNode initial() {
      var files = JSON.createObjectNode().put(DESIGN, "old design");
      if (this == NO_DATA) return files;
      files.put("data/", "directory");
      if (this == NO_STORES) return files;
      files.put("data/stores/", "directory");
      if (this == NO_COMPONENT) return files;
      files.put(STORE, "directory");

      if (this == FLAT || this == MIXED) files.put(STORE + "flat", "old flat");
      if (this == EMPTY_OWNER || this == OWNED || this == MIXED)
        files.put(STORE + "rail/", "directory");
      if (this == OWNED || this == MIXED) files.put(STORE + "rail/item", "old owned");

      if (this == MIXED) {
        files.put(STORE + "other/", "directory");
        files.put(STORE + "other/item", "untouched");
      }
      if (this == FILE_AT_OWNER) files.put(STORE + "rail", "flat owner name");
      if (this == OWNER_AT_FLAT) files.put(STORE + "flat/", "directory");
      return files;
    }
  }

  /// A solved-file-only offer, a store guard alone, or a guard with flat or owned writes.
  enum Moves {
    NO_STORE,
    READ_ONLY,
    FLAT,
    OWNED,
    BOTH;

    /// Creates the matched operations and a current, open document before any fault.
    ObjectNode offer() {
      var row = JSON.createObjectNode().put("noStore", this == NO_STORE);
      var moves = row.putArray("companions");
      if (this == FLAT || this == BOTH)
        moves.addObject().put("path", "flat").put("bytes", "new flat");
      if (this == OWNED || this == BOTH)
        moves.addObject().put("path", "rail/item").put("bytes", "new owned");
      row.putObject("openBuffer")
          .put("version", 7)
          .put("offeredVersion", 7)
          .put("text", "old design");
      row.putArray("steps");
      return row;
    }
  }

  /// A prior client's effect on the site, without recapturing the proposal.
  enum History {
    FRESH,
    ACCEPT,
    ROLLBACK,
    UNDO
  }

  /// Each input is varied on its own; absence means no record for optional host inputs.
  enum Fault {
    VALID,
    READABLE_VERSION_ONE_MANIFEST,
    MISSING_MANIFEST,
    CHANGED_JOURNAL,
    UNREADABLE_JOURNAL,
    ABSENT_OFFER,
    CHANGED_OFFER,
    UNREADABLE_OFFER,
    ABSENT_RETIREMENT,
    RETIRED,
    UNREADABLE_RETIREMENT,
    EQUIVALENT_URI,
    ABSENT_URI,
    CHANGED_URI,
    MALFORMED_URI,
    UNLISTABLE_JOB,
    CLOSED_VERSION,
    CHANGED_VERSION,
    UNREADABLE_VERSION,
    ABSENT_DESIGN,
    CHANGED_DESIGN,
    UNREADABLE_DESIGN,
    CLOSED_BUFFER,
    CHANGED_BUFFER,
    UNREADABLE_BUFFER,
    PRIOR_DESTINATION,
    ABSENT_DESTINATION,
    CHANGED_DESTINATION,
    UNREADABLE_DESTINATION,
    REMOVED_STORE_FILE,
    SAME_DESTINATION,
    CHANGED_STORE,
    UNREADABLE_STORE,
    ABSENT_GUARD,
    CHANGED_GUARD,
    UNREADABLE_GUARD,
    ABSENT_SOLUTION,
    CHANGED_SOLUTION,
    UNREADABLE_SOLUTION,
    CREATE_COMPONENT,
    REMOVE_COMPONENT,
    ADD_OWNER,
    ABSENT_COMPANION,
    CHANGED_COMPANION,
    UNREADABLE_COMPANION;

    /// Changes one model input without predicting whether an earlier check will mask it.
    void apply(ObjectNode row) {
      var steps = (ArrayNode) row.get("steps");
      var open = (ObjectNode) row.get("openBuffer");
      var move = (ObjectNode) row.path("companions").get(0);
      switch (this) {
        case VALID -> {
          /* The baseline has matching inputs. */
        }
        case READABLE_VERSION_ONE_MANIFEST,
            MISSING_MANIFEST,
            CHANGED_JOURNAL,
            UNREADABLE_JOURNAL -> {
          var journal =
              row.putObject("pending")
                  .put("readable", this != UNREADABLE_JOURNAL)
                  .putObject("files");
          if (this == MISSING_MANIFEST) journal.put("backup", "saved");
          else journal.put("manifest", this == CHANGED_JOURNAL ? "2" : "1");
        }

        case ABSENT_OFFER -> row.put("absentOffer", true);
        case CHANGED_OFFER -> row.put("unsupported", true);
        case UNREADABLE_OFFER -> row.put("unavailable", "operations");
        case ABSENT_RETIREMENT -> row.put("noRetirementRecord", true);
        case RETIRED -> row.put("retired", true);
        case UNREADABLE_RETIREMENT -> row.put("unavailable", "retirement");

        case CREATE_COMPONENT -> row.put("listedDirectory", PrivateStoreSite.STORE);
        case REMOVE_COMPONENT -> steps.add("remove-empty-component");
        case ADD_OWNER -> row.put("listedDirectory", STORE + "additional");
        case EQUIVALENT_URI -> {
          row.put("designUri", "file:/site/%74rack.ae");
          row.put("solvedSource", "file:/site/" + JOB + "/%73olution");
          row.put("solvedDestination", "file:/site/" + DATA);
          for (var value : row.path("companions")) {
            var companion = (ObjectNode) value;
            String path = companion.path("path").asString();
            companion.put("source", "file:/site/" + JOB + "/store/" + path);
            companion.put("destination", "file:/site/" + STORE + path);
          }
        }
        case ABSENT_URI -> row.putNull("designUri");
        case CHANGED_URI -> row.put("designUri", "file:///site/wrong.ae");
        case MALFORMED_URI -> row.put("designUri", "file:///site/%");
        case UNLISTABLE_JOB -> row.put("unlistable", JOB);

        case CLOSED_VERSION -> open.putNull("version");
        case CHANGED_VERSION -> open.put("version", 8);
        case UNREADABLE_VERSION -> row.put("unavailable", "version");
        case ABSENT_DESIGN -> steps.add("remove-design");
        case CHANGED_DESIGN -> steps.add("modify-design");
        case UNREADABLE_DESIGN -> row.put("unreadable", DESIGN);

        case CLOSED_BUFFER -> {
          open.putNull("version");
          open.putNull("offeredVersion");
          open.remove("text");
        }
        case CHANGED_BUFFER -> open.put("text", "external");
        case UNREADABLE_BUFFER -> open.put("readable", false);

        case PRIOR_DESTINATION -> row.put("previous", "original");
        case SAME_DESTINATION -> row.put("previous", "new solved");
        case ABSENT_DESTINATION -> {
          row.put("previous", "original");
          steps.add("remove-data");
        }
        case CHANGED_DESTINATION -> steps.add("modify-data");
        case UNREADABLE_DESTINATION -> row.put("previous", "original").put("unreadable", DATA);

        case CHANGED_STORE, REMOVED_STORE_FILE -> {
          row.put("modifiedPath", "flat");
          steps.add(this == CHANGED_STORE ? "modify-store" : "remove-store-file");
        }
        case UNREADABLE_STORE -> row.put("unreadable", STORE + "flat");
        case ABSENT_GUARD -> row.putNull("storeDesign");
        case CHANGED_GUARD -> row.put("storeDesign", "different");
        case UNREADABLE_GUARD -> row.put("unavailable", "guards");

        case ABSENT_SOLUTION -> row.putNull("solution");
        case CHANGED_SOLUTION -> row.put("solution", "different");
        case UNREADABLE_SOLUTION -> row.put("unreadable", SOLUTION);
        case ABSENT_COMPANION -> move.putNull("staged");
        case CHANGED_COMPANION -> move.put("staged", "different");
        case UNREADABLE_COMPANION ->
            row.put("unreadable", JOB + "/store/" + move.path("path").asString());
      }
    }

    boolean needsMove() {
      return this == ABSENT_COMPANION || this == CHANGED_COMPANION || this == UNREADABLE_COMPANION;
    }

    boolean changesComponentPresence() {
      return this == CREATE_COMPONENT || this == REMOVE_COMPONENT;
    }

    /// Denying or removing a flat file requires it to exist. A directory blocks an update there.
    boolean appliesTo(Shape shape) {
      if (this == REMOVED_STORE_FILE || this == UNREADABLE_STORE) {
        return shape == Shape.FLAT || shape == Shape.MIXED;
      }
      return this != CHANGED_STORE || shape != Shape.OWNER_AT_FLAT;
    }
  }

  /// A reproducible tuple; the same capture and perturbations feed both clients.
  record Scenario(
      Shape shape, Moves moves, History history, Fault first, Fault second, String denied) {
    /// Applies both perturbations before the final attempt.
    ObjectNode row() {
      var result = moves.offer();
      first.apply(result);
      second.apply(result);
      if (!denied.isEmpty()) {
        boolean directory = denied.endsWith("/");
        result.put(
            directory ? "unlistable" : "unreadable",
            directory ? denied.substring(0, denied.length() - 1) : denied);
      }
      ((ArrayNode) result.get("steps")).add("try-commit");
      return result;
    }
  }

  /// Exhausts meaningful inventory/binding pairs and guard precedence without crossing every fault
  /// with every other fault.
  static List<DynamicTest> tests(Path temporary) {
    var cases = new LinkedHashSet<Scenario>();
    addPermissionScenarios(cases);
    addComponentTransitions(cases);
    addFaultsAfterHistory(cases);
    addFaultsAcrossShapes(cases);
    addPrecedencePairs(cases);
    var tests = new ArrayList<DynamicTest>(cases.size());
    for (Scenario scenario : cases) {
      tests.add(
          dynamicTest(
              scenario.toString(), () -> AcceptanceDiskReplay.compare(temporary, scenario)));
    }
    new AcceptanceVariants(temporary, tests).generate();
    return tests;
  }

  private static void addPermissionScenarios(Set<Scenario> cases) {
    for (Shape shape : Shape.values()) {
      for (Moves moves : Moves.values()) {
        List<String> deniedPaths = deniedPaths(shape, moves);
        for (History prior : History.values()) {
          cases.add(new Scenario(shape, moves, prior, Fault.VALID, Fault.VALID, ""));
          for (String denied : deniedPaths) {
            cases.add(new Scenario(shape, moves, prior, Fault.VALID, Fault.VALID, denied));
          }
        }
      }
    }
  }

  /// A component can appear after capture or disappear if it was empty.
  private static void addComponentTransitions(Set<Scenario> cases) {
    for (Moves moves : Moves.values()) {
      cases.add(
          new Scenario(
              Shape.NO_COMPONENT, moves, History.FRESH, Fault.CREATE_COMPONENT, Fault.VALID, ""));
      cases.add(
          new Scenario(Shape.EMPTY, moves, History.FRESH, Fault.REMOVE_COMPONENT, Fault.VALID, ""));
    }
  }

  private static void addFaultsAfterHistory(Set<Scenario> cases) {
    for (Fault fault : Fault.values()) {
      if (fault.changesComponentPresence()) {
        continue;
      }
      for (Moves moves : Moves.values()) {
        if (fault.needsMove() && (moves == Moves.NO_STORE || moves == Moves.READ_ONLY)) {
          continue;
        }
        for (History prior : History.values()) {
          cases.add(new Scenario(Shape.MIXED, moves, prior, fault, Fault.VALID, ""));
        }
      }
    }
  }

  private static void addFaultsAcrossShapes(Set<Scenario> cases) {
    for (Shape shape : Shape.values()) {
      for (Fault fault : Fault.values()) {
        if (!fault.changesComponentPresence() && fault.appliesTo(shape)) {
          cases.add(new Scenario(shape, Moves.BOTH, History.FRESH, fault, Fault.VALID, ""));
        }
      }
    }
  }

  /// Only existing paths can lose permissions; missing paths are exercised by the shape and guard
  /// axes.
  private static List<String> deniedPaths(Shape shape, Moves moves) {
    var paths = new ArrayList<>(List.of("./", ".ae/", ".ae/jobs/", JOB + "/", SOLUTION));
    for (String path : shape.initial().propertyNames()) if (!path.equals(DESIGN)) paths.add(path);
    for (var move : moves.offer().path("companions")) {
      String name = move.path("path").asString();
      paths.add(JOB + "/store/");
      if (name.contains("/")) paths.add(JOB + "/store/rail/");
      paths.add(JOB + "/store/" + name);
    }
    return paths;
  }

  /// One independently failing input per check pins every earlier/later choice, not just adjacent
  /// ones.
  private static void addPrecedencePairs(Set<Scenario> cases) {
    var ordered =
        List.of(
            Fault.CHANGED_JOURNAL,
            Fault.CHANGED_OFFER,
            Fault.RETIRED,
            Fault.CHANGED_URI,
            Fault.CHANGED_VERSION,
            Fault.CHANGED_DESIGN,
            Fault.CHANGED_BUFFER,
            Fault.CHANGED_DESTINATION,
            Fault.CHANGED_STORE,
            Fault.CHANGED_GUARD,
            Fault.CHANGED_SOLUTION);
    for (int first = 0; first < ordered.size(); first++)
      for (var later : ordered.subList(first + 1, ordered.size())) {
        cases.add(
            new Scenario(Shape.MIXED, Moves.BOTH, History.FRESH, ordered.get(first), later, ""));
      }
  }
}
