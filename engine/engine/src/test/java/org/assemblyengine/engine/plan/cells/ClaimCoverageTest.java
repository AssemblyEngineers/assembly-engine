package org.assemblyengine.engine.plan.cells;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult.Input;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.Planner;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Contribution;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Result;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.SupportCondition;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.directory.Staging;
import org.assemblyengine.engine.plan.lower.Lowering;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.Registry.Direction;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.Coordinates;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Check foreign design evidence with real world headers and stored planning inputs.
class ClaimCoverageTest {
  private static final Position P = new Position(1, 1, 1);
  private static final Position Q = new Position(2, 1, 1);
  private static final Position R = new Position(1, 2, 1);
  private static final Position SUPPORT = new Position(15, 1, 1);
  private static final Position OUTSIDE = new Position(16, 1, 1);
  private static final Role BODY =
      new Role(new RoleName("dabs:body"), SpatialClass.BODY, Scope.UNSCOPED);
  @TempDir Path root;
  private DigestPrefix snapshot;
  private DigestPrefix registry;

  /// Start each check from disk, including when the preceding check found no contributors.
  private SortedMap<Position, List<Contribution>> readClaims(Set<Position> touched)
      throws IOException {
    return ClaimCoverage.read(
        OpenedWorld.readAll(root),
        "amber",
        touched,
        view -> Planner.readClaimDesign(view, snapshot, registry));
  }

  /// A single captured chunk covers both nearby assemblies.
  @BeforeEach
  void setup() throws IOException {
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.createDirectory(root.resolve(".ae-world"));
    Files.writeString(
        root.resolve(".ae-world/format.json"),
        "{\"features\":[\"shared_claims\"],\"format\":2,\"world\":\"hall\"}");
    header("amber", 0, 0);
    var air =
        new Snapshot(
            "minecraft:overworld",
            0,
            0,
            16,
            new Snapshot.Area(0, 0, 1, 1),
            List.of(PlanData.air(0, 0, 16)));
    snapshot = store(StoredKind.SNAPSHOT, air.toBytes());
    registry = store(StoredKind.REGISTRY, PlanData.supported().toBytes());
  }

  /// Use the same content-addressed selectors as the planner.
  private DigestPrefix store(StoredKind kind, byte[] bytes) throws IOException {
    var directory =
        Files.createDirectories(
            root.resolve(kind.directory(OpenedWorld.readAssembly(root, "amber"))));
    var digest = StoreReader.digest(bytes);
    Files.write(directory.resolve(digest + ".json"), bytes);
    return new DigestPrefix(digest);
  }

  /// Bounds enclose a single chunk, with a configurable lower edge.
  private void header(String name, int x, int y) throws IOException {
    var directory = Files.createDirectories(root.resolve(name));
    Files.writeString(
        directory.resolve("assembly.ae"),
        "assembly "
            + name
            + " { dimension = \"minecraft:overworld\" bounds = { min = ["
            + x
            + ","
            + y
            + ",0] max = ["
            + (x + 15)
            + ",15,15] } }");
  }

  /// Place one cell in the named assembly.
  private void dab(String name, int x, int y, String block) throws IOException {
    String at = "[" + x + "," + y + ",1]";
    Files.writeString(
        root.resolve(name).resolve("dabs.ae"),
        "cells "
            + name
            + ".b { box = { min = "
            + at
            + " max = "
            + at
            + " } block = \"minecraft:"
            + block
            + "\" }");
  }

  /// Use the independent codec vectors as the captured inventories of a real closed comparison.
  private static ClaimDesign.Inputs inventory(String line) {
    var value = (ReadResult.Accepted) CanonicalJson.read(line.getBytes(StandardCharsets.UTF_8));
    var tree = Tree.of(value.value(), Cause.INVALID_RECORD, "coverage.jsonl");
    var files =
        tree.member("files").array().stream()
            .map(row -> {
              var triple = row.array();
              return new Input(
                  triple.get(0).string(),
                  triple.get(1).string(),
                  RecipeJson.readOptional(triple.get(2))
                      .map(digest -> new Fingerprint(digest).digits()));
            })
            .toList();
    return new ClaimDesign.Inputs(files, List.of());
  }

  private static JsonObject object(byte[] bytes) {
    return (JsonObject) ((ReadResult.Accepted) CanonicalJson.read(bytes)).value();
  }

  /// Supply a matching checksum to isolate the independent evidence checks.
  private static byte[] replace(JsonObject payload, String member, JsonValue replacement) {
    var fields = new TreeMap<>(payload.members());
    fields.put(member, replacement);
    var changed = new JsonObject(fields);
    return CanonicalJson.write(
        new JsonObject(
            Map.of(
                "payload",
                changed,
                "fingerprint",
                new JsonString(Fingerprint.of(changed).text()))));
  }

