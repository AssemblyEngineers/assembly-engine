package org.assemblyengine.engine.solve;

import static org.assemblyengine.engine.plan.SolverInputSites.parse;
import static org.assemblyengine.engine.solve.PeerPlaceSites.COMPONENT;
import static org.assemblyengine.engine.solve.PeerPlaceSites.binding;
import static org.assemblyengine.engine.solve.PeerPlaceSites.element;
import static org.assemblyengine.engine.solve.PeerPlaceSites.kind;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.reference.BoundCalculations;
import org.assemblyengine.engine.solve.PeerAreaIntersections.Query;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.ReferencePlace;
import org.assemblyengine.extension.api.ReferencePlace.Bound;
import org.assemblyengine.extension.api.ReferencePlace.Path;
import org.assemblyengine.extension.api.ReferencePlace.Source;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Exercise the bound directly, including fallback facts that cannot be supplied by an anchor.
class ReferencePlaceGeometryConformanceTest {
  private static final Path PAD = Path.value("span", Member.Type.INTEGER);
  private static final Path STYLE =
      Path.reference("style", Member.Type.ELEMENT, COMPONENT, "style", List.of(PAD));
  private static final ReferencePlace.Target TRACE = new ReferencePlace.Target(COMPONENT, "trace");
  private static final Position ZERO = new Position(0, 0, 0);
  private static final Query EMPTY = new Query(List.of());
  private static final Query FAR = new Query(List.of(new EditorResult.Box(81, 0, 0, 81, 0, 0)));

  /// Bind a computed trace beside a reader, a source style and a distant ordinary point.
  private static EditorResult.SolvedBinding site(
      String options, String trace, String style, ReferencePlace place) {
    var settings = parse(options).members();
    var original = kind(settings, "trace");
    var declared = declared(original, place);
    var reader = kind(Map.of(), "mark");
    var styleOptions = new java.util.LinkedHashMap<>(settings);
    styleOptions.remove("defaults");
    var source = kind(styleOptions, "style");
    var point = parse("{\"path\":[[70,0,0]]}").members();
    var elements =
        List.of(
            element(declared, "j", parse(trace).members()),
            element(source, "t", parse(style).members()),
            element(reader, "a", point),
            element(reader, "b", parse("{\"path\":[[81,0,0]]}").members()));
    var base = binding(settings, List.of(declared, reader, source), elements);
    return new EditorResult.SolvedBinding(
            base.metadata(),
            base.uses(),
            base.constraints(),
            elements,
            base.settings(),
            _ -> new byte[32])
        .withCalculations(Map.of(TRACE, place));
  }

  /// Use the same typed tree for a direct setting and a path through a reference.
  private static EditorResult.Kind declared(EditorResult.Kind original, ReferencePlace place) {
    return new EditorResult.Kind(
        COMPONENT,
        "trace",
        original.members(),
        List.of(),
        List.of(),
        Optional.empty(),
        original.optional(),
        original.choices(),
        original.fields(),
        Optional.empty(),
        Map.of(),
        original.presentation(),
        Map.of(),
        Set.of(),
        Optional.empty(),
        Optional.of(
            new EditorResult.ReferenceDeclaration(
                place.implementation(), place.inputs(), List.of())));
  }

  /// The calculated box already includes all candidate and neighborhood reach.
  private static ReferencePlace place(List<Path> paths) {
    return new ReferencePlace(
        "pad_1",
        paths,
        design -> {
          long pad = design.element("style").integer("span");
          var box =
              new Box(
                  new Position(Math.negateExact(pad), 0, 0),
                  new Position(Math.addExact(70, pad), 0, 0));
          return Optional.of(new Bound(List.of(box, box), 2, 0, 0));
        });
  }

  @Test
  void emptySettingListsNeedTheSameExplicitRuleAsMemberLists() {
    var path = Path.setting("widths", Member.Type.INTEGERS);
    var known = widths(path.allowEmpty());
    assertTrue(new PeerQueries(known, COMPONENT, "a").near("trace", EMPTY).isEmpty());
    assertTrue(new PeerQueries(known, COMPONENT, "j").near("mark", EMPTY).isEmpty());
    unknown(widths(path));
  }

