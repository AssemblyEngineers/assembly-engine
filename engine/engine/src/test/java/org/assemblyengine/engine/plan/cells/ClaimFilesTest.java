package org.assemblyengine.engine.plan.cells;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.ChunkRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Contribution;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.HistoryRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.PlanRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Result;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.SupportCondition;
import org.assemblyengine.engine.plan.cells.ClaimFiles.Identity;
import org.assemblyengine.engine.plan.compose.Composition.Setter;
import org.assemblyengine.engine.plan.compose.Lowered.Standing;
import org.assemblyengine.engine.plan.compose.PlanCell.Owner;
import org.assemblyengine.engine.plan.compose.PlanCell.Role;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry.Direction;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/// The first apply fixes all three byte sequences, including nulls and the receipt's role subset.
class ClaimFilesTest {
  private static final Identity WORLD =
      new Identity("hall", "minecraft:overworld", List.of("shared_claims"));
  private static final Map<String, Role> ROLES =
      Map.of(
          "test:soil", new Role("test:soil", "earth", false),
          "test:body", new Role("test:body", "body", false));
  private static final Position P = new Position(1, 1, 1);
  private static final String FIRST = "r-000000000001";
  private static List<String> files;

  @BeforeAll
  static void fixture() throws IOException {
    files =
        Files.readAllLines(
            Path.of(System.getProperty("assembly.fixtureRoot"), "shared-claims", "first.jsonl"));
  }

  @Test
  void readsAndWritesTheFirstApplyExactly() {
    var plan = plan(files.get(0));
    var receipt = receipt(files.get(1));
    var chunk = chunk(files.get(2));
    assertEquals(
        "blue.b", plan.getFirst().intended().orElseThrow().owner().orElseThrow().element());
    assertEquals("amber.a", chunk.getFirst().state().result().owner().orElseThrow().element());
    assertEquals(Optional.of(FIRST), chunk.getFirst().state().claims().getFirst().source());
    assertEquals(Optional.of(chunk.getFirst().state()), receipt.getFirst().after());
    assertArrayEquals(bytes(0), ClaimFiles.writePlan(WORLD, "amber", ROLES, plan));
    assertArrayEquals(bytes(1), ClaimFiles.writeReceipt(WORLD, "amber", ROLES, receipt));
    assertArrayEquals(bytes(2), ClaimFiles.writeChunk(WORLD, ROLES, chunk));
  }

  /// The same state can occur on opposite sides of different rows with a different self position.
  @Test
  void assignsReceiptLocalIdsInFirstUseOrderAndExpandsEachSingletonAtItsOwnCell() {
    var first = files.get(1);
    var next =
        first.replace(FIRST, "r-000000000002").replace("minecraft:dirt", "minecraft:grass_block");
    var before = receipt(first).getFirst().after();
    var after = receipt(next).getFirst().after();
    var other = receipt(first.replace("[1,1,1,0,1]", "[2,1,1,0,1]")).getFirst();
    var rows = List.of(new HistoryRow(P, before, after), other);
    var encoded = ClaimFiles.writeReceipt(WORLD, "amber", ROLES, rows);
    var state = firstState(first);
    var expected =
        first
            .replace("[1,1,1,0,1]", "[1,1,1,1,2],[2,1,1,0,1]")
            .replace(state, state + "," + firstState(next));
    assertArrayEquals(expected.getBytes(UTF_8), encoded);
    assertEquals(rows, receipt(expected));
    assertArrayEquals(encoded, ClaimFiles.writeReceipt(WORLD, "amber", ROLES, rows));
    var inverse = ClaimFiles.readForRecovery(WORLD, "amber", ROLES, encoded).inverse(Set.of());
    var reversed = ClaimFiles.writeReceipt(WORLD, "amber", inverse.roles(), inverse.rows());
    assertEquals(
        List.of(rows.getFirst().reversed(), other.reversed()),
        receipt(new String(reversed, UTF_8)));
    var empty =
        first
            .replace("[1,1,1,0,1]", "")
            .replace(state, "")
            .replace("\"test:soil\":{\"class\":\"earth\",\"scoped\":false}", "");
    assertArrayEquals(
        empty.getBytes(UTF_8), ClaimFiles.writeReceipt(WORLD, "amber", ROLES, List.of()));
    assertEquals(List.of(), receipt(empty));
  }