  /// A checksum recomputed over a forged payload cannot override the checked plan or the headers.
  @Test
  void requiresExactCoverageEvidenceEvenWithARecomputedFingerprint() throws IOException {
    var lines =
        Files.readAllLines(
            Path.of(System.getProperty("assembly.fixtureRoot"), "shared-claims", "coverage.jsonl"));
    var manifest = lines.getFirst().getBytes(StandardCharsets.UTF_8);
    var expected = lines.getLast().getBytes(StandardCharsets.UTF_8);
    var inputs = Map.of("amber", inventory(lines.get(1)), "blue", inventory(lines.get(2)));
    dab("amber", 1, 1, "stone");
    header("blue", 0, 0);
    dab("blue", 2, 1, "stone");
    var views = OpenedWorld.readAll(root);
    var acting = views.getFirst();
    ClaimCoverage.Reader reader =
        view ->
            Planner.readClaimDesign(view, snapshot, registry).captured(inputs.get(view.assembly()));
    var index = new IndexView(false, IndexManifest.empty(), new TreeMap<>(), List.of());
    var projection =
        ClaimCoverage.project(views, acting, reader.read(acting), index, List.of(), reader);
    assertArrayEquals(expected, CoverageProof.build(manifest, projection));
    var proof = root.resolve(".ae-world/plans/p-9c9ddb0e22b5d93f.coverage.json");
    Files.createDirectories(proof.getParent());
    CoverageProof.InventoryReader capture = (view, plan, missing) -> inputs.get(view.assembly());
    var missing =
        assertThrows(
            ClaimDesign.Refusal.class,
            () -> CoverageProof.verify(acting, manifest, Set.of(P), views, capture));
    assertTrue(missing.getMessage().contains("p-9c9ddb0e22b5d93f.coverage.json"));
    Files.write(proof, expected);
    CoverageProof.verify(acting, manifest, Set.of(P), views, capture);
    var otherManifest = new TreeMap<>(object(manifest).members());
    var info = new TreeMap<>(((JsonObject) otherManifest.get("info")).members());
    info.put("snapshot", new JsonString("sha256:" + snapshot.digits()));
    otherManifest.put("info", new JsonObject(info));
    var differentSnapshot = CanonicalJson.write(new JsonObject(otherManifest));
    assertThrows(
        ClaimDesign.Refusal.class, () -> CoverageProof.build(differentSnapshot, projection));
    assertThrows(
        ClaimDesign.Refusal.class,
        () -> CoverageProof.verify(acting, differentSnapshot, Set.of(P), views, capture));
    assertThrows(
        ClaimDesign.Refusal.class,
        () -> CoverageProof.verify(acting, manifest, Set.of(P, Q), views, capture));
    var payload = (JsonObject) object(expected).members().get("payload");
    var candidates = (JsonObject) payload.members().get("candidates");
    var amber = candidates.members().get("amber");
    var changed = new JsonObject(Map.of("amber", amber, "blue", amber));
    for (var bad :
        List.of(
            new byte[0],
            (lines.getLast() + "\n").getBytes(StandardCharsets.UTF_8),
            CanonicalJson.write(new JsonObject(Map.of("payload", payload, "fingerprint", amber))),
            replace(payload, "plan_id", new JsonString("p-0123456789abcdef")),
            replace(payload, "assembly", new JsonString("blue")),
            replace(payload, "extra", amber),
            replace(payload, "footprint", new JsonArray(List.of())),
            replace(payload, "footprint", RecipeJson.array(List.of(P, P), RecipeJson::position)),
            replace(payload, "candidates", new JsonObject(Map.of("amber", amber))),
            replace(
                payload,
                "candidates",
                new JsonObject(Map.of("amber", amber, "blue", amber, "cyan", amber))),
            replace(payload, "candidates", changed))) {
      Files.write(proof, bad);
      var refusal =
          assertThrows(
              ClaimDesign.Refusal.class,
              () -> CoverageProof.verify(acting, manifest, Set.of(P), views, capture));
      assertTrue(refusal.getMessage().startsWith("AE4407 "), refusal.getMessage());
    }
    Files.delete(proof);
    Files.createSymbolicLink(proof, Files.write(root.resolve("other"), expected));
    assertThrows(
        ClaimDesign.Refusal.class,
        () -> CoverageProof.verify(acting, manifest, Set.of(P), views, capture));
  }

  /// The reader must reject a cached absence after the header moves.
  @Test
  void distantAssembliesNeedOnlyHeadersAndMovingOneInChangesAnEmptyProjection() throws IOException {
    var empty = readClaims(Set.of(P, Q));
    assertTrue(empty.isEmpty());
    for (int i = 0; i < 24; i++) {
      int x = 256 + 16 * i;
      header("far_" + i, x, 0);
      dab("far_" + i, x, 1, "stone");
    }
    var views = OpenedWorld.readAll(root);
    assertEquals(24, views.size() - 1);
    assertEquals(
        empty,
        ClaimCoverage.read(
            views,
            "amber",
            Set.of(P, Q),
            view -> fail("Unexpected design read for " + view.assembly())));
    dab("far_0", 256, 1, "grass");
    assertEquals(empty, readClaims(Set.of(Q, P)));
    header("far_0", 0, 0);
    dab("far_0", 2, 1, "stone");
    var rows = readClaims(Set.of(Q, P));
    assertEquals(Set.of(Q), rows.keySet());
    var claim = rows.get(Q).getFirst();
    assertEquals("far_0.b", claim.setter().name());
    assertEquals(PlanData.STONE, claim.setter().content());
    assertEquals(List.of(Q), claim.unit());
    assertEquals(new Place.Position("far_0/dabs.ae", 1, 7), claim.place().orElseThrow());
  }

