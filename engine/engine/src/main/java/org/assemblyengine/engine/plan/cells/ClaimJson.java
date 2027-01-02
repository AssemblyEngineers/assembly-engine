package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.cells.RecipeJson.array;
import static org.assemblyengine.engine.plan.cells.RecipeJson.integer;
import static org.assemblyengine.engine.plan.cells.RecipeJson.string;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.ResourceLocation;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.ChunkRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Contribution;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.HistoryRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.PlanRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Result;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.SupportCondition;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Yield;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.compose.Composition.Setter;
import org.assemblyengine.engine.plan.compose.Lowered.Standing;
import org.assemblyengine.engine.plan.compose.PlanCell.Owner;
import org.assemblyengine.engine.plan.compose.PlanCell.Role;
import org.assemblyengine.engine.schema.Contents;
import org.assemblyengine.engine.schema.PositionJson;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Registry;

/// One file's rows share the role table. Track references on both sides of a change so a removed or
/// hidden claimant's declaration survives recovery.
final class ClaimJson {
  /// Only the proposed side of a plan can await a refresh marker.
  private enum Side {
    RECORDED,
    PACKED,
    PROPOSED
  }

  private static final Pattern RECEIPT = Pattern.compile("r-[0-9]{12}");
  private final Map<String, Role> roles;
  private final Map<String, Role> used = new LinkedHashMap<>();

  ClaimJson(Map<String, Role> roles) {
    this.roles = Map.copyOf(roles);
  }

  Map<String, Role> usedRoles() {
    return Map.copyOf(used);
  }

  /// Keep the intended result independent of the proposed applied state.
  JsonValue plan(PlanRow row) {
    return new JsonObject(
        Map.of(
            "at", PositionJson.write(row.at()),
            "stage", integer(row.stage()),
            "design", array(row.design(), this::contribution),
            "intended", row.intended().map(this::result).orElse(JsonNull.NULL),
            "yields",
                array(
                    row.yields(),
                    pair -> new JsonArray(List.of(string(pair.loser()), string(pair.winner())))),
            "before",
                row.before()
                    .map(state ->
                        state(
                            state,
                            row.stage() > 0 && row.before().equals(row.after())
                                ? Side.PROPOSED
                                : Side.RECORDED))
                    .orElse(JsonNull.NULL),
            "after", row.after().map(state -> state(state, Side.PROPOSED)).orElse(JsonNull.NULL)));
  }

  /// Let the row enforce source restrictions and canonical order for each list.
  PlanRow readPlan(Tree node) {
    node.object(
        List.of("at", "stage", "design", "intended", "yields", "before", "after"), List.of());
    return node.build(() ->
        new PlanRow(
            RecipeJson.readPosition(node.member("at")),
            node.member("stage").intValue(),
            readContributions(node.member("design")),
            readOptional(node.member("intended"), this::readResult),
            node.member("yields").array().stream().map(ClaimJson::readYield).toList(),
            readOptional(
                node.member("before"),
                state ->
                    readState(
                        state,
                        node.member("stage").intValue() > 0
                                && state.value().equals(node.member("after").value())
                            ? Side.PROPOSED
                            : Side.RECORDED)),
            readOptional(node.member("after"), state -> readState(state, Side.PROPOSED))));
  }

  private static Yield readYield(Tree node) {
    var pair = node.array();
    if (pair.size() != 2) throw node.mismatch("must be a pair of assemblies");
    return node.build(() -> new Yield(pair.get(0).string(), pair.get(1).string()));
  }

  /// Retain explicit nulls on first claim and final release.
  JsonValue history(HistoryRow row) {
    return new JsonObject(
        Map.of(
            "at", PositionJson.write(row.at()),
            "before", row.before().map(this::state).orElse(JsonNull.NULL),
            "after", row.after().map(this::state).orElse(JsonNull.NULL)));
  }

  /// Both sides must have resolved sources, even for an inverse.
  HistoryRow readHistory(Tree node) {
    node.object(List.of("at", "before", "after"), List.of());
    return node.build(() ->
        new HistoryRow(
            RecipeJson.readPosition(node.member("at")),
            readOptional(node.member("before"), this::readState),
            readOptional(node.member("after"), this::readState)));
  }