  @Test
  void decodesEachEntryOncePerReceiptAcrossBothSides() {
    var first = files.get(1);
    var state = firstState(first);
    var text =
        first
            .replace("[1,1,1,0,1]", "[1,1,1,0,1],[2,1,1,1,2],[3,1,1,2,1],[4,1,1,1,0]")
            .replace(state, state + "," + state.replace(FIRST, "r-000000000002"));
    var accepted = (ReadResult.Accepted) CanonicalJson.read(text.getBytes(UTF_8));
    var root = Tree.of(accepted.value(), Cause.INVALID_MEMBERS, "claims.json");
    var decoded = new ArrayList<Position>();
    var json = new ClaimJson(ROLES);
    for (int read = 0; read < 2; read++) {
      decoded.clear();
      var rows =
          PackedReceiptRows.read(
              root,
              (node, at) -> {
                decoded.add(at);
                return json.readPackedState(node, at);
              });
      assertEquals(List.of(P, new Position(2, 1, 1)), decoded);
      assertArrayEquals(text.getBytes(UTF_8), ClaimFiles.writeReceipt(WORLD, "amber", ROLES, rows));
    }
  }

  /// Sharing a table entry cannot extend a multi-cell unit beyond its listed positions.
  @Test
  void keepsAbsoluteUnitsAndChecksMembershipAtEveryUse() {
    var text =
        files
            .get(1)
            .replace("[1,1,1,0,1]", "[1,1,1,0,1],[2,1,1,0,1]")
            .replace("\"unit\":null", "\"unit\":[[1,1,1],[2,1,1]]");
    var rows = receipt(text);
    assertArrayEquals(text.getBytes(UTF_8), ClaimFiles.writeReceipt(WORLD, "amber", ROLES, rows));
    assertEquals(rows.getFirst().after(), rows.getLast().after());
    refuses(() -> receipt(text.replace("[2,1,1,0,1]", "[3,1,1,0,1]")));
    refuses(() -> receipt(text.replace("[[1,1,1],[2,1,1]]", "[[2,1,1],[1,1,1]]")));
  }

  @Test
  void expandsOnlySingletonsInAMixedState() {
    var base = receipt(files.get(1)).getFirst().after().orElseThrow();
    var second = new Position(2, 1, 1);
    var owner = new Owner("amber.b", ROLES.get("test:body"));
    var setter =
        new Setter(
            owner.element(), base.result().content(), Optional.of(owner), Standing.STRUCTURE);
    var absolute =
        new Contribution(
            setter, List.of(P, second), List.of(), Optional.of(FIRST), Optional.empty());
    var result = new Result(setter.content(), Optional.of(owner), List.of());
    var state =
        new State(
            base.original(),
            List.of(base.claims().getFirst(), absolute),
            result,
            Optional.empty(),
            Optional.empty());
    var first = new HistoryRow(P, Optional.empty(), Optional.of(state));
    var text =
        new String(ClaimFiles.writeReceipt(WORLD, "amber", ROLES, List.of(first)), UTF_8)
            .replace("[1,1,1,0,1]", "[1,1,1,0,1],[2,1,1,1,0]");
    var rows = receipt(text);
    var claims = rows.getLast().before().orElseThrow().claims();
    assertEquals(List.of(second), claims.getFirst().unit());
    assertEquals(absolute, claims.getLast());
    assertArrayEquals(text.getBytes(UTF_8), ClaimFiles.writeReceipt(WORLD, "amber", ROLES, rows));
    refuses(() -> receipt(text.replace("[2,1,1,1,0]", "[3,1,1,1,0]")));
  }

  /// Each mutation leaves the surrounding evidence intact to exercise the packed reader.
  @Test
  void rejectsMalformedPackedRowsAndNoncanonicalTables() {
    var text = files.get(1);
    var tuple = "[1,1,1,0,1]";
    for (var bad :
        List.of(
            "[1,1,1,0]",
            "[1,1,1,0,1,0]",
            "[1,1,null,0,1]",
            "[1,1,1,0,true]",
            "[1,1,1,-1,1]",
            "[1,1,1,0,2]",
            "[1,1,1,0,4294967297]",
            "[1,1,1,0,0]",
            "[1,1,1,1,1]",
            "[1,1,1,0,1],[1,1,1,1,0]",
            "[1,1,1,0,1],[0,1,1,0,1]",
            "{\"after\":null,\"at\":[1,1,1],\"before\":null}")) {
      refuses(() -> receipt(text.replace(tuple, bad)));
    }
    var state = firstState(text);
    var two = text.replace(state, state + "," + state.replace(FIRST, "r-000000000002"));
    refuses(() -> receipt(two));
    refuses(() -> receipt(two.replace(tuple, "[1,1,1,2,1]")));
    refuses(() -> receipt(text.replace(state, state + "," + state).replace(tuple, "[1,1,1,1,2]")));
    refuses(() -> receipt(text.replace("\"unit\":null", "\"unit\":[[1,1,1]]")));
    refuses(() -> receipt(text.replace("\"unit\":null", "\"unit\":[]")));
    refuses(() -> receipt(text.replace("\"states\":[" + state + "],", "")));
    refuses(() -> receipt(text.replace(state, "null")));
    refuses(() -> receipt(text.replace("\"source\":\"" + FIRST + "\"", "\"source\":null")));
    refuses(() -> chunk(files.get(2).replace("\"unit\":[[1,1,1]]", "\"unit\":null")));
  }