  /// A live share alone cannot establish the earlier unit or its supports.
  @Test
  void refusesEarlierOwnershipWithoutTheReceipt() throws IOException {
    header("amber", 256, 0);
    header("blue", 0, 0);
    dab("blue", 1, 1, "stone");
    var views = OpenedWorld.readAll(root);
    var acting = views.getFirst();
    var local = Planner.readClaimDesign(acting, snapshot, registry);
    var manifest =
        new IndexManifest(
            new TreeMap<>(Map.of("amber.a", 1, "gone.b", 2)),
            new TreeMap<>(),
            3,
            1,
            new TreeMap<>(),
            "r-000000000001");
    var live = IndexRecord.live(Coordinates.toSync(P), 1, 2, 1, List.of(1));
    var retired = IndexRecord.live(Coordinates.toSync(Q), 1, 1, 1).withUntil(2);
    var chunks =
        new TreeMap<>(Map.of(new Chunk(acting.dimension(), 0, 0).path(), List.of(live, retired)));
    var index = new IndexView(true, manifest, chunks, List.of());
    var refusal =
        assertThrows(
            ClaimDesign.Refusal.class,
            () ->
                ClaimCoverage.project(
                    views,
                    acting,
                    local,
                    index,
                    List.of(),
                    view -> Planner.readClaimDesign(view, snapshot, registry)));
    assertTrue(refusal.getMessage().contains("Missing receipt"));
  }

  /// A hidden earlier setter reaches an applied dependent even after its assembly disappears.
  @Test
  void closesOverHiddenAndAppliedClaimsWithoutForeignHeaders() throws IOException {
    var views = OpenedWorld.readAll(root);
    var acting = views.getFirst();
    var local = Planner.readClaimDesign(acting, snapshot, registry);
    var index = new IndexView(false, IndexManifest.empty(), new TreeMap<>(), List.of());
    var hidden = applied("amber.a", P, List.of());
    var visible = applied("gone.b", P, List.of());
    var dependent = applied("gone.c", R, List.of(P));
    var states =
        Map.of(
            P,
            state(List.of(hidden, visible)),
            R,
            state(List.of(dependent)),
            Q,
            state(List.of(applied("gone.d", Q, List.of()))));
    var projection =
        ClaimCoverage.project(
            views,
            acting,
            local,
            index,
            List.of(),
            states,
            view -> fail("Unexpected design read for " + view.assembly()));
    assertEquals(List.of(P, R), projection.footprint());
    assertEquals(Map.of(P, states.get(P), R, states.get(R)), projection.applied());
    assertTrue(projection.rows().isEmpty());
    var checked = ClaimPlan.compare(projection, local, index);
    assertEquals(List.of("amber.a"), checked.releases());
    assertEquals(List.of(visible), checked.rows().getFirst().after().orElseThrow().claims());
    assertEquals(states.get(R), checked.rows().getLast().after().orElseThrow());
    assertEquals(List.of(P, R), checked.rows().stream().map(row -> row.at()).toList());
  }

  /// Retain the receipt and the support independently of the current assembly inventory.
  private static Contribution applied(String name, Position at, List<Position> supports) {
    var owner = new PlanCell.Owner(name, new PlanCell.Role("test:body", "body", false));
    var setter =
        new Composition.Setter(
            name, PlanData.STONE, Optional.of(owner), Lowered.Standing.STRUCTURE);
    return new Contribution(
        setter, List.of(at), supports, Optional.of("r-000000000001"), Optional.empty());
  }

  private static State state(List<Contribution> claims) {
    var winner = claims.getLast().setter();
    return new State(
        PlanData.AIR,
        claims,
        new Result(winner.content(), winner.owner(), List.of()),
        Optional.empty(),
        Optional.empty());
  }