  JsonValue chunk(ChunkRow row) {
    return new JsonObject(Map.of("at", PositionJson.write(row.at()), "state", state(row.state())));
  }

  ChunkRow readChunk(Tree node) {
    node.object(List.of("at", "state"), List.of());
    return node.build(() ->
        new ChunkRow(RecipeJson.readPosition(node.member("at")), readState(node.member("state"))));
  }

  /// Keep the original separate from the composed content and both history markers.
  private JsonValue state(State state) {
    return state(state, Side.RECORDED);
  }

  /// HistoryRow has already checked that every singleton contains exactly its own position.
  JsonValue packedState(State state) {
    return state(state, Side.PACKED);
  }

  /// A proposed refresh can have an empty state before its receipt supplies the marker.
  private JsonValue state(State state, Side side) {
    checkState(state, side);
    return new JsonObject(
        Map.of(
            "original", Contents.write(state.original()),
            "claims", array(state.claims(), claim -> contribution(claim, side)),
            "result", result(state.result()),
            "legacy", state.legacy().<JsonValue>map(RecipeJson::string).orElse(JsonNull.NULL),
            "refresh", state.refresh().<JsonValue>map(RecipeJson::string).orElse(JsonNull.NULL)));
  }

  /// Check the complete set before admitting the visible result.
  private State readState(Tree node) {
    return readState(node, Side.RECORDED);
  }

  /// The enclosing plan row must prove any pending refresh from its earlier state.
  private State readState(Tree node, Side side) {
    return readState(node, side, ClaimJson::positions);
  }

  /// A shared table entry can describe different singleton units at different positions.
  State readPackedState(Tree node, Position at) {
    return readState(node, Side.PACKED, unit -> packedUnit(unit, at));
  }

  /// Decode units in their enclosing file's form before checking the recorded result.
  private State readState(Tree node, Side side, Function<Tree, List<Position>> readUnit) {
    node.object(List.of("original", "claims", "result", "legacy", "refresh"), List.of());
    return node.build(() ->
        checkState(
            new State(
                Contents.read(node.member("original")),
                readContributions(node.member("claims"), readUnit),
                readResult(node.member("result")),
                readOptional(node.member("legacy"), Tree::string),
                readOptional(node.member("refresh"), Tree::string)),
            side));
  }

  /// Only a refresh marker or incomplete evidence can keep a state without claims.
  private static State checkState(State state, Side side) {
    for (var id : List.of(state.legacy(), state.refresh())) {
      if (id.isPresent() && !RECEIPT.matcher(id.orElseThrow()).matches()) {
        throw new IllegalArgumentException("Invalid state receipt.");
      }
    }
    if (side != Side.PROPOSED
        && state.claims().isEmpty()
        && state.legacy().isEmpty()
        && state.refresh().isEmpty()) {
      throw new IllegalArgumentException("Expected null for an unclaimed state.");
    }
    if (state.legacy().isEmpty() && !state.claims().isEmpty())
      checkResult(state.claims(), state.result());
    return state;
  }

  /// Only the primary owner carries a role in the result.
  private JsonValue result(Result result) {
    return new JsonObject(
        Map.of(
            "content", Contents.write(result.content()),
            "owner",
                result
                    .owner()
                    .<JsonValue>map(owner ->
                        new JsonObject(
                            Map.of("element", string(owner.element()), "role", roleName(owner))))
                    .orElse(JsonNull.NULL),
            "co_owners", array(result.coOwners(), RecipeJson::string)));
  }

  /// Shares are full names in canonical order, even across assemblies.
  private Result readResult(Tree node) {
    node.object(List.of("content", "owner", "co_owners"), List.of());
    return node.build(() ->
        new Result(
            Contents.read(node.member("content")),
            readOptional(node.member("owner"), this::readOwner),
            RecipeJson.readList(node.member("co_owners"))));
  }

  private Owner readOwner(Tree node) {
    node.object(List.of("element", "role"), List.of());
    return new Owner(node.member("element").string(), role(node.member("role").resourceId()));
  }