  /// A known point would exclude every candidate for an empty question, so both sides must validate
  /// the empty list before they can use that bound.
  private static EditorResult.SolvedBinding widths(Path path) {
    var place =
        new ReferencePlace(
            "widths_1",
            List.of(path),
            design -> Optional.of(new Bound(List.of(new Box(ZERO, ZERO)), 0, 0, 0)));
    var trace = declared(kind(Map.of(), "trace"), place);
    var mark = kind(Map.of(), "mark");
    var group =
        new EditorResult.Group(
            COMPONENT, "limits", Map.of("widths", "INTEGERS"), Set.of(), Map.of(), Map.of());
    var at = PeerPlaceSites.AT;
    var setting =
        new EditorResult.Setting(
            "limits",
            COMPONENT,
            at,
            at,
            Map.of(
                "widths",
                new EditorResult.Value(
                    new org.assemblyengine.canonical.json.JsonArray(List.of()), at, at)));
    var metadata =
        new EditorResult.Metadata(List.of(trace, mark), Map.of(), List.of(), List.of(group));
    var elements =
        List.of(
            element(trace, "j", Map.of()),
            element(mark, "a", parse("{\"path\":[[70,0,0]]}").members()),
            element(mark, "b", parse("{\"path\":[[81,0,0]]}").members()));
    return new EditorResult.SolvedBinding(
            metadata,
            List.of(COMPONENT),
            new EditorResult.SiteConstraints(FAR.subjects().getFirst(), Map.of()),
            elements,
            List.of(setting),
            _ -> new byte[32])
        .withCalculations(Map.of(TRACE, place));
  }

  @Test
  void fullPlacesUseFinalBoxesAndRawQuestionsUseReachOnce() {
    var site = site("{}", "{\"style\":\"t\"}", "{\"span\":9}", place(List.of(STYLE)));
    var peers = new PeerQueries(site, COMPONENT, "a");
    assertTrue(peers.near("trace", FAR).isEmpty());
    assertTrue(peers.near("trace", EMPTY).isEmpty());
    peers.near("trace", new Query(List.of(new EditorResult.Box(70, 0, 0, 70, 0, 0))));
    assertEquals(
        List.of("a"), peers.around("j", "mark").stream().map(EditorResult.Element::name).toList());
    assertEquals(5, peers.comparisons());
    var direct = new PeerQueries(site, COMPONENT, "j");
    assertEquals(
        List.of("b"), direct.near("mark", FAR).stream().map(EditorResult.Element::name).toList());
    var query = new Query(List.of(new EditorResult.Box(78, 0, 0, 78, 0, 0)));
    assertTrue(direct.near("mark", query).isEmpty());
    var point = new Query(List.of(new EditorResult.Box(70, 0, 0, 70, 0, 0)));
    var capture = new PeerQueries(site, COMPONENT, "a");
    capture.near("trace", point);
    capture.around("j", "mark");
    var fields = capture.selections();
    assertEquals(
        parse("{\"referencePlaces\":[1,[[\"trace\",[[[70,0,0],[70,0,0]]]]],[[\"j\",\"mark\"]]]}")
            .members()
            .get("referencePlaces"),
        fields.get("referencePlaces"));
    var saved = PeerSelections.read(fields, "", Set.of());
    var changed = site("{}", "{\"style\":\"t\"}", "{\"span\":10}", place(List.of(STYLE)));
    assertEquals(new PeerSelections.Replay(false, 3), saved.replay(changed, "a"));
  }

  /// Count invocations at the registry boundary without sharing a component's mutable state.
  private static ReferencePlace counted(ReferencePlace original, AtomicInteger calls) {
    var isolated =
        new BoundCalculations.Isolated() {
          @Override
          public Map<String, Fingerprint> fingerprints() {
            return Map.of(COMPONENT, Fingerprint.of(new byte[0]));
          }

          @Override
          public Optional<Bound> calculate(ReferencePlace.Projection design) {
            calls.incrementAndGet();
            return original.calculation().calculate(design);
          }
        };
    return new ReferencePlace(original.implementation(), original.inputs(), isolated);
  }