  @Test
  void packsPlanTablesIndependentlyAndExpandsSingletonsAtEachUse() {
    var text = files.getFirst();
    var tuple = "[1,1,1,0,1,1]";
    var comparison = text.substring(text.indexOf("{\"design\""), text.indexOf("],\"dimension\""));
    var repeated =
        text.replace(tuple, tuple + ",[2,1,1,0,1,1],[1,1,1,1,1,2]")
            .replace(
                comparison, comparison + "," + comparison.replace("\"stage\":0", "\"stage\":1"));
    var rows = plan(repeated);
    assertEquals(3, rows.size());
    var other = rows.get(1);
    var q = new Position(2, 1, 1);
    assertEquals(List.of(q), other.design().getFirst().unit());
    assertEquals(List.of(q), other.after().orElseThrow().claims().getFirst().unit());
    assertEquals(rows.getFirst().after(), rows.getLast().before());
    assertArrayEquals(repeated.getBytes(UTF_8), ClaimFiles.writePlan(WORLD, "amber", ROLES, rows));
    refuses(() ->
        plan(repeated.replace("[1,1,1,1,1,2]", "[2,1,1,1,1,2]").replace("[2,1,1,0,1,1],", "")));
    refuses(() -> plan(repeated.replaceFirst("\"stage\":0", "\"stage\":2")));
    refuses(() -> plan(repeated.replace("[1,1,1,1,1,2]", "[1,1,1,1,1,1]")));
  }

  @Test
  void rejectsMalformedPlanTuplesAndNoncanonicalTables() {
    var text = files.getFirst();
    var tuple = "[1,1,1,0,1,1]";
    for (var bad :
        List.of(
            "[1,1,1,0,1]",
            "[1,1,1,0,1,1,0]",
            "[1,1,null,0,1,1]",
            "[1,1,1,0,true,1]",
            "[1,1,1,-1,1,1]",
            "[1,1,1,0,2,1]",
            "[1,1,1,0,4294967297,1]",
            "[1,1,1,0,1,0]",
            "[1,1,1,0,1,-1]",
            "[1,1,1,0,1,2]",
            "[1,1,1,0,1,4294967297]",
            "[1,1,1,1,1,1]",
            "[1,1,1,0,1,1],[1,1,1,0,1,1]",
            "[1,1,1,0,1,1],[0,1,1,0,1,1]",
            "{\"at\":[1,1,1]}")) {
      refuses(() -> plan(text.replace(tuple, bad)));
    }
    var comparison = text.substring(text.indexOf("{\"design\""), text.indexOf("],\"dimension\""));
    var state = firstState(text);
    for (var entry : List.of(comparison, state)) {
      var two =
          text.replace(
              entry, entry + "," + entry.replace("minecraft:dirt", "minecraft:grass_block"));
      refuses(() -> plan(two));
      refuses(
          () -> plan(two.replace(tuple, entry.equals(state) ? "[1,1,1,0,2,1]" : "[1,1,1,0,1,2]")));
      refuses(() -> plan(text.replace(entry, entry + "," + entry)));
      refuses(() -> plan(text.replace(entry, "null")));
      refuses(
          () -> plan(text.replace(entry, entry.replace("\"unit\":null", "\"unit\":[[1,1,1]]"))));
      refuses(() ->
          plan(
              text.replace(entry, entry.replace("\"unit\":null", "\"unit\":[[1,1,1],[2,1,1]]"))
                  .replace(tuple, tuple + ",[3,1,1,0,1,1]")));
    }
    refuses(() -> plan(text.replace(tuple, "")));
    refuses(() -> plan(text.replace("\"comparisons\":", "\"unused\":")));
    refuses(() -> plan(text.replace("\"states\":", "\"unused\":")));
    refuses(() -> plan(text.replace("\"stage\":0", "\"before\":null,\"stage\":0")));
    refuses(() -> plan(text.replace("\"rows\":[", "\"rows\": [")));
    refuses(() -> plan(text + "\n"));
  }