  /// An overlay can merge properties, but every named owner still needs a contribution.
  static void checkResult(List<Contribution> claims, Result result) {
    requiredMerge(claims, result);
  }

  /// Recover the properties needed to explain a checked result, including a merge within the
  /// winning assembly after a yield. The plan reader replays the actual yield directions.
  static Map<String, List<String>> requiredMerge(List<Contribution> claims, Result result) {
    var top =
        claims.stream()
            .map(c -> c.setter().standing())
            .max(Comparator.naturalOrder())
            .orElseThrow(() -> new IllegalArgumentException("Expected a winning contribution."));
    var contenders = claims.stream().filter(c -> c.setter().standing() == top).toList();
    return checkContenders(contenders, result);
  }

  /// The stored state lacks historical yield directions and family declarations. Check the ordinary
  /// rules directly, allowing a foreign conflict to resolve within the recorded winning assembly. A
  /// yield can only settle a conflict among contenders of the highest standing.
  private static Map<String, List<String>> checkContenders(
      List<Contribution> contenders, Result result) {
    var places = new LinkedHashMap<String, Place.Position>();
    var setters = contenders.stream().map(Contribution::setter).toList();
    if (result.owner().isPresent()
        && setters.stream().noneMatch(s -> s.owner().equals(result.owner()))) {
      throw new IllegalArgumentException("Winner has a lower standing or no matching owner.");
    }
    for (var c : contenders) c.place().ifPresent(place -> places.put(c.setter().name(), place));
    var outcome = Composition.resolve(setters, places, Map.of());
    if (matches(outcome, result)) return Map.of();
    var merge = possibleMerge(setters, places, result);
    if (!merge.isEmpty()) return merge;
    if (outcome instanceof Composition.Outcome.Conflict) {
      var owner =
          result
              .owner()
              .orElseThrow(() -> new IllegalArgumentException("Unresolved ownerless conflict."));
      String prefix = owner.element().substring(0, owner.element().indexOf('.') + 1);
      var local = setters.stream().filter(s -> s.name().startsWith(prefix)).toList();
      if (local.isEmpty()) throw new IllegalArgumentException("Winner has a lower standing.");
      if (matches(Composition.resolve(local, places, Map.of()), result)) return Map.of();
      merge = possibleMerge(local, places, result);
      if (!merge.isEmpty()) return merge;
    }
    throw new IllegalArgumentException("The recorded owners disagree with the winning elements.");
  }

  /// Compare the complete result, including ownerless clears and all shares.
  private static boolean matches(Composition.Outcome outcome, Result result) {
    return outcome instanceof Composition.Outcome.Won won
        && won.source().owner().equals(result.owner())
        && won.source().content().equals(result.content())
        && won.coOwners().equals(result.coOwners());
  }

  /// A possible merge must cover every differing property. Test that minimal set with the same
  /// composition rules, including all participants. This proves possibility, not authorization.
  private static Map<String, List<String>> possibleMerge(
      List<Setter> setters, Map<String, Place.Position> places, Result result) {
    var overlays = setters.stream().filter(s -> s.of("overlay")).toList();
    if (overlays.size() < 2 || result.coOwners().isEmpty()) return Map.of();
    var first = overlays.getFirst().content();
    var properties =
        first.properties().entrySet().stream()
            .filter(e ->
                overlays.stream()
                    .anyMatch(s -> !e.getValue().equals(s.content().properties().get(e.getKey()))))
            .map(Map.Entry::getKey)
            .toList();
    for (var overlay : overlays) {
      var values = overlay.content().properties();
      if (!values.keySet().equals(first.properties().keySet())
          || properties.stream()
              .anyMatch(key -> !List.of("true", "false").contains(values.get(key))))
        return Map.of();
    }
    // A declared merge must name a Boolean property even when every overlay agrees.
    if (properties.isEmpty()) {
      properties =
          first.properties().entrySet().stream()
              .filter(entry -> List.of("true", "false").contains(entry.getValue()))
              .map(Map.Entry::getKey)
              .limit(1)
              .toList();
      if (properties.isEmpty()) return Map.of();
    }
    var merge = Map.of(first.block(), properties);
    return matches(Composition.resolve(setters, places, merge), result) ? merge : Map.of();
  }

