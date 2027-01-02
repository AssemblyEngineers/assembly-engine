package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.cells.RecipeJson.array;
import static org.assemblyengine.engine.plan.cells.RecipeJson.string;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.ResourceLocation;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.ChunkRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Contribution;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.HistoryRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.PlanRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.compose.PlanCell.Role;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.space.Position;

/// Canonical claim companions. The caller supplies the enclosing identity and checked role
/// declarations. The receipt carries just the declarations required by its two sides.
final class ClaimFiles {
  private static final List<String> PLAN =
      List.of(
          "format", "features", "world", "assembly", "dimension", "comparisons", "rows", "states");
  private static final List<String> RECEIPT =
      List.of("format", "features", "world", "assembly", "dimension", "roles", "rows", "states");
  private static final List<String> CHUNK =
      List.of("format", "features", "world", "dimension", "rows");
  private static final List<String> CLASSES =
      Arrays.stream(SpatialClass.values()).map(SpatialClass::text).toList();

  private ClaimFiles() {}

  /// The world and dimension that all rows in a companion belong to.
  record Identity(String world, String dimension, List<String> features) {
    /// Match the whole feature list, including features unrelated to claims.
    Identity {
      world = new Name(world).text();
      if (!ResourceLocation.isValid(dimension))
        throw new IllegalArgumentException("Invalid dimension.");
      features = new WorldFormat(Optional.empty(), Map.of(), features).features();
      if (!features.contains(WorldFormat.SHARED_CLAIMS)) {
        throw new IllegalArgumentException("Expected shared_claims.");
      }
    }

    /// Start each file with the members shared by all three shapes.
    private Map<String, JsonValue> fields() {
      var fields = new LinkedHashMap<String, JsonValue>();
      fields.put("format", JsonInteger.of(2));
      fields.put("features", array(features, RecipeJson::string));
      fields.put("world", string(world));
      fields.put("dimension", string(dimension));
      return fields;
    }
  }

  /// Preserve every stage read alongside its proposed changes.
  static byte[] writePlan(
      Identity identity, String assembly, Map<String, Role> roles, List<PlanRow> rows) {
    var fields = identity.fields();
    fields.put("assembly", string(ElementScope.of(assembly).assembly()));
    return PackedPlanRows.write(fields, new ClaimJson(roles), checkPlan(assembly, rows));
  }

  /// Resolve design and built roles against the plan's declarations.
  static List<PlanRow> readPlan(
      Identity identity, String assembly, Map<String, Role> roles, byte[] bytes) {
    return readPlan(identity, assembly, new ClaimJson(roles), bytes);
  }

  /// Track the role references on both sides of the comparison for the enclosing directory.
  static List<PlanRow> readPlan(Identity identity, String assembly, ClaimJson json, byte[] bytes) {
    var packed = PackedPlanRows.read(bytes);
    var root = checkIdentity(identity, packed.fields(), PLAN);
    checkAssembly(root, assembly);
    return root.build(() -> checkPlan(assembly, packed.rows(root, json)));
  }

  /// Retain the role subset needed for reversal, including roles lost in this change.
  static byte[] writeReceipt(
      Identity identity, String assembly, Map<String, Role> roles, List<HistoryRow> rows) {
    var fields = identity.fields();
    fields.put("assembly", string(ElementScope.of(assembly).assembly()));
    var json = new ClaimJson(roles);
    PackedReceiptRows.write(fields, json, checkHistory(rows));
    var declarations = new LinkedHashMap<String, JsonValue>();
    json.usedRoles().forEach((name, role) -> declarations.put(name, declaration(role)));
    fields.put("roles", new JsonObject(declarations));
    return CanonicalJson.write(new JsonObject(fields));
  }

  /// Check each declaration against the supplied table and require exact coverage of the rows.
  static List<HistoryRow> readReceipt(
      Identity identity, String assembly, Map<String, Role> roles, byte[] bytes) {
    var receipt = readForRecovery(identity, assembly, roles, bytes);
    if (!roles.keySet().containsAll(receipt.roles().keySet())) {
      throw new IllegalArgumentException("Missing checked declaration for a receipt role.");
    }
    return receipt.rows();
  }