  @Test
  void retainsAnUnchangedSourceAndRefusesMismatchedRoleDeclarations() throws IOException {
    dab("amber", 1, 1, "stone");
    var views = OpenedWorld.readAll(root);
    var acting = views.getFirst();
    var local = Planner.readClaimDesign(acting, snapshot, registry);
    var index = new IndexView(false, IndexManifest.empty(), new TreeMap<>(), List.of());
    var design = CellPlanner.claims(acting, local).get(P).getFirst().claim();
    var previous =
        new Contribution(
            design.setter(),
            design.unit(),
            design.supports(),
            Optional.of("r-000000000001"),
            design.place());
    var projection =
        ClaimCoverage.project(
            views,
            acting,
            local,
            index,
            List.of(),
            Map.of(P, state(List.of(previous))),
            view -> fail("Unexpected foreign design"));
    var checked = ClaimPlan.compare(projection, local, index);
    var row = checked.rows().getFirst();
    assertEquals(row.before(), row.after());
    assertEquals(PlanData.AIR, row.after().orElseThrow().original());
    var wrong =
        new IndexManifest(
            new TreeMap<>(),
            new TreeMap<>(Map.of("core:base", new IndexManifest.Role("body", 1, true))),
            1,
            2,
            new TreeMap<>(),
            Optional.empty());
    var mismatched = new IndexView(false, wrong, new TreeMap<>(), List.of());
    var refusal =
        assertThrows(
            ClaimDesign.Refusal.class, () -> ClaimPlan.compare(projection, local, mismatched));
    assertTrue(refusal.getMessage().contains("AE4407"));
    assertTrue(refusal.getMessage().contains("core:base"));
  }

  @Test
  void repeatsAnOlderDependentOnceWithoutChangingTheBuiltCell() throws IOException {
    dab("amber", 1, 2, "grass");
    capture(PlanData.STONE, PlanData.grass());
    var design = compare(Map.of()).rows().getLast().design().getFirst();
    assertEquals(List.of(SupportCondition.physical(Direction.DOWN)), design.conditions());
    var old =
        new Contribution(
            design.setter(),
            design.unit(),
            design.supports(),
            Optional.of("r-000000000001"),
            design.place());
    var repeat = compare(Map.of(R, state(List.of(old))));
    assertFalse(repeat.blocked());
    var changed = repeat.rows().getLast();
    assertEquals(changed.before().orElseThrow().result(), changed.after().orElseThrow().result());
    assertEquals(List.of(design), changed.after().orElseThrow().claims());
    var recorded =
        new Contribution(
            design.setter(),
            design.unit(),
            design.supports(),
            Optional.of("r-000000000002"),
            design.place(),
            design.conditions());
    var again = compare(Map.of(R, state(List.of(recorded))));
    assertFalse(again.blocked());
    assertTrue(again.rows().stream().allMatch(row -> row.before().equals(row.after())));
  }

  /// A registry trait alone cannot prove which other conditions were in effect at apply.
  @Test
  void refusesAnUnprovedChangeEvenForAnOlderBaseRole() throws IOException {
    dab("amber", 1, 1, "dirt");
    capture(PlanData.STONE, PlanData.grass());
    var owner = new PlanCell.Owner("blue.b", PlanCell.Role.BASE);
    var setter =
        new Composition.Setter(
            owner.element(), PlanData.grass(), Optional.of(owner), Lowered.Standing.STRUCTURE);
    var old =
        new Contribution(
            setter, List.of(R), List.of(P), Optional.of("r-000000000001"), Optional.empty());
    var held = Map.of(R, state(List.of(old)));
    var refused = compare(held);
    assertTrue(refused.blocked());
    assertTrue(refused.findings().getFirst().message().contains("Apply blue again"));
    var recorded =
        new Contribution(
            setter,
            old.unit(),
            old.supports(),
            old.source(),
            old.place(),
            List.of(SupportCondition.physical(Direction.DOWN)));
    assertFalse(compare(Map.of(R, state(List.of(recorded)))).blocked());
    dab("amber", 1, 1, "air");
    assertTrue(compare(Map.of(R, state(List.of(recorded)))).blocked());
  }

  @Test
  void provesChangesFromAppliedConditionsEvenWhenTheForeignDesignDisagrees() throws IOException {
    capture(PlanData.STONE);
    header("blue", 0, 2);
    dab("blue", 1, 2, "grass");
    dab("amber", 1, 1, "dirt");
    var stone =
        new SupportCondition(Direction.DOWN, false, List.of("minecraft:stone"), false, true);
    var dirt = new SupportCondition(Direction.DOWN, false, List.of("minecraft:dirt"), false, true);
    var denied = compare(Map.of(R, supported("blue.b", stone)));
    assertTrue(denied.blocked());
    var issue = denied.findings().getFirst();
    assertEquals("AE4409", issue.code());
    assertTrue(issue.message().contains("Planning amber"));
    assertTrue(issue.message().contains("blue.b"));
    assertTrue(issue.message().contains("[1, 2, 1]"));
    assertTrue(issue.message().contains("[1, 1, 1]"));
    assertFalse(compare(Map.of(R, supported("blue.b", dirt))).blocked());
    assertTrue(compare(Map.of(R, supported("blue.b", dirt, stone))).blocked());
    assertFalse(
        compare(Map.of(R, supported("blue.b", SupportCondition.physical(Direction.DOWN))))
            .blocked());
  }

  /// Give an applied dependent a complete set of rules for the cell below it.
  private static State supported(String name, SupportCondition... conditions) {
    var claim = applied(name, R, List.of(P));
    return state(
        List.of(
            new Contribution(
                claim.setter(),
                claim.unit(),
                claim.supports(),
                claim.source(),
                claim.place(),
                List.of(conditions))));
  }