  /// An ownerless clear retains its element name and a null role.
  private JsonValue contribution(Contribution claim) {
    return contribution(claim, Side.PROPOSED);
  }

  /// Preserve absolute supports and all other evidence when normalizing a singleton unit.
  private JsonValue contribution(Contribution claim, Side side) {
    var setter = claim.setter();
    var fields =
        new LinkedHashMap<String, JsonValue>(
            Map.of(
                "element", string(setter.name()),
                "role", setter.owner().map(this::roleName).orElse(JsonNull.NULL),
                "standing", string(setter.standing().name().toLowerCase(Locale.ROOT)),
                "content", Contents.write(setter.content()),
                "unit",
                    side == Side.PACKED && claim.unit().size() == 1
                        ? JsonNull.NULL
                        : array(claim.unit(), PositionJson::write),
                "supports", array(claim.supports(), PositionJson::write),
                "source", claim.source().<JsonValue>map(RecipeJson::string).orElse(JsonNull.NULL),
                "place",
                    claim.place().map(place -> place(setter.name(), place)).orElse(JsonNull.NULL)));
    if (!claim.conditions().isEmpty()) {
      fields.put("conditions", array(claim.conditions(), ClaimJson::condition));
    }
    return new JsonObject(fields);
  }

  /// Keep each alternative explicit so a missing flag cannot widen a rule.
  private static JsonValue condition(SupportCondition condition) {
    return new JsonObject(
        Map.of(
            "side", string(condition.side().name().toLowerCase(Locale.ROOT)),
            "non_free", condition.nonFree() ? JsonBoolean.TRUE : JsonBoolean.FALSE,
            "blocks", array(condition.blocks(), RecipeJson::string),
            "sturdy", condition.sturdy() ? JsonBoolean.TRUE : JsonBoolean.FALSE,
            "same_owner", condition.sameOwner() ? JsonBoolean.TRUE : JsonBoolean.FALSE));
  }

  /// Restore only the kernel's data, without loading the component that declared the rule.
  private static SupportCondition readCondition(Tree node) {
    node.object(List.of("side", "non_free", "blocks", "sturdy", "same_owner"), List.of());
    var side = node.member("side");
    var direction =
        side.build(() -> Registry.Direction.valueOf(side.string().toUpperCase(Locale.ROOT)));
    if (!direction.name().toLowerCase(Locale.ROOT).equals(side.string())) {
      throw side.mismatch("must be a canonical direction");
    }
    return node.build(() ->
        new SupportCondition(
            direction,
            node.member("non_free").bool(),
            node.member("blocks").array().stream().map(Tree::resourceId).toList(),
            node.member("sturdy").bool(),
            node.member("same_owner").bool()));
  }

  private List<Contribution> readContributions(Tree node) {
    return readContributions(node, ClaimJson::positions);
  }

  private List<Contribution> readContributions(Tree node, Function<Tree, List<Position>> readUnit) {
    return node.array().stream().map(claim -> readContribution(claim, readUnit)).toList();
  }

  /// Reconstruct the setter from the declaration and keep the historical source position.
  private Contribution readContribution(Tree node, Function<Tree, List<Position>> readUnit) {
    node.object(
        List.of("element", "role", "standing", "content", "unit", "supports", "source", "place"),
        List.of("conditions"));
    var conditions =
        node.optional("conditions")
            .map(value -> value.array().stream().map(ClaimJson::readCondition).toList())
            .orElse(List.of());
    if (node.has("conditions") && conditions.isEmpty()) {
      throw node.member("conditions").mismatch("must be omitted when empty");
    }
    String element = node.member("element").string();
    var owner =
        readOptional(node.member("role"), role -> new Owner(element, role(role.resourceId())));
    var standing = node.member("standing");
    var rank = standing.build(() -> Standing.valueOf(standing.string().toUpperCase(Locale.ROOT)));
    if (!rank.name().toLowerCase(Locale.ROOT).equals(standing.string())) {
      throw standing.mismatch("must be a canonical standing");
    }
    var setter = new Setter(element, Contents.read(node.member("content")), owner, rank);
    return node.build(() ->
        new Contribution(
            setter,
            readUnit.apply(node.member("unit")),
            positions(node.member("supports")),
            readOptional(node.member("source"), Tree::string),
            readOptional(node.member("place"), place -> readPlace(element, place)),
            conditions));
  }

