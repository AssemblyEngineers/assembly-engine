package org.assemblyengine.cli;

import static org.assemblyengine.cli.SolveGuardConformanceTest.check;
import static org.assemblyengine.cli.SolveGuardConformanceTest.guard;
import static org.assemblyengine.cli.SolveGuardConformanceTest.solve;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// Runs the proposed-view cases through a packaged solver, staged current inputs, acceptance and a
/// fresh editor compile. A second pass must see the same digest and the same contacts.
class ProposedViewConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path CASES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "solve-conditions", "cases.jsonl");
  @TempDir Path site;

  /// The independent fixture supplies the original contacts and the plan to copy.
  private static JsonNode row(String id) throws IOException {
    for (var line : Files.readAllLines(CASES)) {
      var row = JSON.readTree(line);
      if (row.path("id").asString().equals(id)) return row;
    }
    throw new AssertionError(id);
  }

  private static String line(JsonNode points) {
    return "[[0, 1, 0], ["
        + points.get(1).asInt()
        + ", 1, 0], ["
        + points.get(2).asInt()
        + ", 1, 0]]";
  }

  /// Leave the last candidate in a separate file so a move can change only the peer answer.
  private void lay(JsonNode fixture, String mode) throws IOException {
    PendingSolveSite.installStored(site);
    var jar = LinkSite.install(site, "test.proposed", "");
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{\"test.proposed\":\"" + jar.text() + "\"},\"libraries\":{}}");
    Files.writeString(
        site.resolve("site.ae"),
        """
        site town {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, 0, 0] max = [15, 15, 15] }
          uses = ["test.proposed"]
        }
        """);
    String kind =
        switch (mode) {
          case "reach" -> "wide";
          case "uncovered" -> "unknown";
          default -> "trace";
        };
    Files.writeString(
        site.resolve("lines.ae"),
        "plan guide { line = "
            + line(fixture.path("proposed"))
            + " }\n"
            + kind
            + " a { plan = guide on = b mode = "
            + mode
            + " radius = 0 line = "
            + line(fixture.path("a"))
            + " }\n"
            + kind
            + " b { radius = 0 line = [[3, 1, 0], [4, 1, 0], [5, 1, 0]] }\n");
    int start = mode.equals("reach") ? 6 : fixture.path("c").get(0).asInt();
    move(kind, start);
  }

  private void move(String kind, int start) throws IOException {
    Files.writeString(
        site.resolve("other.ae"),
        kind
            + " c { radius = 0 line = [["
            + start
            + ", 1, 0], ["
            + (start + 1)
            + ", 1, 0], ["
            + (start + 2)
            + ", 1, 0]] }\n");
  }

  /// The first job supplying a plan and the follower must both be in this guarded review.
  private List<JsonNode> preview() throws IOException {
    var result = solve(site, "--stale").getLast();
    assertEquals("finished", result.path("event").asString(), result::toString);
    var offers = result.path("review").valueStream().toList();
    offers.forEach(SolveGuardConformanceTest::guard);
    check(site, offers, JSON.createObjectNode(), true);
    return offers;
  }

  /// Commit only a complete review approved by the real host.
  private void accept(List<JsonNode> offers) throws IOException {
    var set = new ArrayList<StaleAcceptance.Offer>();
    for (var offer : offers) {
      var result = (ObjectNode) offer.deepCopy();
      var changes = (ArrayNode) result.path("edit").path("documentChanges");
      changes.remove(changes.size() - 1);
      set.add(new StaleAcceptance.Offer("fixture", result));
    }
    StaleAcceptance.commit(set);
  }

  private byte[] saved() throws IOException {
    return Files.readAllBytes(site.resolve("data/solved/a.answer"));
  }

  /// The context is the length-prefixed JSON after the magic and version of this envelope.
  private static ObjectNode context(byte[] bytes) throws IOException {
    var frame = ByteBuffer.wrap(bytes);
    int length = frame.getInt(9);
    return (ObjectNode) JSON.readTree(bytes, 13, length);
  }

  /// Check the wire answer independently of replay and of the solver's payload.
  private void verify(JsonNode fixture, int contacts) throws IOException {
    var result = new Engine(site).compileForEditor(LinkSite.inputs(site), Map.of());
    assertEquals(SolveState.CURRENT, SolveChanges.element(result, "a").solved().get("answer"));
    var binding = Engine.guardedBinding(result);
    var envelope = SolvedData.read(saved()).orElseThrow();
    assertTrue(envelope.currentInputs().isPresent());
    assertEquals(contacts, envelope.payload()[32]);
    assertEquals(1, envelope.payload()[33]);
    var replay = envelope.replayPeers(binding, "a");
    assertTrue(replay.matches());
    assertEquals(4, replay.comparisons());
    var questions = context(saved()).path("proposed").path("peerNeighborhoods").get(1);
    var first = questions.get(0);
    assertEquals("a", first.get(0).asString());
    assertEquals(contacts, first.get(3).size());
    int middle = fixture.path("proposed").get(1).asInt();
    int end = fixture.path("proposed").get(2).asInt();
    assertEquals(
        JSON.readTree("[[[0,1,0],[" + middle + ",1,0]],[[" + middle + ",1,0],[" + end + ",1,0]]]"),
        first.get(2));
    var second = questions.get(1);
    assertEquals("b", second.get(0).asString());
    assertEquals("a", second.get(3).get(0).get(0).asString());
    assertEquals(
        HexFormat.of().formatHex(binding.ownDigests().apply("a")),
        second.get(3).get(0).get(1).asString());
  }

  @Test
  void movedAndNewContactsUseTheStagedPlanAndSettleOnTheNextPass() throws IOException {
    for (var id : List.of("moved-contact", "new-contact")) {
      site = Files.createDirectory(site.resolve(id));
      var fixture = row(id);
      lay(fixture, "normal");
      var offers = preview();
      assertEquals(4, offers.size());
      accept(offers);
      verify(fixture, fixture.path("observed").size());
      var next = solve(site, "a", "--component", "test.proposed", "--solver", "answer").getLast();
      assertEquals("finished", next.path("event").asString(), next::toString);
      var offer = next.path("result");
      guard(offer);
      check(site, List.of(offer), JSON.createObjectNode(), true);
      accept(List.of(offer));
      verify(fixture, fixture.path("observed").size());
    }
  }

  @Test
  void anInterveningMoveRefusesTheWholeSetWithoutReplacingTheMovedFile() throws IOException {
    var fixture = row(row("changed-proposed-answer").path("site").asString());
    lay(fixture, "normal");
    var offers = preview();
    move("trace", 8);
    check(site, offers, JSON.createObjectNode(), false);
    assertFalse(Files.exists(site.resolve("data/solved/a.answer")));
    assertFalse(Files.exists(site.resolve("data/solved/guide.answer")));
    assertTrue(Files.readString(site.resolve("other.ae")).contains("[8, 1, 0]"));
  }

  @Test
  void onlyTheProposedPeerAnswerChangesAfterAnUnrelatedMove() throws IOException {
    lay(row("new-contact"), "normal");
    accept(preview());
    var bytes = saved();
    var offer =
        solve(site, "a", "--component", "test.proposed", "--solver", "answer")
            .getLast()
            .path("result");
    guard(offer);
    check(site, List.of(offer), JSON.createObjectNode(), true);
    move("trace", 8);
    var refusal = check(site, List.of(offer), JSON.createObjectNode(), false);
    assertTrue(
        refusal.path("reason").asString().contains("proposed answers changed for a"),
        refusal::toString);
    assertArrayEquals(bytes, saved());
    var current = new Engine(site).compileForEditor(LinkSite.inputs(site), Map.of());
    assertEquals(SolveState.STALE, SolveChanges.element(current, "a").solved().get("answer"));
  }

  @Test
  void differentAndMissingEditsAndChangedOriginalAnswersLeaveNoOffer() throws IOException {
    var fixture = row(row("different-edit").path("site").asString());
    for (var mode : List.of("different", "omit", "both", "conflict", "add")) {
      site = Files.createDirectory(site.resolve(mode));
      lay(fixture, mode);
      var last = solve(site, "--stale").getLast();
      assertEquals("refused", last.path("event").asString(), last::toString);
      assertEquals("a", last.path("findings").get(0).path("name").asString(), last::toString);
      assertEquals("failed", last.path("result").path("outcome").asString(), last::toString);
      var message = last.path("result").path("report").path("summary").asString();
      String reason =
          switch (mode) {
            case "different", "omit" -> "exact proposed member edit";
            case "add" -> "asked for peers";
            case "both" -> "stale";
            default -> "changed";
          };
      assertTrue(message.contains(reason), last::toString);
      assertTrue(last.path("review").isMissingNode(), last::toString);
      assertFalse(Files.exists(site.resolve("data/solved/a.answer")));
      assertFalse(Files.exists(site.resolve("data/solved/guide.answer")));
    }
  }

  @Test
  void eachReturnedTargetRetainsItsOwnProposedOriginInBothDirections() throws IOException {
    lay(row("new-contact"), "origins");
    accept(preview());
    var links = context(saved()).path("proposed").path("links").get(1);
    var parents = new ArrayList<String>();
    for (var question : links) {
      if (!question.get(1).get(0).asString().equals("a")) continue;
      var origin = question.get(2);
      parents.add(origin.isNull() ? "direct" : origin.get(3).asString());
      if (question.get(0).asString().equals("incoming")) assertTrue(question.get(8).isEmpty());
    }
    assertEquals(List.of("direct", "b", "c", "direct", "b", "c"), parents);
    var result = new Engine(site).compileForEditor(LinkSite.inputs(site), Map.of());
    assertEquals(SolveState.CURRENT, SolveChanges.element(result, "a").solved().get("answer"));
  }

  @Test
  void identicalPeerNamesKeepTheirSeparateAuthorityAndDesignQuestions() throws IOException {
    var fixture = row("new-contact");
    lay(fixture, "separate");
    accept(preview());
    var context = context(saved());
    assertTrue(context.has("peersNear"));
    assertTrue(context.has("links"));
    assertTrue(context.path("proposed").has("links"));
    var proposed = (ObjectNode) context.path("proposed");
    var corrupted = proposed.deepCopy();
    corrupted.put("unknown", 42);
    var bad = context.deepCopy();
    bad.set("proposed", corrupted);
    assertTrue(
        SolvedData.read(Engine.solvedEnvelope(JSON.writeValueAsBytes(bad), new byte[0])).isEmpty());
    proposed.remove("peerNeighborhoods");
    var damaged = Engine.solvedEnvelope(JSON.writeValueAsBytes(context), new byte[0]);
    assertTrue(SolvedData.read(damaged).isEmpty());
  }

  @Test
  void editedReachAndAnUncoveredReferenceBothBringInTheDistantCandidate() throws IOException {
    for (var mode : List.of("reach", "uncovered")) {
      site = Files.createDirectory(site.resolve(mode));
      var fixture = row("moved-contact");
      lay(fixture, mode);
      accept(preview());
      var envelope = SolvedData.read(saved()).orElseThrow();
      assertEquals(2, envelope.payload()[32]);
      var boxes = context(saved()).path("proposed").path("peerNeighborhoods").get(1).get(0).get(2);
      assertEquals(mode.equals("uncovered"), boxes.isNull());
    }
  }
}