  @Test
  void toolMovesKeepOneCapturedCalculationAndOnePlacePerElement() {
    var calls = new AtomicInteger();
    var registrations = new AtomicInteger();
    var site =
        site("{}", "{\"style\":\"t\"}", "{\"span\":9}", counted(place(List.of(STYLE)), calls));
    var reader =
        site.metadata().kinds().stream()
            .filter(k -> k.name().equals("mark"))
            .findFirst()
            .orElseThrow();
    var target =
        site.elements().stream().filter(e -> e.name().equals("a")).findFirst().orElseThrow();
    var peers =
        ToolPeerSelection.begin(
            site,
            COMPONENT,
            reader,
            target,
            () -> {
              registrations.incrementAndGet();
              return site;
            });
    assertEquals(1, peers.peers("trace").size());
    assertEquals(0, registrations.get());
    for (int x = 0; x < 100; x++) {
      var query = new Query(List.of(new EditorResult.Box(x, 0, 0, x, 0, 0)));
      assertEquals(x <= 79 ? 1 : 0, peers.near("trace", query).size());
    }
    assertEquals(1, registrations.get());
    assertEquals(1, calls.get());
  }

  @Test
  void onlyVerifiedCalculationsReuseACompletedProjectionWithinOneBinding() {
    var calls = new AtomicInteger();
    var original = place(List.of(STYLE));
    var reference = counted(original, calls);
    var binding = site("{}", "{\"style\":\"t\"}", "{\"span\":9}", reference);
    var element = binding.elements().getFirst();
    var registered = binding.calculations().get(TRACE);
    var kind = binding.metadata().kinds().getFirst();
    var projections = new AtomicInteger();
    for (var calculation : List.of(registered, registered, original, original)) {
      var result =
          BoundCalculations.calculate(
              calculation,
              element.name(),
              element.members(),
              () -> {
                projections.incrementAndGet();
                return new ReferenceInputs(binding, COMPONENT)
                    .project(kind, element, original.inputs());
              });
      assertTrue(result.isPresent());
    }
    assertEquals(3, projections.get());
    assertEquals(1, calls.get());
  }

  @Test
  @SuppressWarnings("unchecked")
  void malformedProviderResultsAreCachedAsUnknown() {
    // Simulate a provider that bypasses the generic types at either boundary.
    var foreign = new AtomicInteger();
    var boxes = (List<Box>) (List<?>) List.of(new Box(ZERO, ZERO), foreign);
    var malformed = new Bound(boxes, 0, 0, 0);
    for (var payload : List.of(foreign, malformed)) {
      var calls = new AtomicInteger();
      var place =
          new ReferencePlace(
              "pad_1", List.of(STYLE), _ -> (Optional<Bound>) (Optional<?>) Optional.of(payload));
      var binding = site("{}", "{\"style\":\"t\"}", "{\"span\":9}", counted(place, calls));
      var element = binding.elements().getFirst();
      var registered = binding.calculations().get(TRACE);
      for (int attempt = 0; attempt < 2; attempt++) {
        var result =
            BoundCalculations.calculate(
                registered,
                element.name(),
                element.members(),
                () ->
                    new ReferenceInputs(binding, COMPONENT)
                        .project(binding.metadata().kinds().getFirst(), element, place.inputs()));
        assertTrue(result.isEmpty());
      }
      unknown(binding);
      assertEquals(1, calls.get());
    }
  }