  @Test
  void checksTheSturdyFaceTowardTheDependent() throws IOException {
    capture(PlanData.STONE);
    dab("amber", 1, 1, "dirt");
    var dump = PlanData.supported();
    var blocks = new TreeMap<>(dump.blocks());
    var dirt = blocks.get("minecraft:dirt");
    var condition = new SupportCondition(Direction.DOWN, false, List.of(), true, true);
    for (var direction : List.of(Direction.DOWN, Direction.UP)) {
      var face = new Registry.FaceRule(List.of(direction), Map.of());
      var traits = new Registry.Traits(false, List.of(), List.of(), List.of(face), false, false);
      blocks.put("minecraft:dirt", new Registry.Family(dirt.mod(), dirt.states(), traits));
      registry =
          store(StoredKind.REGISTRY, new Registry(dump.game(), dump.mods(), blocks).toBytes());
      assertEquals(
          direction == Direction.DOWN,
          compare(Map.of(R, supported("blue.b", condition))).blocked());
    }
  }

  @Test
  void checksSameOwnerExceptionOnHandoverAndHiddenExposure() throws IOException {
    capture(PlanData.STONE);
    var condition =
        new SupportCondition(Direction.DOWN, false, List.of("minecraft:dirt"), false, true);
    var dependent = supported("blue.b", condition);
    var owner = state(List.of(applied("blue.b", P, List.of())));
    var hidden =
        new State(
            dependent.original(),
            List.of(applied("amber.a", R, List.of()), dependent.claims().getFirst()),
            new Result(
                PlanData.STONE, applied("amber.a", R, List.of()).setter().owner(), List.of()),
            Optional.empty(),
            Optional.empty());
    assertFalse(compare(Map.of(P, owner, R, hidden)).blocked());
    assertTrue(
        compare(Map.of(P, state(List.of(applied("blue.a", P, List.of()))), R, hidden)).blocked());
    header("blue", 0, 0);
    Files.writeString(
        root.resolve("world.ae"),
        "world hall { format = 2 language = 1 } yields blue { to = [amber] }");
    dab("amber", 1, 1, "stone");
    assertTrue(compare(Map.of(P, owner, R, dependent)).blocked());
    var stone =
        new SupportCondition(Direction.DOWN, false, List.of("minecraft:stone"), false, true);
    assertFalse(compare(Map.of(P, owner, R, supported("blue.b", stone))).blocked());
  }

  @Test
  void cannotInferEarlierSupportConditionsFromAnEditedDesign() throws IOException {
    dab("amber", 1, 1, "dirt");
    var views = OpenedWorld.readAll(root);
    var acting = views.getFirst();
    var local = Planner.readClaimDesign(acting, snapshot, registry);
    var index = new IndexView(false, IndexManifest.empty(), new TreeMap<>(), List.of());
    var dependent = applied("gone.c", R, List.of(P));
    var projection =
        ClaimCoverage.project(
            views,
            acting,
            local,
            index,
            List.of(),
            Map.of(R, state(List.of(dependent))),
            view -> fail("Unexpected foreign design"));
    var checked = ClaimPlan.compare(projection, local, index);
    assertTrue(checked.blocked());
    var issue = checked.findings().getFirst();
    assertEquals("AE4409", issue.code());
    assertEquals(R, issue.at());
    assertTrue(issue.message().contains("Apply gone again"));
    assertTrue(
        issue.message().indexOf("Apply gone again") < issue.message().indexOf("remove gone.c"));
    assertTrue(issue.message().contains("remove gone.c"));
  }

  @Test
  void rejectsDriftedForeignSupportEvenWhenTheReceiptSaysStone() throws IOException {
    dab("amber", 1, 2, "grass");
    var held = Map.of(P, state(List.of(applied("gone.b", P, List.of()))));
    var missing = compare(held);
    assertEquals("AE4409", missing.findings().getFirst().code());
    assertEquals(R, missing.findings().getFirst().at());
    capture(PlanData.STONE);
    assertFalse(compare(held).blocked());
  }

  /// A hidden claimant cannot rely on the support of the winner it replaces.
  @Test
  void requiresPreviouslyVisibleDependentsForIncompleteSupportEvidence() throws IOException {
    capture(PlanData.STONE);
    var support = state(List.of(applied("gone.b", P, List.of())));
    var dependent = applied("gone.c", R, List.of(P));
    var hidden = state(List.of(applied("amber.a", R, List.of()), dependent));
    var visible =
        new State(
            hidden.original(),
            hidden.claims(),
            new Result(PlanData.STONE, hidden.claims().getFirst().setter().owner(), List.of()),
            Optional.empty(),
            Optional.empty());
    var exposed = compare(Map.of(P, support, R, visible));
    assertEquals("AE4409", exposed.findings().getFirst().code());
    assertEquals("gone.c", exposed.findings().getFirst().element());
    assertFalse(compare(Map.of(P, support, R, hidden)).blocked());
  }