  @Test
  void keepsEmptyLookupsAndRequiresEmptyTablesForAnEmptyPlan() {
    var empty =
        "{\"assembly\":\"amber\",\"comparisons\":[],\"dimension\":\"minecraft:overworld\","
            + "\"features\":[\"shared_claims\"],\"format\":2,\"rows\":[],\"states\":[],\"world\":\"hall\"}";
    assertEquals(List.of(), plan(empty));
    assertArrayEquals(
        empty.getBytes(UTF_8), ClaimFiles.writePlan(WORLD, "amber", ROLES, List.of()));
    var reads =
        empty
            .replace(
                "\"comparisons\":[]",
                "\"comparisons\":[{\"design\":[],\"intended\":null,\"stage\":0,\"yields\":[]}]")
            .replace("\"rows\":[]", "\"rows\":[[1,1,1,0,0,1],[2,1,1,0,0,1]]");
    assertEquals(2, plan(reads).size());
    assertArrayEquals(
        reads.getBytes(UTF_8), ClaimFiles.writePlan(WORLD, "amber", ROLES, plan(reads)));
  }

  private static String firstState(String receipt) {
    return receipt.substring(receipt.indexOf("{\"claims\""), receipt.indexOf("],\"world\""));
  }

  /// A rule can refer to the same support as a physical requirement.
  @Test
  void preservesConditionsAcrossAllThreeFilesAndRejectsTampering() {
    var base = plan(files.get(0)).getFirst().after().orElseThrow();
    var setter = base.claims().getFirst().setter();
    var conditions =
        List.of(
            SupportCondition.physical(Direction.DOWN),
            new SupportCondition(
                Direction.DOWN, false, List.of("minecraft:dirt", "minecraft:stone"), true, true));
    var supports = List.of(new Position(1, 0, 1));
    var design =
        new Contribution(
            setter, List.of(P), supports, Optional.empty(), Optional.empty(), conditions);
    var applied =
        new Contribution(
            setter, List.of(P), supports, Optional.of(FIRST), Optional.empty(), conditions);
    var proposed =
        new State(
            base.original(), List.of(design), base.result(), Optional.empty(), Optional.empty());
    var recorded =
        new State(
            base.original(), List.of(applied), base.result(), Optional.empty(), Optional.empty());
    var plans =
        List.of(
            new PlanRow(
                P,
                0,
                List.of(design),
                Optional.of(base.result()),
                List.of(),
                Optional.empty(),
                Optional.of(proposed)));
    var receipts = List.of(new HistoryRow(P, Optional.empty(), Optional.of(recorded)));
    var chunks = List.of(new ChunkRow(P, recorded));
    var planBytes = ClaimFiles.writePlan(WORLD, "amber", ROLES, plans);
    var receiptBytes = ClaimFiles.writeReceipt(WORLD, "amber", ROLES, receipts);
    var chunkBytes = ClaimFiles.writeChunk(WORLD, ROLES, chunks);
    var text = new String(receiptBytes, UTF_8);
    assertEquals(plans, plan(new String(planBytes, UTF_8)));
    assertEquals(receipts, receipt(text));
    var repeated = text.replace("[1,1,1,0,1]", "[1,1,1,0,1],[2,1,1,0,1]");
    var failure = assertThrows(Abort.class, () -> receipt(repeated));
    assertTrue(failure.refusal().reason().contains("/rows/1"));
    assertTrue(failure.refusal().reason().contains("Support conditions differ"));
    assertEquals(chunks, chunk(new String(chunkBytes, UTF_8)));
    assertArrayEquals(receiptBytes, ClaimFiles.writeReceipt(WORLD, "amber", ROLES, receipt(text)));
    for (var bad :
        List.of(
            text.replace("\"side\":\"down\"", "\"side\":\"up\""),
            text.replace("\"side\":\"down\"", "\"side\":\"DOWN\""),
            text.replace("\"sturdy\":true", "\"sturdy\":1"),
            text.replace("\"same_owner\":true,", ""),
            text.replace("\"same_owner\":false", "\"same_owner\":true"),
            text.replace("minecraft:dirt", "minecraft:stone"),
            text.replace("minecraft:dirt", "invalid"),
            text.replaceFirst(
                "\"conditions\":\\[(\\{[^}]+\\}),(\\{[^}]+\\})\\]", "\"conditions\":[$2,$1]"),
            text.replace("\"supports\":[[1,0,1]]", "\"supports\":[[1,0,1],[1,1,2]]"),
            text.replaceFirst("\"conditions\":\\[.*?\\}\\]", "\"conditions\":[]"))) {
      refuses(() -> receipt(bad));
    }
    var changed =
        new String(planBytes, UTF_8).replaceFirst("\"same_owner\":true", "\"same_owner\":false");
    refuses(() -> plan(changed));
  }

