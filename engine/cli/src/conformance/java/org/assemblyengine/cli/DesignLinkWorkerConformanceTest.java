package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.DesignKey;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.DesignValue;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.DesignLinks;
import org.assemblyengine.engine.solve.DesignRewrite;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

/// Exercise the worker's API and the actual design printer on a captured, locked site.
class DesignLinkWorkerConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Name ON = new Name("on");
  private static final Name ANSWER = new Name("answer");
  private static final Name HISTORY = new Name("history");
  private static final Name LINE = new Name("line");
  private static final Name EAST = new Name("east");
  private static final String COVER = "test.cover";
  private static final String SOLVER = "test.line";

  @TempDir Path temporary;

  @Test
  void actualPeerViewsCanAskAboutEveryMatchingElementButDirectLookupsCannot() throws Exception {
    var site = temporary.resolve("peers");
    LinkSite.lay(
        site,
        "line main {}\nline under { source = main }\n",
        LinkSite.OAK + "clips pair { on = [main,under,main] }\nlining hidden {}\n");
    var solve = solve(site, "under");
    var problem = solve.problem();
    var foreign = solve(site, "main").problem().element();
    assertThrows(IllegalArgumentException.class, () -> problem.incoming(link(foreign, "cap")));
    var peer = problem.peers(LINE).getFirst();
    assertEquals("main", peer.name().text());
    var direct = problem.named(new Name("main"));
    assertThrows(IllegalArgumentException.class, () -> problem.incoming(link(direct, "cap")));
    assertThrows(IllegalArgumentException.class, () -> problem.incoming(link(foreign, "cap")));
    var cap = problem.incoming(link(peer, "cap", "from", "to", "across"));
    assertEquals(1, cap.size());
    var oak = cap.getFirst();
    assertEquals("oak", oak.name().text());
    assertEquals(List.of(new Name("main")), oak.referenced());
    assertEquals(new DesignValue.IntegerValue(2), oak.written().get(new Name("from")));
    assertFalse(oak.written().containsKey(new Name("across")));
    assertFalse(oak.written().containsKey(new Name("width")));
    assertThrows(UnsupportedOperationException.class, cap::clear);
    assertThrows(UnsupportedOperationException.class, () -> oak.written().clear());
    assertTrue(problem.incoming(link(problem.element(), "cap")).isEmpty());
    var clips = problem.incoming(link(peer, "clips")).getFirst();
    assertEquals(words("main", "under", "main"), clips.referenced());
    assertEquals(List.of(clips), problem.incoming(link(problem.element(), "clips")));
    var lining = problem.incoming(link(peer, "lining", "on")).getFirst();
    assertTrue(lining.defaulted());
    assertEquals(List.of(new Name("main")), lining.referenced());
    assertTrue(lining.written().isEmpty());
    problem.prepareLinks(List.of());
    var answer = JSON.readTree(problem.context(ANSWER));
    assertEquals(5, answer.path("links").get(1).size());
    assertEquals("peers", answer.path("links").get(1).get(0).get(2).get(0).asString());
    assertTrue(problem.linkEvidence().isPresent());
  }

  @Test
  void aDirectLookupIsNotAQueryRootEvenWhenTheSameElementWasReturnedAsAPeer() throws Exception {
    var site = temporary.resolve("direct");
    LinkSite.lay(site, "line main {}\n", LinkSite.OAK);
    var checkpoint = WorkerListFixtures.checkpoint(site, LinkSite.inputs(site));
    var selected = WorkerSolve.select(checkpoint, COVER, new Name("cover"), "oak");
    var problem = assertInstanceOf(WorkerSolve.Selection.Ready.class, selected).solve().problem();
    var direct = problem.named(new Name("main"));
    assertThrows(IllegalArgumentException.class, () -> problem.incoming(link(direct, "cap")));
    assertThrows(
        IllegalArgumentException.class,
        () -> problem.incoming(link(problem.element(), "cap", "answer")));
    assertThrows(
        IllegalArgumentException.class,
        () -> problem.incoming(link(problem.element(), "cap", "digest")));
    assertThrows(
        IllegalArgumentException.class,
        () -> problem.incoming(new DesignLink(problem.element(), SOLVER, LINE, ON, List.of())));
  }

  @Test
  void reportsMatchCapturedEvidenceWithoutChangingTheSolvedContext() throws Exception {
    var cases =
        Path.of(System.getProperty("assembly.fixtureRoot"), "solve-conditions", "cases.jsonl");
    for (var line : Files.readAllLines(cases)) {
      var row = JSON.readTree(line);
      if (!row.has("report") || row.has("defaultOn")) continue;
      var site = temporary.resolve(row.path("id").asString());
      var pins = new StringBuilder();
      for (var pin : row.path("pins")) {
        pins.append("pin ").append(pin.get(0).asString()).append(" { ");
        if (!pin.get(1).isNull()) pins.append("on = ").append(pin.get(1).asString()).append(" ");
        if (!pin.get(2).isNull()) pins.append("slot = ").append(pin.get(2).asString());
        pins.append(" }\n");
      }
      LinkSite.lay(site, "line rack {}\nline aside {}\n", pins.toString());
      var problem = solve(site, "rack").problem();
      var before = solved(problem);
      var question = new DesignLink(problem.element(), SOLVER, new Name("pin"), ON, List.of());
      var old = new Name("old");
      if (row.path("key").isNull()) problem.reportPrevious(question, old);
      else
        problem.reportPrevious(
            question, old, new DesignKey(new Name("slot"), new DesignValue.Word(new Name("side"))));
      problem.prepareLinks(List.of());
      assertEquals(List.of(row.path("report").asString()), problem.reports(), line);
      assertTrue(problem.linkEvidence().isEmpty());
      var after = solved(problem);
      before.forEach((path, bytes) ->
          org.junit.jupiter.api.Assertions.assertArrayEquals(bytes, after.get(path)));
    }
  }

  @Test
  void reportsKeepRequestOrderAndUseEffectiveReferencesAndWrittenKeys() throws Exception {
    var site = temporary.resolve("reports");
    LinkSite.lay(
        site, "line main {}\nline under {}\n", "lining old {}\ncap oak { on = main width = 9 }\n");
    var main = solve(site, "main").problem();
    var under = solve(site, "under").problem();
    var old = new Name("old");
    main.reportPrevious(link(main.element(), "lining"), old);
    under.reportPrevious(link(under.element(), "lining"), old);
    var key = new DesignKey(new Name("width"), new DesignValue.IntegerValue(9));
    main.reportPrevious(link(main.element(), "cap"), old, key);
    main.reportPrevious(link(main.element(), "cap"), new Name("oak"), key);
    assertEquals(List.of("old present", "old unverified", "oak present"), main.reports());
    assertEquals(List.of("old unverified"), under.reports());
    assertThrows(
        IllegalArgumentException.class,
        () -> main.reportPrevious(link(under.element(), "cap"), old));
    assertThrows(
        IllegalArgumentException.class,
        () -> main.reportPrevious(link(main.element(), "cap", "width"), old));
  }

  @Test
  void exactMatchesUseTheSameWrittenValuesAtOfferAndReplay() throws Exception {
    var site = temporary.resolve("ordered");
    String bounds = "{ min = [0,64,0] max = [1,65,1] }";
    String steps = "[{ from = 1 to = 2 }, { from = 3 to = 4 }]";
    String original = "pin old { bounds = " + bounds + " steps = " + steps + " }\n";
    String reordered =
        """
        pin old {
          steps = [{ to = 2 from = 1 }, { to = 4 from = 3 }]
          bounds = { max = [1,65,1] min = [0,64,0] }
        }
        """;
    LinkSite.lay(site, "line main {}\n", reordered);
    var old = new Name("old");
    var addition =
        new DesignEdit.NewElement(
            SOLVER,
            new Name("pin"),
            old,
            List.of(new Edit(new Name("bounds"), bounds), new Edit(new Name("steps"), steps)));
    var solve = solve(site, "main");
    solve.problem().requireUnusedOrExact(old);
    assertEquals(List.of(), propose(site, solve, List.of(addition)));
    var evidence = solve.problem().linkEvidence().orElseThrow();
    var file = site.resolve("other.ae");
    Files.writeString(file, original);
    var engine = new Engine(site);
    var inputs = LinkSite.inputs(site);
    var current = Engine.guardedBinding(engine.compileForEditor(inputs, Map.of()));
    DesignLinks.check(evidence, current, current);
    for (var changed :
        List.of(
            original.replace(steps, "[{ from = 3 to = 4 }, { from = 1 to = 2 }]"),
            original.replace("to = 2", ""),
            original.replace("[1,65,1]", "[1,65,2]"))) {
      Files.writeString(file, changed);
      var before = Engine.guardedBinding(engine.compileForEditor(inputs, Map.of()));
      assertThrows(IllegalArgumentException.class, () -> DesignLinks.checkBefore(evidence, before));
      var other = solve(site, "main");
      other.problem().requireUnusedOrExact(old);
      assertThrows(IllegalArgumentException.class, () -> propose(site, other, List.of(addition)));
    }
  }

  @Test
  void anEffectiveDefaultCannotStandInForARequestedWrittenMember() throws Exception {
    var site = temporary.resolve("omission");
    LinkSite.lay(site, "line main {}\n", "lining hidden {}\n");
    var solve = solve(site, "main");
    var name = new Name("hidden");
    solve.problem().requireUnusedOrExact(name);
    var addition =
        new DesignEdit.NewElement(
            COVER, new Name("lining"), name, List.of(Edit.word(ON, new Name("main"))));
    var refusal =
        assertThrows(IllegalArgumentException.class, () -> propose(site, solve, List.of(addition)));
    assertTrue(refusal.getMessage().contains("hidden occupied"), refusal::getMessage);
  }

  @Test
  void creationKeysRejectTheWrongValueTypeByMemberName() throws Exception {
    var site = temporary.resolve("keys");
    LinkSite.lay(site);
    var problem = solve(site, "main").problem();
    var question = link(problem.element(), "sleeve");
    var wrongKeys =
        List.of(
            new DesignKey(new Name("to"), new DesignValue.Word(new Name("top"))),
            new DesignKey(new Name("slot"), new DesignValue.IntegerValue(4)));
    for (var key : wrongKeys) {
      var refusal =
          assertThrows(
              IllegalArgumentException.class, () -> problem.requireUnlinked(question, key, EAST));
      assertTrue(refusal.getMessage().contains(key.member().text()), refusal::getMessage);
    }
  }

  @Test
  void outgoingQuestionsFollowLibraryReferencesAndGuardTheProjectedValues() throws Exception {
    var site = temporary.resolve("outgoing");
    LinkSite.lay(site, "line main { source = oak }\n", "");
    LinkSite.useCover(site, false);
    var lock = site.resolve("ae.lock");
    var original = LinkSite.coverLibrary(site, LinkSite.OAK);
    var changed = LinkSite.coverLibrary(site, LinkSite.OAK.replace("width = 9", "width = 8"));
    Files.writeString(lock, original);
    var solve = solve(site, "main");
    var problem = solve.problem();
    var question =
        new DesignLink(
            problem.element(), COVER, new Name("cap"), new Name("source"), words("width"));
    assertEquals(new Name("oak"), problem.outgoing(question).getFirst().name());
    problem.requireOutgoing(question);
    propose(site, solve, List.of());
    var evidence = problem.linkEvidence().orElseThrow();
    var engine = new Engine(site);
    var inputs = LinkSite.inputs(site);
    var before = Engine.guardedBinding(engine.compileForEditor(inputs, Map.of()));
    DesignLinks.check(evidence, before, before);
    Files.writeString(lock, changed);
    var after = Engine.guardedBinding(engine.compileForEditor(inputs, Map.of()));
    assertThrows(IllegalArgumentException.class, () -> DesignLinks.checkBefore(evidence, after));
  }

  @Test
  void reservationsIncludeLibraryAndKernelBlocksAndReplayTheirAvailability() throws Exception {
    var site = temporary.resolve("namespace");
    LinkSite.lay(
        site,
        "line main {}\n",
        """
        clips z { on = [main,main] }
        clips a { on = [main] }
        protection two { box = { min = [2,64,2] max = [2,64,2] } }
        """);
    Files.writeString(
        site.resolve("ae.lock"), LinkSite.coverLibrary(site, "clips b { on = [main] }\n"));
    var solve = solve(site, "main");
    var problem = solve.problem();
    var rows = problem.incoming(link(problem.element(), "clips"));
    assertEquals(words("a", "b", "z"), rows.stream().map(row -> row.name()).toList());
    assertEquals(EAST, problem.firstUnused(words("b", "two", "east")));
    var edits = propose(site, solve, List.of(east()));
    var engine = new Engine(site);
    var inputs = LinkSite.inputs(site);
    var before = engine.compileForEditor(inputs, Map.of());
    var after =
        engine.compileWithProposals(
            inputs, Map.of("covers.ae", edits.getFirst().text().bytes()), solved(problem));
    var evidence = problem.linkEvidence().orElseThrow();
    DesignLinks.check(evidence, Engine.guardedBinding(before), Engine.guardedBinding(after));
    var changed =
        engine.compileForEditor(
            inputs,
            Map.of(
                "other.ae",
                "clips z { on = [main,main] }\nclips a { on = [main] }\n"
                    .getBytes(StandardCharsets.UTF_8)));
    var refusal =
        assertThrows(
            IllegalArgumentException.class,
            () -> DesignLinks.checkBefore(evidence, Engine.guardedBinding(changed)));
    assertTrue(refusal.getMessage().contains("two"), refusal::getMessage);
    for (var occupied : words("b", "two")) {
      var guarded = solve(site, "main");
      guarded.problem().requireUnused(occupied);
      var addition =
          new DesignEdit.NewElement(
              COVER, new Name("clips"), occupied, List.of(new Edit(ON, "[main]")));
      var conflict =
          assertThrows(
              IllegalArgumentException.class, () -> propose(site, guarded, List.of(addition)));
      assertTrue(
          conflict.getMessage().contains(occupied.text() + " occupied"), conflict::getMessage);
    }
  }

  @Test
  void thePrinterDerivesTheNewRowAndBothFilesRememberTheCheckedAnswer() throws Exception {
    var site = temporary.resolve("printed");
    LinkSite.lay(site);
    var solve = solve(site, "main");
    var problem = solve.problem();
    var question = link(problem.element(), "sleeve", "from_at", "to_at", "across");
    assertTrue(problem.incoming(question).isEmpty());
    assertEquals(EAST, problem.firstUnused(words("east", "spare")));
    problem.predictLinks(question, List.of(EAST));
    var files = propose(site, solve, List.of(east()));
    assertEquals(List.of("covers.ae"), files.stream().map(DesignOffer::path).toList());
    var answer = JSON.readTree(problem.context(ANSWER));
    var history = JSON.readTree(problem.context(HISTORY));
    assertEquals(answer.path("links"), history.path("links"));
    var row = answer.path("links").get(1).get(0).get(8).get(0);
    assertEquals("east", row.get(0).asString());
    assertEquals("[null,[8,1,0],[10,1,0]]", row.get(3).toString());
    var before = new Engine(site).compileForEditor(LinkSite.inputs(site), Map.of());
    var after =
        new Engine(site)
            .compileWithProposals(
                LinkSite.inputs(site),
                Map.of("covers.ae", files.getFirst().text().bytes()),
                solved(problem));
    DesignLinks.check(
        problem.linkEvidence().orElseThrow(),
        Engine.guardedBinding(before),
        Engine.guardedBinding(after));
    var states =
        after.bound().orElseThrow().elements().stream()
            .filter(element -> element.name().equals("main"))
            .findFirst()
            .orElseThrow()
            .solved();
    assertEquals(
        Map.of(
            "answer", EditorResult.SolveState.CURRENT, "history", EditorResult.SolveState.CURRENT),
        states);
    assertFalse(Files.exists(site.resolve("covers.ae")));
    assertFalse(Files.exists(site.resolve("data/solved/main.answer")));
  }

  @Test
  void aPredictionCannotOverrideAnOrdinaryNamerOrPeerQuestion() throws Exception {
    var site = temporary.resolve("bans");
    LinkSite.lay(site);
    var solve = solve(site, "main");
    var problem = solve.problem();
    var question = link(problem.element(), "sleeve");
    problem.incoming(question);
    problem.predictLinks(question, List.of(EAST));
    problem.namedBy(ON);
    assertThrows(IllegalArgumentException.class, () -> propose(site, solve, List.of(east())));
    assertFalse(Files.exists(site.resolve("covers.ae")));
    var cover =
        WorkerSolve.select(
            WorkerListFixtures.checkpoint(site, LinkSite.inputs(site)),
            COVER,
            new Name("cover"),
            "oak");
    var own = assertInstanceOf(WorkerSolve.Selection.Ready.class, cover).solve();
    var related = own.problem();
    var sleeve = link(related.element(), "sleeve");
    related.incoming(sleeve);
    related.peers(new Name("sleeve"));
    related.predictLinks(sleeve, List.of(EAST));
    var addition =
        new DesignEdit.NewElement(
            COVER, new Name("sleeve"), EAST, List.of(Edit.word(ON, new Name("oak"))));
    assertThrows(IllegalArgumentException.class, () -> propose(site, own, List.of(addition)));
    assertFalse(Files.exists(site.resolve("covers.ae")));
  }

  private static WorkerSolve solve(Path site, String target) throws Exception {
    var checkpoint = WorkerListFixtures.checkpoint(site, LinkSite.inputs(site));
    var selection = WorkerSolve.select(checkpoint, SOLVER, LINE, target);
    return assertInstanceOf(WorkerSolve.Selection.Ready.class, selection, selection::toString)
        .solve();
  }

  private static DesignLink link(Element subject, String kind, String... members) {
    return new DesignLink(subject, COVER, new Name(kind), ON, words(members));
  }

  private static List<Name> words(String... names) {
    return List.of(names).stream().map(Name::new).toList();
  }

  private static DesignEdit.NewElement east() {
    return new DesignEdit.NewElement(
        COVER,
        new Name("sleeve"),
        EAST,
        List.of(
            Edit.word(ON, new Name("main")),
            new Edit(new Name("from_at"), "[8,1,0]"),
            new Edit(new Name("to_at"), "[10,1,0]")),
        Optional.of("covers.ae"));
  }

  private static Map<String, byte[]> solved(WorkerProblem problem) {
    var files = new LinkedHashMap<String, byte[]>();
    for (var member : List.of(ANSWER, HISTORY)) {
      var path = "data/solved/" + problem.element().name().text() + "." + member.text();
      files.put(path, Engine.solvedEnvelope(problem.context(member), new byte[0]));
    }
    return files;
  }

  /// Match the worker's order without writing the proposed artifacts into the site.
  private static List<DesignOffer> propose(Path site, WorkerSolve solve, List<DesignEdit> edits)
      throws Exception {
    var problem = solve.problem();
    problem.prepareLinks(edits);
    var target = problem.element().name().text();
    var proposed =
        solved(problem).entrySet().stream()
            .map(entry ->
                new DesignRewrite.SolvedFile(
                    entry.getKey().substring(entry.getKey().lastIndexOf('.') + 1),
                    entry.getKey(),
                    new EditorResult.Source(entry.getValue())))
            .toList();
    return DesignOffer.of(
        site,
        solve.binding(),
        problem,
        target,
        solve.solver().component(),
        proposed,
        edits,
        Map.of());
  }
}