  /// The verified declarations needed to reconstruct a receipt's changes without its plan.
  record Receipt(Map<String, Role> roles, List<HistoryRow> rows) {
    Receipt {
      roles = Map.copyOf(roles);
      rows = List.copyOf(rows);
    }

    /// Exchange whole states. A partial undo retains only declarations cited by reversed rows.
    Receipt inverse(Set<Position> left) {
      var reversed =
          rows.stream().filter(row -> !left.contains(row.at())).map(HistoryRow::reversed).toList();
      if (left.isEmpty()) return new Receipt(roles, reversed);
      checkUnits(left);
      checkSupports(left);
      var json = new ClaimJson(roles);
      reversed.forEach(json::history);
      return new Receipt(json.usedRoles(), reversed);
    }

    /// The resulting state combines retained dependents with restored supports and vice versa. Even
    /// separate request units cannot be split when the mixed state loses a required input.
    private void checkSupports(Set<Position> left) {
      var changed = new LinkedHashMap<Position, HistoryRow>();
      for (var row : rows) changed.put(row.at(), row);
      for (var row : rows) {
        boolean retained = left.contains(row.at());
        var state = retained ? row.after() : row.before();
        if (state.isEmpty()) continue;
        for (var claim : state.orElseThrow().claims()) {
          if (!state.orElseThrow().visible(claim)) continue;
          for (var at : claim.supports()) {
            var support = changed.get(at);
            if (support == null || retained == left.contains(at)) continue;
            var transition = retained ? support.reversed() : support;
            if (!transition.supports(row.at(), claim))
              throw new IllegalArgumentException("Unproved support at " + at + " for " + row.at());
          }
        }
      }
    }

    /// An unchanged contender need not be reversed with the cells that displaced it.
    private void checkUnits(Set<Position> left) {
      var changed = new TreeSet<Position>();
      rows.forEach(row -> changed.add(row.at()));
      for (var row : rows) {
        var before = row.before().map(State::claims).orElse(List.of());
        var after = row.after().map(State::claims).orElse(List.of());
        for (var side : List.of(before, after)) {
          for (var claim : side) {
            if (before.contains(claim) && after.contains(claim)) continue;
            for (var member : claim.unit()) {
              if (changed.contains(member) && left.contains(member) != left.contains(row.at()))
                throw new IllegalArgumentException("Split group of cells at " + member);
            }
          }
        }
      }
    }
  }

  /// On recovery the index can predate a role's first use. The fingerprinted companion supplies new
  /// declarations, but any role already in the index must agree.
  static Receipt readForRecovery(
      Identity identity, String assembly, Map<String, Role> roles, byte[] bytes) {
    var root = read(identity, bytes, RECEIPT);
    checkAssembly(root, assembly);
    var declared = root.member("roles").resourceIdEntries();
    var local = new LinkedHashMap<String, Role>();
    declared.forEach((name, node) -> {
      var role = readDeclaration(name, node);
      if (roles.containsKey(name) && !role.equals(roles.get(name)))
        throw node.mismatch("differs from the checked declaration");
      local.put(name, role);
    });
    var json = new ClaimJson(local);
    var rows = root.build(() -> checkHistory(PackedReceiptRows.read(root, json::readPackedState)));
    if (!local.equals(json.usedRoles()))
      throw root.member("roles").mismatch("must contain only referenced roles");
    return new Receipt(local, rows);
  }

  /// A chunk belongs to the dimension and can contain claims from several assemblies.
  static byte[] writeChunk(Identity identity, Map<String, Role> roles, List<ChunkRow> rows) {
    var fields = identity.fields();
    fields.put("rows", array(ordered(rows, ChunkRow::at), new ClaimJson(roles)::chunk));
    return CanonicalJson.write(new JsonObject(fields));
  }