  /// Identical blocks can change hands between two owners unrelated to the dependent.
  @Test
  void checksUnrelatedOwnershipHandoversAtAnUnchangedSupport() throws IOException {
    capture(PlanData.STONE);
    header("blue", 0, 0);
    Files.writeString(
        root.resolve("world.ae"),
        "world hall { format = 2 language = 1 } yields blue { to = [amber] }");
    dab("amber", 1, 1, "stone");
    var held =
        Map.of(
            P,
            state(List.of(applied("blue.b", P, List.of()))),
            R,
            state(List.of(applied("gone.c", R, List.of(P)))));
    var handover = compare(held);
    var row = handover.rows().getFirst();
    assertEquals(
        row.before().orElseThrow().result().content(),
        row.after().orElseThrow().result().content());
    assertEquals("amber.b", row.after().orElseThrow().result().owner().orElseThrow().element());
    assertTrue(handover.findings().stream().anyMatch(issue -> issue.code().equals("AE4409")));
  }

  @Test
  void refusesAnAppliedForeignWinnerThatSplitsAPair() throws IOException {
    capture(PlanData.STONE);
    header("blue", 0, 0);
    Files.writeString(
        root.resolve("world.ae"),
        "world hall { format = 2 language = 1 } yields amber { to = [blue] }");
    Files.writeString(
        root.resolve("amber/pair.ae"),
        "cells amber.a { box = { min = [1,2,1] max = [1,3,1] } block = \"minecraft:tall_grass\" }");
    var upper = new Position(1, 3, 1);
    assertFalse(compare(Map.of()).blocked());
    var split = compare(Map.of(upper, state(List.of(applied("blue.b", upper, List.of())))));
    assertTrue(split.blocked());
    var issue = split.findings().getFirst();
    assertEquals("AE5001", issue.code());
    assertEquals(R, issue.at());
    assertEquals("amber.a", issue.element());
  }

  @Test
  void includesTheSupportOfARestoredOriginal() throws IOException {
    capture(PlanData.STONE);
    var prior = state(List.of(applied("amber.b", R, List.of())));
    var restoring =
        new State(
            PlanData.grass(), prior.claims(), prior.result(), Optional.empty(), Optional.empty());
    var release = compare(Map.of(R, restoring));
    assertEquals(List.of(P, R), release.rows().stream().map(row -> row.at()).toList());
    assertEquals(List.of("amber.b"), release.releases());
    var write = assertInstanceOf(WriteCell.class, release.cells().getFirst());
    assertEquals(PlanData.STONE, write.from());
    assertEquals(PlanData.grass(), write.to());
    var staged =
        release.staged(new Staging(1, List.of(1)), List.of(List.of(write)), PlanData.supported());
    assertEquals(List.of(P, R), staged.rows().stream().map(row -> row.at()).toList());
  }

  @Test
  void checksRestoredOriginalsAndStrandedSnapshotPartners() throws IOException {
    capture(PlanData.STONE);
    var prior = state(List.of(applied("amber.b", P, List.of())));
    var lower = PlanData.tallGrass("lower");
    var restoring =
        new State(lower, prior.claims(), prior.result(), Optional.empty(), Optional.empty());
    var release = compare(Map.of(P, restoring));
    assertEquals(
        List.of(new Position(1, 0, 1), P, R),
        release.rows().stream().map(row -> row.at()).toList());
    assertEquals("AE5001", release.findings().getFirst().code());
    assertEquals("amber.b", release.findings().getFirst().element());
    capture(lower, PlanData.tallGrass("upper"));
    dab("amber", 1, 1, "stone");
    var stranded = compare(Map.of());
    assertEquals(List.of(P, R), stranded.rows().stream().map(row -> row.at()).toList());
    assertEquals("AE5001", stranded.findings().getFirst().code());
  }

  /// Use the checked local design with synthetic applied evidence at the indicated positions.
  private ClaimPlan compare(Map<Position, State> applied) throws IOException {
    var views = OpenedWorld.readAll(root);
    var acting = views.getFirst();
    var local = Planner.readClaimDesign(acting, snapshot, registry);
    var index = new IndexView(false, IndexManifest.empty(), new TreeMap<>(), List.of());
    var projection =
        ClaimCoverage.project(
            views,
            acting,
            local,
            index,
            List.of(),
            applied,
            view -> Planner.readClaimDesign(view, snapshot, registry));
    return ClaimPlan.compare(projection, local, index);
  }