  /// Equal air content cannot make a clear win over a structure or give it a share.
  @Test
  void checksOwnerlessStandingAndShareEligibility() {
    var air = new Content.Plain("minecraft:air", Map.of());
    var clear =
        new Contribution(
            new Setter("amber.a", air, Optional.empty(), Standing.AIR),
            List.of(P),
            List.of(),
            Optional.of(FIRST),
            Optional.empty());
    var owner = new Owner("blue.b", ROLES.get("test:body"));
    var body =
        new Contribution(
            new Setter("blue.b", air, Optional.of(owner), Standing.STRUCTURE),
            List.of(P),
            List.of(),
            Optional.of(FIRST),
            Optional.empty());
    var claims = List.of(clear, body);
    ClaimJson.checkResult(claims, new Result(air, Optional.of(owner), List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> ClaimJson.checkResult(claims, new Result(air, Optional.empty(), List.of())));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ClaimJson.checkResult(claims, new Result(air, Optional.of(owner), List.of("amber.a"))));
  }

  @Test
  void rejectsIdenticalPropertylessOverlaysWithShares() {
    var content = new Content.Plain("test:tile", Map.of());
    assertThrows(IllegalArgumentException.class, () -> checkOverlayShares(content));
  }

  @Test
  void acceptsIdenticalBooleanOverlaysWithShares() {
    checkOverlayShares(new Content.Plain("test:tile", Map.of("lit", "false")));
  }

  /// A merge of identical overlays still requires a property that could be declared mergeable.
  private static void checkOverlayShares(Content content) {
    var role = new Role("test:cover", "overlay", false);
    var claims =
        List.of("amber.a", "blue.b").stream()
            .map(name -> {
              var owner = new Owner(name, role);
              var setter = new Setter(name, content, Optional.of(owner), Standing.STRUCTURE);
              return new Contribution(
                  setter, List.of(P), List.of(), Optional.of(FIRST), Optional.empty());
            })
            .toList();
    ClaimJson.checkResult(
        claims, new Result(content, claims.getFirst().setter().owner(), List.of("blue.b")));
  }