  @Test
  void aChangedReferenceInTheSameCommandNeedsAFreshCalculation() {
    var calls = new AtomicInteger();
    var trace = "{\"style\":\"t\"}";
    var registered = counted(place(List.of(STYLE)), calls);
    var before = site("{}", trace, "{\"span\":9}", registered);
    var peers = new PeerQueries(before, COMPONENT, "a");
    assertTrue(peers.near("trace", FAR).isEmpty());
    var point = new Query(List.of(new EditorResult.Box(70, 0, 0, 70, 0, 0)));
    assertEquals(1, peers.near("trace", point).size());
    assertEquals(
        List.of("a"), peers.around("j", "mark").stream().map(EditorResult.Element::name).toList());
    var saved = PeerSelections.read(peers.selections(), "", Set.of());
    assertEquals(new PeerSelections.Replay(true, 4), saved.replay(before, "a"));
    assertEquals(1, calls.get());

    var edited = site("{}", trace, "{\"span\":11}", before.calculations().get(TRACE));
    assertEquals(before.elements().getFirst(), edited.elements().getFirst());
    assertEquals(new PeerSelections.Replay(false, 4), saved.replay(edited, "a"));
    assertEquals(2, calls.get());
    var written = edited.withCalculations(edited.calculations());
    assertEquals(edited, written);
    assertEquals(edited.hashCode(), written.hashCode());
    assertEquals(new PeerSelections.Replay(false, 4), saved.replay(written, "a"));
    assertEquals(3, calls.get());
  }

  @Test
  void anExplicitUnknownAndAFailureGiveTheSameBroadEvidenceOnReuse() {
    var trace = "{\"style\":\"t\"}";
    var style = "{\"span\":9}";
    for (ReferencePlace.Calculation calculation :
        List.<ReferencePlace.Calculation>of(
            _ -> Optional.empty(),
            _ -> {
              throw new IllegalStateException("cannot prove coverage");
            })) {
      var original = new ReferencePlace("pad_1", List.of(STYLE), calculation);
      var uncached = new PeerQueries(site("{}", trace, style, original), COMPONENT, "a");
      var calls = new AtomicInteger();
      var binding = site("{}", trace, style, counted(original, calls));
      var peers = new PeerQueries(binding, COMPONENT, "a");
      for (var query : List.of(EMPTY, FAR)) {
        assertEquals(1, uncached.near("trace", query).size());
        assertEquals(1, peers.near("trace", query).size());
      }
      assertEquals(uncached.selections(), peers.selections());
      var saved = PeerSelections.read(peers.selections(), "", Set.of());
      assertEquals(new PeerSelections.Replay(true, 2), saved.replay(binding, "a"));
      assertEquals(1, calls.get());
    }
  }

  @Test
  void replayCannotReuseABoundWithoutItsRegisteredImplementation() {
    var place = place(List.of(STYLE));
    var site = site("{}", "{\"style\":\"t\"}", "{\"span\":9}", place);
    var peers = new PeerQueries(site, COMPONENT, "a");
    assertTrue(peers.near("trace", FAR).isEmpty());
    var saved = PeerSelections.read(peers.selections(), "", Set.of());
    assertEquals(new PeerSelections.Replay(true, 1), saved.replay(site, "a"));
    assertEquals(
        new PeerSelections.Replay(false, 1), saved.replay(site.withCalculations(Map.of()), "a"));
    var changed = new ReferencePlace("other", place.inputs(), place.calculation());
    assertEquals(
        new PeerSelections.Replay(false, 1),
        saved.replay(site.withCalculations(Map.of(TRACE, changed)), "a"));
  }