  /// Only packed receipts use null for the current cell. An explicit list must be a larger unit.
  private static List<Position> packedUnit(Tree node, Position at) {
    if (node.value() == JsonNull.NULL) return List.of(at);
    return node.array(2).stream().map(RecipeJson::readPosition).toList();
  }

  private static List<Position> positions(Tree node) {
    return node.array().stream().map(RecipeJson::readPosition).toList();
  }

  private static JsonValue place(String element, Place.Position place) {
    checkPath(element, place.path());
    return new JsonArray(
        List.of(string(place.path()), integer(place.line()), integer(place.column())));
  }

  /// Check one-based coordinates before constructing a source position.
  private static Place.Position readPlace(String element, Tree node) {
    var parts = node.array();
    if (parts.size() != 3) throw node.mismatch("must contain a path, line and column");
    var path = parts.get(0).string();
    checkPath(element, path);
    return new Place.Position(
        path,
        (int) parts.get(1).integerBetween(1, Integer.MAX_VALUE),
        (int) parts.get(2).integerBetween(1, Integer.MAX_VALUE));
  }

  /// Recorded places remain usable after deletion. Check the spelling without consulting disk.
  private static void checkPath(String element, String path) {
    if (!path.endsWith(".ae")
        || path.indexOf('\\') >= 0
        || path.indexOf(':') >= 0
        || path.chars().anyMatch(Character::isISOControl)) {
      throw new IllegalArgumentException("Expected a world-relative design path for " + element);
    }
    String[] parts = path.split("/", -1);
    int root = designRoot(element, parts);
    for (int i = root; i < parts.length; i++) {
      String part = parts[i];
      if (part.isEmpty() || part.equals(".") || part.equals("..")) {
        throw new IllegalArgumentException("Invalid design path.");
      }
      if (i < parts.length - 1 && (part.startsWith(".") || (i == root && part.equals("data")))) {
        throw new IllegalArgumentException("A design cannot come from a skipped directory.");
      }
    }
  }

  /// Directory exclusions start below the assembly or library root. Only the assembly's own header
  /// is reserved. A library can supply elements from its root site.ae.
  private static int designRoot(String element, String[] parts) {
    if (parts.length >= 4
        && parts[0].equals(".ae-world")
        && parts[1].equals("libraries")
        && Fingerprint.parse("sha256:" + parts[2]).isPresent()) {
      return 3;
    }
    int dot = element.indexOf('.');
    if (dot > 0
        && parts.length >= 2
        && parts[0].equals(element.substring(0, dot))
        && !(parts.length == 2 && parts[1].equals("assembly.ae"))) {
      return 1;
    }
    throw new IllegalArgumentException("Expected an assembly or locked library design path.");
  }

  /// A matching identifier alone cannot establish the owner's declaration.
  private JsonValue roleName(Owner owner) {
    var declared = role(owner.role().name());
    if (!declared.equals(owner.role()))
      throw new IllegalArgumentException("Inconsistent role " + declared.name());
    return string(declared.name());
  }

  /// Track all references, including those in hidden contributions and legacy results.
  private Role role(String name) {
    var role = roles.get(name);
    if (role == null
        || !ResourceLocation.isValid(name)
        || !name.equals(role.name())
        || !ClaimFiles.validClass(role)) {
      throw new IllegalArgumentException("Missing declaration for " + name);
    }
    used.put(name, role);
    return role;
  }

  private static <T> Optional<T> readOptional(Tree node, Function<Tree, T> read) {
    return node.value() == JsonNull.NULL ? Optional.empty() : Optional.of(read.apply(node));
  }
}