  @Test
  void rejectsUnknownMissingAndMismatchedIdentityAndNoncanonicalBytes() {
    var text = files.get(0);
    for (var bad :
        List.of(
            text + "\n",
            text.replace("\"format\":2", "\"format\":2,\"format\":2"),
            text.replace("\"format\":2", "\"format\":1"),
            text.replace("\"format\":2,", ""),
            text.replace("\"rows\":", "\"other\":0,\"rows\":"),
            text.replace("hall", "other"),
            text.replace("minecraft:overworld", "test:other"),
            text.replace("\"assembly\":\"amber\"", "\"assembly\":\"blue\""),
            text.replace("\"shared_claims\"", "\"published_values\",\"shared_claims\""),
            text.replace("\"shared_claims\"", "\"shared_claims\",\"shared_claims\""))) {
      refuses(() -> plan(bad));
    }
    refuses(() -> receipt(text));
    refuses(() -> chunk(files.get(1)));
    refuses(() -> plan(files.get(2)));
    assertThrows(IllegalArgumentException.class, () -> new Identity("hall", "test:dim", List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Identity("hall", "test:dim", List.of("shared_claims", "published_values")));
  }

  @Test
  void refusesInvalidContributionsAndStatesEvenWhenTheJsonIsCanonical() {
    var text = files.get(2);
    for (var bad :
        List.of(
            text.replace("\"legacy\":null,", ""),
            text.replace("\"refresh\":null", "\"refresh\":\"r-1\""),
            text.replace("\"legacy\":null", "\"legacy\":\"" + FIRST + "\""),
            text.replace("\"source\":\"" + FIRST + "\"", "\"source\":null"),
            text.replace("\"source\":\"" + FIRST + "\"", "\"source\":\"r-2\""),
            text.replace("amber.a", "a"),
            text.replace("amber/dabs.ae", "blue/dabs.ae"),
            text.replace("amber/dabs.ae", "amber/../dabs.ae"),
            text.replace("amber/dabs.ae", "amber/assembly.ae"),
            text.replace("amber/dabs.ae", "amber/data/dabs.ae"),
            text.replace("amber/dabs.ae", "amber/.hidden/dabs.ae"),
            text.replace("amber/dabs.ae", ".ae-world/libraries/abc/site.ae"),
            text.replace(
                "amber/dabs.ae", ".ae-world/libraries/" + "a".repeat(64) + "/data/site.ae"),
            text.replace(
                "amber/dabs.ae", ".ae-world/libraries/" + "a".repeat(64) + "/.hidden/site.ae"),
            text.replace("dabs.ae\",1,5", "dabs.ae\",0,5"),
            text.replace("dabs.ae\",1,5", "dabs.ae\",1,5,7"),
            text.replace("yielding_earth", "YIELDING_EARTH"),
            text.replace("\"role\":\"test:soil\"", "\"role\":null"),
            text.replace("\"supports\":[]", "\"supports\":[[0,0,0],[0,0,0]]"),
            text.replace("\"unit\":[[1,1,1]]", "\"unit\":[[1,2,1]]"),
            text.replace("\"unit\":[[1,1,1]]", "\"unit\":[[1,1,1],[1,0,1]]"),
            text.replace("\"co_owners\":[]", "\"co_owners\":[\"blue.b\"]"),
            text.replace("\"properties\":{}", "\"payload\":null,\"properties\":{}"),
            text.replace("\"properties\":{}", "\"properties\":{\"x\":false}"))) {
      refuses(() -> chunk(bad));
    }
  }

  @Test
  void keepsDesignPlacesRelativeToTheirAssemblyOrLockedLibrary() {
    var library = ".ae-world/libraries/" + "a".repeat(64) + "/";
    for (var path :
        List.of(
            library + "site.ae",
            library + "nested/dabs.ae",
            "amber/nested/assembly.ae",
            "amber/nested/data/dabs.ae",
            "amber/world.ae")) {
      var text = files.get(2).replace("amber/dabs.ae", path);
      assertArrayEquals(text.getBytes(UTF_8), ClaimFiles.writeChunk(WORLD, ROLES, chunk(text)));
    }
  }

  @Test
  void checksReceiptDeclarationsAgainstBothSidesAndTheCheckedTable() {
    var text = files.get(1);
    for (var bad :
        List.of(
            text.replace("\"roles\":", "\"unused\":"),
            text.replace("\"test:soil\":{\"class\":\"earth\",\"scoped\":false}", ""),
            text.replace(
                "\"roles\":{", "\"roles\":{\"test:body\":{\"class\":\"body\",\"scoped\":false},"),
            text.replace("\"earth\"", "\"body\""),
            text.replace("\"scoped\":false", "\"scoped\":true"),
            text.replace("\"scoped\":false", "\"running_water\":false,\"scoped\":false"),
            text.replace("\"scoped\":false", "\"running_water\":true,\"scoped\":false"))) {
      refuses(() -> receipt(bad));
    }
    var release = new HistoryRow(P, receipt(text).getFirst().after(), Optional.empty());
    var encoded = ClaimFiles.writeReceipt(WORLD, "amber", ROLES, List.of(release));
    assertEquals(List.of(release), receipt(new String(encoded, UTF_8)));
    refuses(() -> ClaimFiles.readReceipt(WORLD, "amber", Map.of(), encoded));
  }

  @Test
  void recoversNewRolesWithoutAPlanAndChecksExistingDeclarations() {
    var recovered = ClaimFiles.readForRecovery(WORLD, "amber", Map.of(), bytes(1));
    assertEquals(Map.of("test:soil", ROLES.get("test:soil")), recovered.roles());
    assertEquals(receipt(files.get(1)), recovered.rows());
    var wrong = Map.of("test:soil", new Role("test:soil", "earth", false, true));
    refuses(() -> ClaimFiles.readForRecovery(WORLD, "amber", wrong, bytes(1)));
  }

  @Test
  void keepsOwnerlessClaimsLegacyOwnersAndOptionalRoleFlags() {
    var air = new Content.Plain("minecraft:air", Map.of());
    var role = new Role("test:space", "envelope", true, true);
    var roles = Map.of(role.name(), role);
    var visible = new Result(air, Optional.of(new Owner("amber.a", role)), List.of());
    var legacy = new State(air, List.of(), visible, Optional.of(FIRST), Optional.empty());
    var clear =
        new Contribution(
            new Setter("amber.a", air, Optional.empty(), Standing.AIR),
            List.of(P),
            List.of(new Position(1, 0, 1)),
            Optional.of("r-000000000002"),
            Optional.empty());
    var updated =
        new State(
            air,
            List.of(clear),
            new Result(air, Optional.empty(), List.of()),
            Optional.empty(),
            clear.source());
    var rows = List.of(new HistoryRow(P, Optional.of(legacy), Optional.of(updated)));
    var identity =
        new Identity("hall", "minecraft:overworld", List.of("published_values", "shared_claims"));
    var encoded = ClaimFiles.writeReceipt(identity, "amber", roles, rows);
    assertEquals(rows, ClaimFiles.readReceipt(identity, "amber", roles, encoded));
    assertEquals(roles, ClaimFiles.readForRecovery(identity, "amber", Map.of(), encoded).roles());
    refuses(() -> ClaimFiles.readReceipt(WORLD, "amber", roles, encoded));
  }

  @Test
  void rejectsUnprovedForeignContributionsAndUnchangedReceiptRows() {
    var text = files.get(0);
    var foreign = text.replace("\"assembly\":\"amber\"", "\"assembly\":\"blue\"");
    refuses(() -> ClaimFiles.readPlan(WORLD, "blue", ROLES, foreign.getBytes(UTF_8)));
    refuses(() -> ClaimFiles.writePlan(WORLD, "blue", ROLES, plan(text)));
    var invented = text.replaceFirst("\"source\":null", "\"source\":\"" + FIRST + "\"");
    refuses(() -> plan(invented));
    var held = receipt(files.get(1)).getFirst().after();
    refuses(() ->
        ClaimFiles.writeReceipt(WORLD, "amber", ROLES, List.of(new HistoryRow(P, held, held))));
  }

  @Test
  void allowsRepeatedReadsByStageAndRejectsRepeatedChanges() {
    var change = plan(files.get(0)).getFirst();
    var read =
        new PlanRow(
            P, 1, List.of(), Optional.empty(), List.of(), Optional.empty(), Optional.empty());
    var later =
        new PlanRow(
            P, 1, change.design(), change.intended(), List.of(), change.before(), change.after());
    var rows = List.of(change, read);
    var bytes = ClaimFiles.writePlan(WORLD, "amber", ROLES, rows);
    assertEquals(rows, plan(new String(bytes, UTF_8)));
    for (var bad :
        List.of(List.of(read, change), List.of(change, change), List.of(change, later))) {
      refuses(() -> ClaimFiles.writePlan(WORLD, "amber", ROLES, bad));
    }
    var text = files.get(0);
    refuses(() -> plan(text.replace("\"stage\":0", "\"stage\":-1")));
    refuses(() ->
        plan(
            text.replace(
                "\"yields\":[]", "\"yields\":[[\"amber\",\"blue\"],[\"amber\",\"blue\"]]")));
    refuses(
        () -> plan(text.replace("\"yields\":[]", "\"yields\":[[\"amber\",\"blue\",\"cyan\"]]")));
    refuses(() -> plan(text.replace("\"source\":null", "\"source\":\"" + FIRST + "\"")));
  }

  @Test
  void rejectsChangesThatSplitAUnitBetweenStages() {
    var first = plan(files.get(0)).getFirst();
    var state = first.after().orElseThrow();
    var claim = state.claims().getFirst();
    var q = new Position(2, 1, 1);
    var paired =
        new Contribution(
            claim.setter(), List.of(P, q), claim.supports(), claim.source(), claim.place());
    var proposed =
        new State(
            state.original(), List.of(paired), state.result(), Optional.empty(), Optional.empty());
    var left =
        new PlanRow(
            P,
            0,
            List.of(paired),
            Optional.of(state.result()),
            List.of(),
            Optional.empty(),
            Optional.of(proposed));
    var right =
        new PlanRow(
            q,
            1,
            List.of(paired),
            Optional.of(state.result()),
            List.of(),
            Optional.empty(),
            Optional.of(proposed));
    refuses(() -> ClaimFiles.writePlan(WORLD, "amber", ROLES, List.of(left, right)));
    var together =
        new PlanRow(
            q, 0, right.design(), right.intended(), right.yields(), right.before(), right.after());
    var rows = List.of(left, together);
    var bytes = ClaimFiles.writePlan(WORLD, "amber", ROLES, rows);
    assertEquals(rows, plan(new String(bytes, UTF_8)));
    var text = new String(bytes, UTF_8);
    var comparison = text.substring(text.indexOf("{\"design\""), text.indexOf("],\"dimension\""));
    refuses(() ->
        plan(
            text.replace(
                    comparison, comparison + "," + comparison.replace("\"stage\":0", "\"stage\":1"))
                .replace("[2,1,1,0,1,1]", "[2,1,1,0,1,2]")));
  }

  @Test
  void permitsAnEmptyRefreshOnlyAsAProposedTransition() {
    var air = new Content.Plain("minecraft:air", Map.of());
    var visible =
        new Result(air, Optional.of(new Owner("amber.a", ROLES.get("test:soil"))), List.of());
    var legacy = new State(air, List.of(), visible, Optional.of(FIRST), Optional.empty());
    var empty =
        new State(
            air,
            List.of(),
            new Result(air, Optional.empty(), List.of()),
            Optional.empty(),
            Optional.empty());
    var row =
        new PlanRow(
            P, 0, List.of(), Optional.empty(), List.of(), Optional.of(legacy), Optional.of(empty));
    var encoded = ClaimFiles.writePlan(WORLD, "amber", ROLES, List.of(row));
    assertEquals(List.of(row), plan(new String(encoded, UTF_8)));
    var read =
        new PlanRow(
            P, 1, List.of(), Optional.empty(), List.of(), Optional.of(empty), Optional.of(empty));
    var repeated = List.of(row, read);
    assertEquals(
        repeated, plan(new String(ClaimFiles.writePlan(WORLD, "amber", ROLES, repeated), UTF_8)));
    refuses(() -> ClaimFiles.writePlan(WORLD, "amber", ROLES, List.of(read)));
    var invalid =
        new String(encoded, UTF_8).replace("[1,1,1,1,2,1]", "[1,1,1,1,2,1],[2,1,1,2,2,1]");
    refuses(() -> plan(invalid));
    refuses(() -> ClaimFiles.writePlan(WORLD, "blue", ROLES, List.of(row)));
    refuses(() -> ClaimFiles.writeChunk(WORLD, ROLES, List.of(new ChunkRow(P, empty))));
    refuses(() ->
        ClaimFiles.writePlan(
            WORLD,
            "amber",
            ROLES,
            List.of(
                new PlanRow(
                    P,
                    0,
                    List.of(),
                    Optional.empty(),
                    List.of(),
                    Optional.empty(),
                    Optional.of(empty)))));
  }

  @Test
  void keepsRefreshMarkersAndOrdersChunkRowsByLayerThenRowThenColumn() {
    var content = new Content.WithPayload("test:box", Map.of("open", "false"), "AQID");
    var result = new Result(content, Optional.empty(), List.of());
    var marker = new State(content, List.of(), result, Optional.empty(), Optional.of(FIRST));
    var rows =
        List.of(
            new ChunkRow(new Position(5, 0, 0), marker),
            new ChunkRow(new Position(0, 0, 1), marker),
            new ChunkRow(new Position(0, 1, 0), marker));
    var encoded = ClaimFiles.writeChunk(WORLD, ROLES, rows);
    assertEquals(rows, chunk(new String(encoded, UTF_8)));
    refuses(() -> ClaimFiles.writeChunk(WORLD, ROLES, rows.reversed()));
    refuses(() -> ClaimFiles.writeChunk(WORLD, ROLES, List.of(rows.getFirst(), rows.getFirst())));
    refuses(() ->
        chunk(
            new String(encoded, UTF_8)
                .replace("\"refresh\":\"" + FIRST + "\"", "\"refresh\":null")));
  }

  private static byte[] bytes(int index) {
    return files.get(index).getBytes(UTF_8);
  }

  private static List<PlanRow> plan(String text) {
    return ClaimFiles.readPlan(WORLD, "amber", ROLES, text.getBytes(UTF_8));
  }

  private static List<HistoryRow> receipt(String text) {
    return ClaimFiles.readReceipt(WORLD, "amber", ROLES, text.getBytes(UTF_8));
  }

  private static List<ChunkRow> chunk(String text) {
    return ClaimFiles.readChunk(WORLD, ROLES, text.getBytes(UTF_8));
  }

  private static void refuses(Runnable read) {
    try {
      read.run();
    } catch (IllegalArgumentException | Abort expected) {
      return;
    }
    throw new AssertionError("Accepted malformed evidence.");
  }
}