  @Test
  void unreadablePlacesMatchEveryCandidateEvenForAnEmptyQuery() {
    var trace = "{\"style\":\"t\"}";
    var value = "{\"span\":9}";
    var valid = place(List.of(STYLE));
    var site = site("{}", trace, value, valid);
    for (var missing :
        List.of(
            site.withCalculations(Map.of()),
            site.withCalculations(
                Map.of(TRACE, new ReferencePlace("other", List.of(STYLE), valid.calculation()))),
            site("{}", trace, "{}", valid),
            site("{}", "{\"style\":\"lost\"}", value, valid),
            site("{}", "{\"style\":\"a\"}", value, valid),
            site("{}", "{\"style\":\"t\",\"anchor\":\"a\"}", value, valid),
            site("{}", "{\"style\":\"t\",\"parts\":[{\"link\":\"a\"}]}", value, valid),
            site("{}", trace, "{\"span\":9,\"style\":\"j\"}", valid),
            site("{}", trace, "{\"span\":9223372036854775807}", valid),
            site("{}", trace, "{\"span\":-9223372036854775808}", valid))) {
      unknown(missing);
    }
    for (ReferencePlace.Calculation failed :
        List.<ReferencePlace.Calculation>of(
            _ -> Optional.empty(),
            _ -> {
              throw new IllegalStateException("failed");
            },
            _ -> Optional.of(new Bound(List.of(), 0, 0, 0)),
            _ -> Optional.of(new Bound(List.of(new Box(ZERO, ZERO)), -1, 0, 0)),
            _ -> Optional.of(new Bound(List.of(new Box(new Position(1, 0, 0), ZERO)), 0, 0, 0)))) {
      unknown(
          site.withCalculations(
              Map.of(TRACE, new ReferencePlace("pad_1", List.of(STYLE), failed))));
    }
  }

  /// Both sides must remain broad, including the subject's automatic neighborhood.
  private static void unknown(EditorResult.SolvedBinding site) {
    var candidate = new PeerQueries(site, COMPONENT, "a");
    assertEquals(1, candidate.near("trace", EMPTY).size());
    assertEquals(2, candidate.around("j", "mark").size());
    var subject = new PeerQueries(site, COMPONENT, "j");
    assertEquals(2, subject.near("mark", EMPTY).size());
    assertTrue(candidate.selections().containsKey("referencePlaces"));
    assertTrue(subject.selections().containsKey("referencePlaces"));
  }

  @Test
  void defaultAndInheritedPathsKeepOriginsAndRecordOrder() {
    var paths =
        List.of(
            STYLE,
            Path.reference("supports", Member.Type.ELEMENTS, COMPONENT, "style", List.of(PAD))
                .allowOmission()
                .allowEmpty(),
            Path.records(
                "parts",
                List.of(
                    Path.reference("link", Member.Type.ELEMENT, COMPONENT, "style", List.of(PAD))
                        .allowOmission())));
    var place = place(paths);
    var options =
        "{\"defaults\":{\"style\":\"t\"},\"inherits\":{\"span\":\"extent\"},\"settingDefaults\":{\"extent\":9}}";
    var trace = "{\"supports\":[\"t\",\"t\"],\"parts\":[{\"link\":\"t\"},{}]}";
    var site = site(options, trace, "{}", place);
    var projected =
        new ReferenceInputs(site, COMPONENT)
            .project(site.metadata().kinds().getFirst(), site.elements().getFirst(), paths);
    assertEquals(Source.DEFAULT, projected.source("style"));
    assertEquals(Source.SETTING_DEFAULT, projected.element("style").source("span"));
    assertEquals(9, projected.element("style").integer("span"));
    assertEquals("extent", projected.element("style").setting("span").setting().text());
    var redirected = site(options.replace("extent", "other"), trace, "{}", place);
    var changed =
        new ReferenceInputs(redirected, COMPONENT)
            .project(
                redirected.metadata().kinds().getFirst(), redirected.elements().getFirst(), paths);
    assertEquals(9, changed.element("style").integer("span"));
    assertEquals("other", changed.element("style").setting("span").setting().text());
    var questions = new PeerQueries(site, COMPONENT, "a");
    questions.near("trace", FAR);
    var saved = PeerSelections.read(questions.selections(), "", Set.of());
    assertTrue(saved.replay(redirected, "a").matches());
    assertEquals(
        List.of("t", "t"),
        projected.elements("supports").stream().map(e -> e.name().text()).toList());
    assertEquals(Source.OMITTED, projected.records("parts").getLast().source("link"));
    assertEquals(Source.WRITTEN, projected.records("parts").getFirst().source("link"));
    assertTrue(new PeerQueries(site, COMPONENT, "a").near("trace", FAR).isEmpty());
  }