  /// Check the recorded states against the index role table.
  static List<ChunkRow> readChunk(Identity identity, Map<String, Role> roles, byte[] bytes) {
    var root = read(identity, bytes, CHUNK);
    var json = new ClaimJson(roles);
    return root.build(() ->
        ordered(root.member("rows").array().stream().map(json::readChunk).toList(), ChunkRow::at));
  }

  /// Validate canonical bytes and the enclosing identity before resolving any row.
  private static Tree read(Identity identity, byte[] bytes, List<String> members) {
    var value =
        switch (CanonicalJson.read(bytes)) {
          case ReadResult.Accepted accepted -> accepted.value();
          case ReadResult.Refused refused -> throw new IllegalArgumentException(refused.reason());
        };
    return checkIdentity(identity, value, members);
  }

  /// Compare all identity fields, including the complete feature list.
  private static Tree checkIdentity(Identity identity, JsonValue value, List<String> members) {
    var root = Tree.of(value, Cause.INVALID_MEMBERS, "claims.json").object(members, List.of());
    identity
        .fields()
        .forEach((name, expected) -> {
          var node = root.member(name);
          if (!expected.equals(node.value()))
            throw node.mismatch("differs from the enclosing identity");
        });
    return root;
  }

  /// The acting assembly can differ from the effective owner.
  private static void checkAssembly(Tree root, String assembly) {
    var node = root.member("assembly");
    if (!ElementScope.of(assembly).assembly().equals(node.string())) {
      throw node.mismatch("differs from the acting assembly");
    }
  }

  static boolean validClass(Role role) {
    return CLASSES.contains(role.spatialClass());
  }

  /// Only a role granting running water permission carries that flag.
  private static JsonValue declaration(Role role) {
    var fields = new LinkedHashMap<String, JsonValue>();
    fields.put("class", string(role.spatialClass()));
    fields.put("scoped", role.scoped() ? JsonBoolean.TRUE : JsonBoolean.FALSE);
    if (role.runningWater()) fields.put("running_water", JsonBoolean.TRUE);
    return new JsonObject(fields);
  }

  /// Apply the manifest's role shape, including the true-only optional flag.
  private static Role readDeclaration(String name, Tree node) {
    node.object(List.of("class", "scoped"), List.of("running_water"));
    String spatialClass = node.member("class").string();
    if (!CLASSES.contains(spatialClass))
      throw node.member("class").mismatch("must be a spatial class");
    return new Role(name, spatialClass, node.member("scoped").bool(), node.flag("running_water"));
  }

  /// A position can be read in multiple stages, but its change belongs to just one.
  static List<PlanRow> checkPlan(String assembly, List<PlanRow> rows) {
    var changed = new LinkedHashMap<Position, PlanRow>();
    Optional<PlanRow> previous = Optional.empty();
    for (var row : rows) {
      if (previous.isPresent() && compare(previous.orElseThrow(), row) >= 0) {
        throw new IllegalArgumentException("Expected distinct rows in stage and position order.");
      }
      if (!row.before().equals(row.after())) {
        if (changed.putIfAbsent(row.at(), row) != null) {
          throw new IllegalArgumentException("A position changes in more than one stage.");
        }
      } else if (row.stage() > 0
          && !row.before()
              .equals(Optional.ofNullable(changed.get(row.at())).flatMap(PlanRow::after))) {
        row.before().ifPresent(state -> state.checkRecorded(row.at()));
      }
      row.intended().ifPresent(result -> ClaimJson.checkResult(row.design(), result));
      checkRefresh(assembly, row);
      checkSurvivors(assembly, row);
      previous = Optional.of(row);
    }
    for (var row : rows) {
      if (!row.before().equals(row.after())) checkUnits(row, changed);
    }
    return List.copyOf(rows);
  }

