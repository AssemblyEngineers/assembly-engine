package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.DesignChange;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.Element;
import org.assemblyengine.engine.editor.EditorResult.SolvedBinding;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.solve.DesignLinks;
import org.assemblyengine.engine.solve.PeerOrigin;
import org.assemblyengine.engine.solve.PeerQueries;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// Reads the fixture independently of the worker, then compares the encoded answers and replays.
class DesignLinksTest {
  private static final Path FIXTURE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "solve-conditions", "link-wire.jsonl");
  private static final String SOLVER = "test.line";
  private static final String COVER = "test.cover";
  private static final Place.Position AT = new Place.Position("design.ae", 1, 1);
  private static final Element MAIN = element("main", SOLVER, "line", Map.of());
  private static final Element UNDER = element("under", SOLVER, "line", Map.of());
  private static final Element OAK = cap("oak", 4, 9);
  private static final Element EAST =
      element(
          "east",
          COVER,
          "sleeve",
          Map.of(
              "on",
              new JsonString("main"),
              "from_at",
              numbers(8, 1, 0),
              "to_at",
              numbers(10, 1, 0)));
  private static final Map<String, List<String>> SCOPE =
      Map.of(SOLVER, List.of(COVER), COVER, List.of(), "test.other", List.of());

  @Test
  void aDefaultedStyleAffectsClearanceWithoutDependingOnOtherProfileMembers() {
    var before = profiles(null, 0, 3, 7);
    var peers = new PeerQueries(before, SOLVER, "main");
    var view =
        new DesignLinks.View(
            peers.ask("line").getFirst(), new PeerOrigin("peers", "line", JsonNull.NULL));
    var links = new DesignLinks(before, SOLVER, "main");
    var rows = links.outgoing(view, SOLVER, "profile", "style", List.of("height"));
    assertEquals(1, rows.size());
    assertTrue(rows.getFirst().defaulted());
    assertEquals("low", rows.getFirst().name());
    assertEquals(Map.of("height", new JsonInteger(0)), rows.getFirst().written());
    assertFalse(links.proposal(List.of()).orElseThrow().guarded());
    var saved = profilesSaved(before, peers, links);
    assertTrue(SolvedContext.matches(before, "main", "answer", saved));
    assertFalse(SolvedContext.matches(profiles(null, 1, 3, 7), "main", "answer", saved));
    assertTrue(SolvedContext.matches(profiles(null, 0, 3, 8), "main", "answer", saved));
    assertTrue(SolvedContext.matches(profiles(null, 0, 4, 7), "main", "answer", saved));
    assertFalse(
        SolvedContext.matches(profiles(new JsonString("low"), 0, 3, 7), "main", "answer", saved));

    links.requireOutgoing(view, SOLVER, "profile", "style", List.of("height"));
    var proposal = links.proposal(List.of()).orElseThrow();
    assertTrue(proposal.guarded());
    var changed = profiles(null, 1, 3, 7);
    assertThrows(IllegalArgumentException.class, () -> proposal.check(before, changed));
    var checked = proposal.check(before, before);
    assertThrows(
        IllegalArgumentException.class,
        () -> DesignLinks.check(checked.evidence(), changed, changed));
    assertThrows(
        IllegalArgumentException.class,
        () -> DesignLinks.check(checked.evidence(), before, changed));
  }

  @Test
  void anExplicitHistoryLookupObservesTheWholeTypeOnlyByName() {
    var written = new JsonString("low");
    var before = profiles(written, 0, 3, 7);
    var peers = new PeerQueries(before, SOLVER, "main");
    var view =
        new DesignLinks.View(
            peers.ask("line").getFirst(), new PeerOrigin("peers", "line", JsonNull.NULL));
    var links = new DesignLinks(before, SOLVER, "main");
    var rows = links.outgoing(view, SOLVER, "profile", "style", List.of("height"));
    var name = rows.getFirst().name();
    assertEquals("low", name);
    var accepted = before.ownDigests().apply(name);
    assertTrue(
        java.util.Arrays.equals(
            accepted,
            before.ownDigests().apply(peers.lookup("profile", name).orElseThrow().name())));
    var saved = profilesSaved(before, peers, links);
    var changed = profiles(written, 1, 3, 7);
    assertFalse(java.util.Arrays.equals(accepted, changed.ownDigests().apply(name)));
    assertFalse(SolvedContext.matches(changed, "main", "answer", saved));
    assertFalse(SolvedContext.matches(profiles(written, 0, 4, 7), "main", "answer", saved));
    assertTrue(SolvedContext.matches(profiles(written, 0, 3, 8), "main", "answer", saved));
    assertEquals(Set.of("under", "low"), saved.peerViewNames());
  }

  @Test
  void outgoingListsKeepOrderDuplicatesAndEmptyReferences() {
    var low = new JsonString("low");
    var spare = new JsonString("spare");
    var repeated = new JsonArray(List.of(spare, low, spare));
    var empty = new JsonArray(List.of());
    for (var input : List.of(repeated, empty)) {
      var before = profiles(input, 0, 3, 7);
      var peers = new PeerQueries(before, SOLVER, "main");
      var view =
          new DesignLinks.View(
              peers.ask("line").getFirst(), new PeerOrigin("peers", "line", JsonNull.NULL));
      var links = new DesignLinks(before, SOLVER, "main");
      var rows = links.outgoing(view, SOLVER, "profile", "style", List.of("height"));
      assertEquals(
          input.equals(empty) ? List.of() : List.of("spare", "low", "spare"),
          rows.stream().map(DesignLinks.Row::name).toList());
      assertEquals(
          input.equals(empty)
              ? List.of()
              : List.of(new JsonInteger(7), new JsonInteger(0), new JsonInteger(7)),
          rows.stream().map(row -> row.written().get("height")).toList());
      var saved = profilesSaved(before, peers, links);
      assertTrue(SolvedContext.matches(before, "main", "answer", saved));
      var next =
          input.equals(empty)
              ? new JsonArray(List.of(low))
              : new JsonArray(List.of(low, spare, spare));
      assertFalse(SolvedContext.matches(profiles(next, 0, 3, 7), "main", "answer", saved));
    }
  }

  /// Replay the saved answer alongside the queries that supplied its views.
  private static SolvedData.Envelope profilesSaved(
      SolvedBinding binding, PeerQueries peers, DesignLinks links) {
    var observed = new LinkedHashMap<>(peers.selections());
    observed.put("peers", peers.observation().orElseThrow());
    observed.put(
        "links",
        links
            .proposal(List.of())
            .orElseThrow()
            .check(binding, binding)
            .observation()
            .orElseThrow());
    return read(binding, "main", observed).orElseThrow();
  }

  /// The profile's own digest observes both members. The peer's digest stays fixed across edits to
  /// either profile, so only a projection or an explicit lookup detects a change.
  private static SolvedBinding profiles(
      @Nullable JsonValue style, int height, int corner, int spare) {
    var presentation =
        style instanceof JsonArray
            ? EditorResult.Presentation.EMPTY
            : new EditorResult.Presentation(
                Map.of(
                    "style",
                    new EditorResult.MemberPresentation(
                        new JsonObject(Map.of("default", new JsonString("low"))), Map.of())),
                List.of());
    var line =
        new EditorResult.Kind(
            SOLVER,
            "line",
            Map.of("style", style instanceof JsonArray ? "ELEMENTS" : "ELEMENT"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of("style"),
            Map.of(),
            Map.of(),
            Optional.of(Set.of()),
            Map.of(),
            presentation);
    var profile = kind(SOLVER, "profile", Map.of("height", "INTEGER", "corner", "INTEGER"), false);
    var under = element("under", SOLVER, "line", style == null ? Map.of() : Map.of("style", style));
    var low =
        element(
            "low",
            SOLVER,
            "profile",
            Map.of("height", new JsonInteger(height), "corner", new JsonInteger(corner)));
    var other = element("spare", SOLVER, "profile", Map.of("height", new JsonInteger(spare)));
    return new SolvedBinding(
        new EditorResult.Metadata(List.of(line, profile), Map.of(), List.of()),
        List.of(SOLVER),
        new EditorResult.SiteConstraints(new EditorResult.Box(0, 0, 0, 20, 20, 20), Map.of()),
        List.of(MAIN, under, low, other),
        List.of(),
        name -> {
          var digest = new byte[32];
          if (name.equals("low")) {
            digest[0] = (byte) height;
            digest[1] = (byte) corner;
          }
          if (name.equals("spare")) digest[0] = (byte) spare;
          return digest;
        },
        SCOPE,
        Set.of("main", "under", "low", "spare"));
  }

  @Test
  void everyGoldenAnswerIsReadableAndReplayedFromTheDesign() throws IOException {
    for (var row : fixtures().values()) {
      String id = text(row.get("id"));
      String target = text(row.get("target"));
      var binding = fixtureBinding(id);
      var saved = stored(row, binding);
      assertTrue(SolvedContext.matches(binding, target, "answer", saved), id);
      var question =
          (JsonArray)
              ((JsonArray) ((JsonArray) row.get("links")).elements().getLast())
                  .elements()
                  .getFirst();
      var items = question.elements();
      var subject = text(((JsonArray) items.get(1)).elements().getFirst());
      var asked = new DesignLinks(binding, SOLVER, target);
      asked.incoming(
          subject.equals("main") ? MAIN : UNDER,
          text(items.get(3)),
          text(items.get(4)),
          text(items.get(5)),
          ((JsonArray) items.get(6)).elements().stream().map(DesignLinksTest::text).toList());
      var checked = asked.proposal(List.of()).orElseThrow().check(binding, binding);
      assertEquals(row.get("links"), checked.observation().orElseThrow(), id);
    }
  }

  @Test
  void onlyChangesToTheProjectedMembersAndTheirDeclarationsMakeAnAnswerStale() throws IOException {
    var before = binding(List.of(MAIN, OAK));
    var stored = stored(fixtures().get("written"), before);
    assertTrue(
        SolvedContext.matches(binding(List.of(MAIN, cap("oak", 4, 11))), "main", "answer", stored));
    assertFalse(
        SolvedContext.matches(binding(List.of(MAIN, cap("oak", 3, 9))), "main", "answer", stored));
    assertFalse(
        SolvedContext.matches(
            binding(List.of(MAIN, OAK, cap("west", 4, 9))), "main", "answer", stored));
    assertFalse(SolvedContext.matches(binding(List.of(MAIN)), "main", "answer", stored));
    var narrowed =
        new SolvedBinding(
            before.metadata(),
            before.uses(),
            before.constraints(),
            before.elements(),
            List.of(),
            before.ownDigests(),
            Map.of(SOLVER, List.of()),
            before.names());
    assertFalse(SolvedContext.matches(narrowed, "main", "answer", stored));
    var explicit = stored(fixtures().get("defaulted"), fixtureBinding("defaulted"));
    assertFalse(
        SolvedContext.matches(binding(List.of(MAIN, OAK), true), "main", "answer", explicit));
  }

  @Test
  void anEmptyAnswerChangesWhenItsFirstMatchAppears() throws IOException {
    var empty = binding(List.of(MAIN));
    var saved = stored(fixtures().get("empty"), empty);
    assertTrue(SolvedContext.matches(empty, "main", "answer", saved));
    assertFalse(SolvedContext.matches(binding(List.of(MAIN, OAK)), "main", "answer", saved));
  }

  @Test
  void aPredictionMustIdentifyExactlyTheNewMatches() throws IOException {
    var before = binding(List.of(MAIN, OAK));
    var after = binding(List.of(MAIN, OAK, EAST));
    var questions = new DesignLinks(before, SOLVER, "main");
    var members = List.of("to_at", "from_at");
    assertTrue(questions.incoming(MAIN, COVER, "sleeve", "on", members).isEmpty());
    var edits = List.of(added(EAST));
    assertThrows(
        IllegalArgumentException.class,
        () -> questions.proposal(edits).orElseThrow().check(before, after));
    questions.predict(MAIN, COVER, "sleeve", "on", members, List.of("east"));
    var proposal = questions.proposal(edits).orElseThrow();
    var result = proposal.check(before, after);
    assertEquals(fixtures().get("added").get("links"), result.observation().orElseThrow());
    DesignLinks.check(result.evidence(), before, after);
    assertThrows(
        IllegalArgumentException.class, () -> DesignLinks.check(result.evidence(), after, after));
    assertThrows(
        IllegalArgumentException.class,
        () -> DesignLinks.check(result.evidence(), before, binding(List.of(MAIN, OAK))));
    var plus =
        binding(
            List.of(
                MAIN,
                OAK,
                EAST,
                element("west", COVER, "sleeve", Map.of("on", new JsonString("main")))));
    assertThrows(
        IllegalArgumentException.class, () -> DesignLinks.check(result.evidence(), before, plus));
    DesignLinks.checkFinal(result.evidence(), plus);
  }

  @Test
  void aKeyedCreationIsCheckedAgainInTheWholeSetWithoutSavingAQuestion() {
    var before = binding(List.of(MAIN));
    var left = cap("left", 4, 9);
    var right = cap("right", 10, 9);
    var after = binding(List.of(MAIN, left, right));
    var links = new DesignLinks(before, SOLVER, "main");
    links.requireUnlinked(
        MAIN, COVER, "cap", "on", new DesignLinks.Key("to", new JsonInteger(4)), "left");
    links.requireUnlinked(
        MAIN, COVER, "cap", "on", new DesignLinks.Key("to", new JsonInteger(10)), "right");
    var checked =
        links.proposal(List.of(added(left), added(right))).orElseThrow().check(before, after);
    assertTrue(checked.observation().isEmpty());
    DesignLinks.check(checked.evidence(), before, after);
    DesignLinks.checkFinal(
        checked.evidence(), binding(List.of(MAIN, left, right, cap("other", 3, 9))));
    var collision = binding(List.of(MAIN, left, right, cap("other", 10, 9)));
    assertThrows(
        IllegalArgumentException.class,
        () -> DesignLinks.checkFinal(checked.evidence(), collision));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            DesignLinks.check(
                checked.evidence(), binding(List.of(MAIN, cap("other", 10, 9))), collision));
    assertThrows(
        IllegalArgumentException.class, () -> DesignLinks.checkFinal(checked.evidence(), before));
  }

  @Test
  void choicesUseTheWholeNamespaceAndEarlierReservationsAndMustBeSpent() {
    var one = cap("one", 1, 9);
    var three = cap("three", 3, 9);
    var five = cap("five", 5, 9);
    var four = cap("four", 4, 9);
    var before = binding(List.of(MAIN, one, three));
    var after = binding(List.of(MAIN, one, three, five, four));
    var links = new DesignLinks(before, SOLVER, "main");
    assertEquals("five", links.firstUnused(List.of("one", "two", "three", "five", "four")));
    assertEquals("four", links.firstUnused(List.of("five", "four")));
    var checked =
        links.proposal(List.of(added(five), added(four))).orElseThrow().check(before, after);
    assertTrue(checked.observation().isEmpty());
    DesignLinks.check(checked.evidence(), before, after);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            DesignLinks.check(
                checked.evidence(),
                binding(List.of(MAIN, three)),
                binding(List.of(MAIN, three, five, four))));
    assertThrows(
        IllegalArgumentException.class, () -> DesignLinks.check(checked.evidence(), after, after));
    assertThrows(
        IllegalArgumentException.class,
        () -> links.proposal(List.of(added(five))).orElseThrow().check(before, after));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            links
                .proposal(List.of(added(five), added(four), added(one)))
                .orElseThrow()
                .check(before, after));
    assertThrows(
        IllegalArgumentException.class, () -> links.firstUnused(List.of("one", "two", "three")));
    assertThrows(IllegalArgumentException.class, () -> links.proposal(List.of()));
  }

  @Test
  void aSolverOutsideSiteUseCannotAskEvenAboutItsOwnKind() {
    var before = binding(List.of(MAIN, OAK));
    var unlisted =
        new SolvedBinding(
            before.metadata(),
            List.of(COVER),
            before.constraints(),
            before.elements(),
            before.settings(),
            before.ownDigests(),
            before.requires(),
            before.names());
    var links = new DesignLinks(unlisted, SOLVER, "main");
    assertThrows(
        IllegalArgumentException.class,
        () -> links.incoming(MAIN, SOLVER, "line", "source", List.of()));
    assertThrows(
        IllegalArgumentException.class, () -> links.incoming(MAIN, COVER, "cap", "on", List.of()));
  }

  @Test
  void inaccessibleKindsAndNonDesignMembersAreRefusedBeforeReading() {
    var links = new DesignLinks(binding(List.of(MAIN, OAK)), SOLVER, "main");
    assertThrows(
        IllegalArgumentException.class,
        () -> links.incoming(MAIN, "kernel", "cap", "on", List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> links.incoming(MAIN, "test.other", "cap", "on", List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> links.incoming(MAIN, COVER, "absent", "on", List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> links.incoming(MAIN, COVER, "cap", "width", List.of()));
    for (String field : List.of("solution", "kit", "digest", "missing")) {
      assertThrows(
          IllegalArgumentException.class,
          () -> links.incoming(MAIN, COVER, "cap", "on", List.of(field)));
    }
    assertThrows(
        IllegalArgumentException.class,
        () -> links.incoming(MAIN, COVER, "cap", "on", List.of("to", "to")));
  }

  @Test
  void retainedQuestionsMustBeStrictlyIncreasingEvenWhenBothAnswersMatch() {
    var before = binding(List.of(MAIN, OAK));
    var links = new DesignLinks(before, SOLVER, "main");
    links.incoming(MAIN, COVER, "sleeve", "on", List.of());
    links.incoming(MAIN, COVER, "cap", "on", List.of());
    var evidence = links.proposal(List.of()).orElseThrow().check(before, before).evidence();
    DesignLinks.check(evidence, before, before);
    var questions = ((JsonArray) evidence.members().get("questions")).elements();
    assertEquals(2, questions.size());
    for (var malformed :
        List.of(questions.reversed(), List.of(questions.getFirst(), questions.getFirst()))) {
      var fields = new LinkedHashMap<>(evidence.members());
      fields.put("questions", new JsonArray(malformed));
      var forged = new JsonObject(fields);
      assertThrows(IllegalArgumentException.class, () -> DesignLinks.checkBefore(forged, before));
      assertThrows(IllegalArgumentException.class, () -> DesignLinks.check(forged, before, before));
      assertThrows(IllegalArgumentException.class, () -> DesignLinks.checkFinal(forged, before));
    }
  }

  @Test
  void malformedAnswersAndUnknownOriginsAreInvalid() throws IOException {
    var examples = fixtures();
    var source = examples.get("written");
    var pair = ((JsonArray) source.get("links")).elements();
    var answer = ((JsonArray) pair.getLast()).elements().getFirst();
    var duplicate = new JsonArray(List.of(pair.getFirst(), new JsonArray(List.of(answer, answer))));
    var invalid = new ArrayList<JsonValue>();
    invalid.add(duplicate);
    invalid.add(new JsonArray(List.of(pair.getFirst(), new JsonArray(List.of()))));
    invalid.add(JsonNull.NULL);
    for (var answerPart : List.of("incoming", "written", "INTEGER", "main", "oak")) {
      var bytes = new String(CanonicalJson.write(source.get("links")), StandardCharsets.UTF_8);
      var changed = bytes.replace("\"" + answerPart + "\"", "false");
      invalid.add(
          ((ReadResult.Accepted) CanonicalJson.readValue(changed.getBytes(StandardCharsets.UTF_8)))
              .value());
    }
    var before = binding(List.of(MAIN, OAK));
    for (var part : invalid) {
      assertTrue(read(before, "main", Map.of("links", part)).isEmpty(), part.toString());
    }
    var peer = examples.get("peer");
    assertTrue(read(fixtureBinding("peer"), "under", Map.of("links", peer.get("links"))).isEmpty());
  }

  @Test
  void anEmptyAnswerStillIdentifiesTheSolverAcrossBothGraphs() {
    var before = binding(List.of(MAIN, OAK));
    var original = new PeerQueries(before, SOLVER, "main");
    original.names("line");
    var projected = new LinkedHashMap<String, JsonValue>();
    projected.put("solver", new JsonString("other.solver"));
    projected.put("target", new JsonString("main"));
    var empty =
        new JsonArray(
            List.of(new JsonString("line"), new JsonArray(List.of()), new JsonArray(List.of())));
    projected.put(
        "peersNear",
        new JsonArray(List.of(new JsonString("other.solver"), new JsonArray(List.of(empty)))));
    var fields = new LinkedHashMap<>(original.selections());
    fields.put("proposed", new JsonObject(projected));
    assertTrue(read(before, "main", fields).isEmpty());
    projected.put("solver", new JsonString(SOLVER));
    projected.put(
        "peersNear", new JsonArray(List.of(new JsonString(SOLVER), new JsonArray(List.of(empty)))));
    fields.put("proposed", new JsonObject(projected));
    assertTrue(read(before, "main", fields).isPresent());
  }

  private static Map<String, Map<String, JsonValue>> fixtures() throws IOException {
    var result = new LinkedHashMap<String, Map<String, JsonValue>>();
    for (var line : Files.readAllLines(FIXTURE)) {
      var row =
          (JsonObject)
              ((ReadResult.Accepted) CanonicalJson.readValue(line.getBytes(StandardCharsets.UTF_8)))
                  .value();
      result.put(text(row.members().get("id")), row.members());
    }
    assertEquals(Set.of("written", "added", "empty", "peer", "defaulted", "list"), result.keySet());
    return result;
  }

  private static SolvedData.Envelope stored(Map<String, JsonValue> row, SolvedBinding binding) {
    var observed = new LinkedHashMap<String, JsonValue>();
    observed.put("links", row.get("links"));
    if (row.containsKey("peers")) observed.put("peers", row.get("peers"));
    return read(binding, text(row.get("target")), observed).orElseThrow();
  }

  private static Optional<SolvedData.Envelope> read(
      SolvedBinding binding, String target, Map<String, JsonValue> observed) {
    var context =
        SolvedContext.of(
            binding,
            target,
            "answer",
            new JsonObject(observed),
            EditorResult.ProtectionsRead.NOT_ASKED);
    return SolvedData.read(SolvedData.write(context, new byte[0]));
  }

  private static SolvedBinding fixtureBinding(String id) {
    return switch (id) {
      case "written" -> binding(List.of(MAIN, OAK));
      case "added" -> binding(List.of(MAIN, EAST));
      case "empty" -> binding(List.of(MAIN));
      case "peer" -> binding(List.of(MAIN, OAK, UNDER));
      case "defaulted" -> binding(List.of(MAIN, element("oak", COVER, "cap", Map.of())), true);
      case "list" ->
          binding(
              List.of(
                  MAIN,
                  UNDER,
                  element(
                      "pair",
                      COVER,
                      "clips",
                      Map.of(
                          "on",
                          new JsonArray(
                              List.of(
                                  new JsonString("main"),
                                  new JsonString("under"),
                                  new JsonString("main")))))));
      default -> throw new IllegalArgumentException(id);
    };
  }

  private static SolvedBinding binding(List<Element> elements) {
    return binding(elements, false);
  }

  private static SolvedBinding binding(List<Element> elements, boolean defaulted) {
    var names = new java.util.HashSet<String>();
    elements.forEach(element -> names.add(element.name()));
    names.add("two");
    var kinds =
        List.of(
            kind(SOLVER, "line", Map.of("source", "ELEMENT"), false),
            kind(
                COVER,
                "cap",
                Map.of(
                    "on",
                    "ELEMENT",
                    "from",
                    "INTEGER",
                    "to",
                    "INTEGER",
                    "width",
                    "INTEGER",
                    "across",
                    "ELEMENTS",
                    "solution",
                    "DATA_FILE",
                    "kit",
                    "DATA_FILE"),
                defaulted),
            kind(
                COVER,
                "sleeve",
                Map.of("on", "ELEMENT", "from_at", "INTEGERS", "to_at", "INTEGERS"),
                false),
            kind(COVER, "clips", Map.of("on", "ELEMENTS"), false),
            kind("test.other", "cap", Map.of("on", "ELEMENT"), false));
    return new SolvedBinding(
        new EditorResult.Metadata(kinds, Map.of(), List.of()),
        List.of(SOLVER, COVER, "test.other"),
        new EditorResult.SiteConstraints(new EditorResult.Box(0, 0, 0, 20, 20, 20), Map.of()),
        elements,
        List.of(),
        _ -> java.util.HexFormat.of().parseHex("0123456789abcdef".repeat(4)),
        SCOPE,
        names);
  }

  private static EditorResult.Kind kind(
      String component, String name, Map<String, String> members, boolean defaulted) {
    var presentation =
        defaulted
            ? new EditorResult.Presentation(
                Map.of(
                    "on",
                    new EditorResult.MemberPresentation(
                        new JsonObject(Map.of("default", new JsonString("main"))), Map.of())),
                List.of())
            : EditorResult.Presentation.EMPTY;
    return new EditorResult.Kind(
        component,
        name,
        members,
        List.of(),
        List.of(),
        Optional.empty(),
        members.keySet(),
        Map.of(),
        Map.of(),
        Optional.of(Set.of()),
        Map.of(),
        presentation);
  }

  private static Element cap(String name, int end, int width) {
    return element(
        name,
        COVER,
        "cap",
        Map.of(
            "on",
            new JsonString("main"),
            "from",
            new JsonInteger(2),
            "to",
            new JsonInteger(end),
            "width",
            new JsonInteger(width)));
  }

  private static Element element(
      String name, String component, String kind, Map<String, JsonValue> values) {
    var members = new LinkedHashMap<String, EditorResult.Value>();
    values.forEach((key, value) -> members.put(key, new EditorResult.Value(value, AT, AT)));
    return new Element(
        name, kind, component, AT, AT, AT, AT, Optional.empty(), Optional.empty(), members);
  }

  private static DesignChange.NewElement added(Element element) {
    return new DesignChange.NewElement(
        element.component(), element.kind(), element.name(), Map.of(), Optional.empty());
  }

  private static JsonArray numbers(int x, int y, int z) {
    return new JsonArray(List.of(new JsonInteger(x), new JsonInteger(y), new JsonInteger(z)));
  }

  private static String text(JsonValue value) {
    return ((JsonString) value).value();
  }
}