  @Test
  void addingOrRemovingADeclarationRefreshesOnlyParticipatingQuestions() {
    var site = site("{}", "{\"style\":\"t\"}", "{\"span\":9}", place(List.of(STYLE)));
    var kinds = new java.util.ArrayList<>(site.metadata().kinds());
    kinds.set(0, kind(Map.of(), "trace"));
    var broad =
        new EditorResult.SolvedBinding(
            new EditorResult.Metadata(kinds, Map.of(), List.of()),
            site.uses(),
            site.constraints(),
            site.elements(),
            site.settings(),
            site.ownDigests());
    var point = new Query(List.of(new EditorResult.Box(70, 0, 0, 70, 0, 0)));
    var old = new PeerQueries(broad, COMPONENT, "a");
    var current = new PeerQueries(site, COMPONENT, "a");
    assertEquals(old.near("trace", point), current.near("trace", point));
    assertFalse(old.selections().containsKey("referencePlaces"));
    assertFalse(PeerSelections.read(old.selections(), "", Set.of()).replay(site, "a").matches());
    assertFalse(
        PeerSelections.read(current.selections(), "", Set.of()).replay(broad, "a").matches());
    var unrelated = new PeerQueries(site, COMPONENT, "a");
    unrelated.near("mark", point);
    assertFalse(unrelated.selections().containsKey("referencePlaces"));
    assertTrue(
        PeerSelections.read(unrelated.selections(), "", Set.of()).replay(broad, "a").matches());
  }

  @Test
  void optionalReferencesAndEmptyListsNeedExplicitRules() {
    var supports =
        Path.reference("supports", Member.Type.ELEMENTS, COMPONENT, "style", List.of(PAD));
    var omitted = "{\"style\":\"t\"}";
    var empty = "{\"style\":\"t\",\"supports\":[]}";
    var style = "{\"span\":9}";
    unknown(site("{}", omitted, style, place(List.of(STYLE, supports.allowEmpty()))));
    unknown(site("{}", empty, style, place(List.of(STYLE, supports.allowOmission()))));
    var supported = place(List.of(STYLE, supports.allowOmission().allowEmpty()));
    for (var trace : List.of(omitted, empty)) {
      var site = site("{}", trace, style, supported);
      var projected =
          new ReferenceInputs(site, COMPONENT)
              .project(
                  site.metadata().kinds().getFirst(),
                  site.elements().getFirst(),
                  supported.inputs());
      assertEquals(trace.equals(empty), projected.has("supports"));
      assertTrue(new PeerQueries(site, COMPONENT, "a").near("trace", FAR).isEmpty());
    }
  }

  @Test
  void malformedMarkersAreRejectedInTheirOwnGraphs() {
    var parents = "\"peersNear\":[\"fixture.near\",[[\"mark\",[],[]],[\"trace\",[],[]]]]";
    for (var bad :
        List.of(
            "[1,[],[]]",
            "[2,[[\"trace\",[]]],[]]",
            "[1,[[\"trace\",[]],[\"trace\",[]]],[]]",
            "[1,[[\"trace\",[]],[\"mark\",[]]],[]]",
            "[1,[[\"other\",[]]],[]]",
            "[1,[],[[\"a\",\"trace\"]]]",
            "[1,{},[]]")) {
      var marker = "\"referencePlaces\":" + bad;
      assertFalse(read(parents + "," + marker), bad);
      assertFalse(
          read(
              parents
                  + ",\"proposed\":{"
                  + parents
                  + ","
                  + marker
                  + ",\"solver\":\"fixture.near\",\"target\":\"a\"}"),
          bad);
    }
    assertFalse(
        read(
            parents
                + ",\"proposed\":{\"referencePlaces\":[1,[[\"trace\",[]]],[]],"
                + "\"solver\":\"fixture.near\",\"target\":\"a\"}"));
    assertTrue(read(parents + ",\"referencePlaces\":[1,[[\"trace\",[]]],[]]"));
  }

  private static boolean read(String fields) {
    var context =
        parse("{\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[],\"member\":\"answer\"," + fields + "}");
    return SolvedData.read(SolvedData.write(CanonicalJson.write(context), new byte[0])).isPresent();
  }
}