  /// A uniform chunk makes the recorded support and dependent visible in the same snapshot.
  private void capture(Content content) throws IOException {
    capture(
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0), List.of(content), List.of(new SnapshotChunk.Run(0, 4096))));
  }

  /// A column of two halves at P and R with air elsewhere.
  private void capture(Content lower, Content upper) throws IOException {
    capture(
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0),
            List.of(PlanData.AIR, lower, upper),
            List.of(
                new SnapshotChunk.Run(0, 273),
                new SnapshotChunk.Run(1, 1),
                new SnapshotChunk.Run(0, 255),
                new SnapshotChunk.Run(2, 1),
                new SnapshotChunk.Run(0, 3566))));
  }

  /// Store the exact captured bytes that both projection and composition will read.
  private void capture(SnapshotChunk chunk) throws IOException {
    var captured =
        new Snapshot(
            "minecraft:overworld", 0, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(chunk));
    snapshot = store(StoredKind.SNAPSHOT, captured.toBytes());
  }

  /// A support can cross the lower edge even when the dependent is wholly inside.
  @Test
  void checksActualSupportsOutsideBoundsAndRechecksSameSizeEdits() throws IOException {
    header("blue", 0, 2);
    dab("blue", 1, 2, "grass");
    var before = readClaims(Set.of(P));
    assertEquals(Set.of(R), before.keySet());
    assertEquals(List.of(P), before.get(R).getFirst().supports());
    var file = root.resolve("blue/dabs.ae");
    var time = Files.getLastModifiedTime(file);
    var size = Files.size(file);
    dab("blue", 1, 2, "stone");
    Files.setLastModifiedTime(file, time);
    assertEquals(size, Files.size(file));
    assertTrue(readClaims(Set.of(P)).isEmpty());
    dab("blue", 1, 2, "grass");
    assertEquals(before, readClaims(Set.of(P)));
  }

  /// A local conflict cannot remove a contender from the foreign design evidence.
  @Test
  void hiddenSettersAndBothHalvesSurviveLocalComposition() throws IOException {
    header("blue", 0, 2);
    dab("blue", 1, 2, "stone");
    Files.writeString(
        root.resolve("blue/pair.ae"),
        "cells blue.a { box = { min = [1,2,1] max = [1,3,1] } block = \"minecraft:tall_grass\" }");
    var rows = readClaims(Set.of(R));
    assertEquals(rows, readClaims(Set.of(P)));
    var upper = new Position(1, 3, 1);
    assertEquals(Set.of(R, upper), rows.keySet());
    assertEquals(
        List.of("blue.a", "blue.b"),
        rows.get(R).stream().map(claim -> claim.setter().name()).toList());
    assertEquals(List.of(R, upper), rows.get(upper).getFirst().unit());
    assertEquals(List.of(P), rows.get(R).getFirst().supports());
  }

  /// The upper half reaches a second assembly outside the support's widened bounds. Its contender
  /// must be collected even if that assembly's header was checked first.
  @Test
  void aDiscoveredUnitReachesAnotherAssembly() throws IOException {
    header("cyan", 0, 2);
    header("blue", 0, 3);
    Files.writeString(
        root.resolve("cyan/pair.ae"),
        "cells cyan.a { box = { min = [1,2,1] max = [1,3,1] } block = \"minecraft:tall_grass\" }");
    dab("blue", 1, 3, "stone");
    var rows = readClaims(Set.of(P));
    assertEquals(
        List.of("blue.b", "cyan.a"),
        rows.get(new Position(1, 3, 1)).stream().map(claim -> claim.setter().name()).toList());
  }

  /// A form spanning two chunks cannot establish absence in the captured chunk when the other
  /// column has no ground observation.
  @Test
  void unknownGroundInAnUncapturedColumnBlocksCoverage() throws IOException {
    var part = Part.of(BODY, "a", new BlockState("minecraft:stone", Map.of()));
    var columns = new Form.Columns(new Box(SUPPORT, OUTSIDE), part, List.of());
    var design = lower(columns);
    assertEquals(
        Set.of(Cause.UNKNOWN_GROUND),
        ((Lowered.Unresolved) design.input().lowered().getFirst()).causes());
    assertUncertain(design, "unknown_ground");
  }

  /// The missing cell can hold a dependent of the touched support, even when no setter survives.
  @Test
  void aGuardedLeverOutsideTheSnapshotCannotProveAbsence() throws IOException {
    var lever =
        Part.of(
            BODY, "a", new BlockState("minecraft:lever", Map.of("face", "wall", "facing", "east")));
    var guard = new Form.GuardedSolid(new Box(OUTSIDE, OUTSIDE), lever, List.of("minecraft:air"));
    var design = lower(guard);
    var composed = (Lowered.Composed) design.input().lowered().getFirst();
    assertTrue(composed.guardedFill().unknown());
    assertTrue(composed.cells().isEmpty());
    assertUncertain(design, "unknown_content");
  }

  /// A guard that sees an explicitly excluded block has a known empty result.
  @Test
  void aKnownSkippedGuardLeavesNoClaim() throws IOException {
    var part = Part.of(BODY, "a", new BlockState("minecraft:stone", Map.of()));
    var guard = new Form.GuardedSolid(new Box(SUPPORT, SUPPORT), part, List.of("minecraft:dirt"));
    var design = lower(guard);
    assertTrue(
        ClaimCoverage.read(
                OpenedWorld.readAll(root),
                "amber",
                Set.of(SUPPORT),
                view -> design.requireFresh(view))
            .isEmpty());
  }

  /// Lower the form against the single captured chunk at the edge of the assembly.
  private ClaimDesign lower(Form form) throws IOException {
    return lower(form, Conditions.NONE);
  }

  @Test
  void refusesUnrepresentableSupportDeclarationsAtSharedCapture() throws IOException {
    var part = Part.of(BODY, "a", new BlockState("minecraft:stone", Map.of()));
    var form = new Form.Solid(new Box(SUPPORT, SUPPORT), part);
    var condition =
        new Conditions.Support(
            "test.dabs",
            "pin",
            BODY.name().text(),
            Direction.DOWN,
            new java.util.TreeSet<>(Set.of("stone")),
            false);
    var design = lower(form, new Conditions(List.of(), List.of(condition)));
    var refusal =
        assertThrows(
            ClaimDesign.Refusal.class,
            () ->
                ClaimCoverage.read(
                    OpenedWorld.readAll(root), "amber", Set.of(SUPPORT), view -> design));
    for (var detail :
        List.of("AE4407", "blue/pin.ae", "test.dabs", "pin", BODY.name().text(), "stone")) {
      assertTrue(refusal.getMessage().contains(detail));
    }
  }

  @Test
  void capturesOnlyApplicableConditionsWithoutComponentNames() throws IOException {
    var part = Part.of(BODY, "a", new BlockState("minecraft:grass", Map.of()));
    var at = new Position(15, 2, 1);
    var form = new Form.Solid(new Box(at, at), part);
    var blocks = new java.util.TreeSet<>(Set.of("minecraft:stone", "minecraft:dirt"));
    var condition =
        new Conditions.Support(
            "test.dabs", "pin", BODY.name().text(), Direction.DOWN, blocks, true);
    var other =
        new Conditions.Support(
            "test.dabs", "other", BODY.name().text(), Direction.UP, blocks, false);
    var design = lower(form, new Conditions(List.of(), List.of(condition, other)));
    var rows =
        ClaimCoverage.read(OpenedWorld.readAll(root), "amber", Set.of(SUPPORT), view -> design);
    var claim = rows.get(at).getFirst();
    assertEquals(List.of(SUPPORT), claim.supports());
    assertEquals(
        List.of(
            SupportCondition.physical(Direction.DOWN),
            new SupportCondition(
                Direction.DOWN, false, List.of("minecraft:dirt", "minecraft:stone"), true, true)),
        claim.conditions());
  }

  /// Keep the component declarations alongside the lowered form for claim capture.
  private ClaimDesign lower(Form form, Conditions conditions) throws IOException {
    header("blue", 15, 0);
    var registration =
        new Registration(
            "pin",
            "test.dabs",
            List.of(),
            List.of(),
            List.of(),
            new Lowers.Forms(_ -> List.of(form)),
            new TreeMap<>(Map.of(BODY.name().text(), BODY)));
    var element =
        new Site.Extension(
            "pin", new Place.Position("blue/pin.ae", 1, 5), "test.dabs", "pin", Map.of(), Map.of());
    var views = OpenedWorld.readAll(root);
    var blue =
        views.stream().filter(view -> view.assembly().equals("blue")).findFirst().orElseThrow();
    var site =
        new Site(
            blue.dimension(), blue.bounds(), List.of(), List.of(element), List.of(), List.of());
    var stored = new CellPlanner.Stored(PlanData.airChunk(), PlanData.supported());
    var inputs =
        new Lowering.Inputs(
            site, stored.snapshot(), stored.registry(), Map.of(), Map.of(), Map.of());
    var lowered = Lowering.lower(List.of(registration), inputs);
    return new ClaimDesign(
        new CellPlanner.SiteInput(site, lowered),
        stored,
        FamilyDeclarations.NONE,
        conditions,
        Map.of());
  }

  /// Both the saved design check and the spatial projection must reject incomplete evidence.
  private void assertUncertain(ClaimDesign design, String cause) throws IOException {
    var views = OpenedWorld.readAll(root);
    var refused =
        assertThrows(
            ClaimDesign.Refusal.class,
            () ->
                ClaimCoverage.read(
                    views, "amber", Set.of(SUPPORT), view -> design.requireFresh(view)));
    assertTrue(refused.getMessage().contains("AE4407"));
    assertTrue(refused.getMessage().contains("blue/pin.ae"));
    assertTrue(refused.getMessage().contains(cause));
  }

  /// A unit cannot extend outside its assembly even when the claim itself lies inside.
  @Test
  void refusesUnitsThatLeaveTheBounds() throws IOException {
    header("blue", 0, 2);
    dab("blue", 1, 15, "tall_grass");
    var refused = assertThrows(ClaimDesign.Refusal.class, () -> readClaims(Set.of(R)));
    assertTrue(refused.getMessage().contains("AE4407"));
    assertTrue(refused.getMessage().contains("blue/dabs.ae"));
  }
}