  /// A plan can propose an empty state only when an acting owner is closing an earlier gap. The
  /// pending marker is resolved by the receipt, so it cannot name a receipt yet.
  private static void checkRefresh(String assembly, PlanRow row) {
    if (row.after().equals(row.before())) return;
    if (row.before().flatMap(State::legacy).isPresent()) {
      var before = row.before().orElseThrow();
      var after =
          row.after()
              .orElseThrow(() -> new IllegalArgumentException("Missing record of repeat apply."));
      var owner = before.result().owner().orElseThrow();
      if (!owner.element().startsWith(assembly + ".")
          || !before.original().equals(after.original())
          || after.legacy().isPresent()
          || after.refresh().isPresent()) {
        throw new IllegalArgumentException("Invalid proposed repeat apply.");
      }
      return;
    }
    if (row.after().isPresent()) {
      var after = row.after().orElseThrow();
      if (after.claims().isEmpty() && after.refresh().isEmpty()) {
        throw new IllegalArgumentException("An empty proposed record needs a repeat apply.");
      }
    }
  }

  /// A changed contribution's unit cannot be split across stages. An unchanged hidden unit need not
  /// be rewritten when another element takes its visible cell.
  private static void checkUnits(PlanRow row, Map<Position, PlanRow> changed) {
    var before = row.before().map(State::claims).orElse(List.of());
    var after = row.after().map(State::claims).orElse(List.of());
    for (var side : List.of(before, after)) {
      for (var claim : side) {
        if (before.contains(claim) && after.contains(claim)) continue;
        for (var position : claim.unit()) {
          if (changed.getOrDefault(position, row).stage() != row.stage()) {
            throw new IllegalArgumentException("A changed unit spans multiple stages.");
          }
        }
      }
    }
  }

  /// A design can name foreign contenders, but a plan can only retain their applied claims.
  private static void checkSurvivors(String assembly, PlanRow row) {
    var before = row.before().map(State::claims).orElse(List.of());
    var after = row.after().map(State::claims).orElse(List.of());
    if (!foreign(assembly, before).equals(foreign(assembly, after))) {
      throw new IllegalArgumentException("A plan cannot change another assembly's elements.");
    }
    for (var claim : after) {
      if (claim.source().isPresent() && !before.contains(claim)) {
        throw new IllegalArgumentException("A recorded source must survive from the before state.");
      }
      if (claim.source().isEmpty() && !row.design().contains(claim)) {
        throw new IllegalArgumentException("A new element must match the design.");
      }
    }
  }

  /// Preserve hidden and ownerless contributions as well as visible owners.
  private static List<Contribution> foreign(String assembly, List<Contribution> claims) {
    return claims.stream()
        .filter(claim -> !claim.setter().name().startsWith(assembly + "."))
        .toList();
  }

  private static int compare(PlanRow first, PlanRow second) {
    int stage = Integer.compare(first.stage(), second.stage());
    return stage == 0 ? first.at().compareTo(second.at()) : stage;
  }

  /// A receipt records changes only, including changes confined to hidden claims.
  private static List<HistoryRow> checkHistory(List<HistoryRow> rows) {
    for (var row : rows) {
      if (row.before().equals(row.after()))
        throw new IllegalArgumentException("Expected a changed receipt row.");
    }
    return ordered(rows, HistoryRow::at);
  }

  /// Acceptance rows keep the full logical states, with roles supplied by the index.
  static JsonArray acceptance(Map<String, Role> roles, List<HistoryRow> rows) {
    return array(checkHistory(rows), new ClaimJson(roles)::history);
  }

  /// Reject unordered, duplicate or incomplete rows before comparing their transitions.
  static List<HistoryRow> readAcceptance(Map<String, Role> roles, JsonArray rows, String path) {
    var tree = Tree.of(rows, Cause.INCONSISTENT, path);
    var json = new ClaimJson(roles);
    return tree.build(() -> checkHistory(tree.array(1).stream().map(json::readHistory).toList()));
  }

  /// Reject duplicate or misplaced positions instead of sorting evidence on read.
  private static <T> List<T> ordered(List<T> rows, Function<T, Position> position) {
    var copy = List.copyOf(rows);
    for (int i = 1; i < copy.size(); i++) {
      if (position.apply(copy.get(i - 1)).compareTo(position.apply(copy.get(i))) >= 0) {
        throw new IllegalArgumentException("Expected distinct rows in y, z, x order.");
      }
    }
    return copy;
  }
}
