package org.assemblyengine.engine.solve;

import static org.assemblyengine.engine.plan.SolverInputSites.parse;
import static org.assemblyengine.engine.solve.PeerPlaceSites.COMPONENT;
import static org.assemblyengine.engine.solve.PeerPlaceSites.binding;
import static org.assemblyengine.engine.solve.PeerPlaceSites.element;
import static org.assemblyengine.engine.solve.PeerPlaceSites.kind;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.junit.jupiter.api.Test;

/// Validate saved authority independently of the worker and binding.
class PeerEndsConformanceTest {
  private static final String DIGEST = "a".repeat(64);
  private static final String A = "[\"a\",\"" + DIGEST + "\"]";
  private static final String B = "[\"b\",\"" + DIGEST + "\"]";
  private static final String ROOT = "[\"target\",\"trace\",\"path\",null,[" + A + "]]";

  private static String origin(String subject) {
    return "[\"peerEnds\",\"fixture.near\",\"trace\",[\"" + subject + "\",\"path\"]]";
  }

  private static String row(String subject, String parents, String peer) {
    return "[\"" + subject + "\",\"trace\",\"path\",[" + parents + "],[" + peer + "]]";
  }

  private static boolean readable(String rows) {
    var context =
        parse(
            """
            {"bounds":[[0,0,0],[1,1,1]],"groups":[],"member":"answer",
             "peerEnds":["fixture.near",[%s]]}
            """
                .formatted(rows));
    return SolvedData.read(SolvedData.write(CanonicalJson.write(context), new byte[0])).isPresent();
  }

  @Test
  void aRootedRevisitIsValidButANameFromAnotherAnswerCannotGrantAuthority() {
    var b = row("b", origin("a"), A);
    var a = row("a", origin("b") + "," + origin("target"), B);
    assertTrue(readable(a + "," + b + "," + ROOT));
    assertFalse(readable(row("a", origin("b"), B) + "," + b + "," + ROOT));
    assertFalse(readable(a + "," + ROOT));
    assertFalse(readable(a + "," + row("b", origin("a"), "") + "," + ROOT));
    assertFalse(readable(row("a", origin("target") + "," + origin("target"), B) + "," + ROOT));
    assertFalse(readable(row("a", origin("target") + "," + origin("b"), B) + "," + b + "," + ROOT));
    assertFalse(
        readable(
            row("a", origin("target").replace("fixture.near", "fixture.other"), B) + "," + ROOT));
  }

  @Test
  void malformedRowsFailBeforeBinding() {
    for (var rows :
        List.of(
            "",
            ROOT + "," + ROOT,
            ROOT + "," + row("a", origin("target"), B),
            ROOT.replace("null", "[]"),
            ROOT.replace("null", "null,1"),
            ROOT.replace(A, A + "," + A),
            ROOT.replace(A, B + "," + A),
            ROOT.replace(DIGEST, "invalid"),
            ROOT.replace("target", "a"),
            ROOT.replace("path", "bad member"),
            ROOT.replace("path", "path\",\"extra"))) {
      assertFalse(readable(rows), rows);
    }
  }

  /// Changing the declaration can make every place unknown without changing any written end.
  private static EditorResult.SolvedBinding site(String geometry, String reach) {
    var declaration =
        parse(
                """
                {"geometry":%s,"reach":%s,"defaults":{"path":[[0,0,0]]}}
                """
                    .formatted(geometry, reach))
            .members();
    var trace = kind(declaration, "trace");
    var other = kind(declaration, "mark");
    var line = parse("{\"path\":[[0,0,0],[2,0,0]]}").members();
    var crossing = parse("{\"path\":[[-1,0,0],[0,0,0],[1,0,0]]}").members();
    var base =
        binding(
            declaration,
            List.of(trace, other),
            List.of(
                element(trace, "target", line),
                element(trace, "hit", line),
                element(trace, "cross", crossing),
                element(trace, "omitted", Map.of()),
                element(other, "different", line)));
    return new EditorResult.SolvedBinding(
        base.metadata(),
        base.uses(),
        base.constraints(),
        base.elements(),
        List.of(),
        name -> new byte[32]);
  }

  @Test
  void placesAndDefaultsDoNotChangeContactsAndChangedDeclarationsGoStale() {
    var base = site("{\"path\":\"POSITIONS\"}", "[0,0,0]");
    var queries = new PeerQueries(base, COMPONENT, "target");
    assertEquals(
        List.of("hit"),
        queries.atEnds("path").peers().stream().map(EditorResult.Element::name).toList());
    assertEquals(3, queries.comparisons());
    var saved = PeerSelections.read(queries.selections(), "", Set.of());
    for (var current :
        List.of(base, site("null", "[0,0,0]"), site("{\"path\":\"POSITIONS\"}", "[10,0,0]"))) {
      assertEquals(new PeerSelections.Replay(true, 3), saved.replay(current, "target"));
    }
    assertFalse(saved.replay(base, "different").matches());
    assertFalse(saved.replay(base, "missing").matches());
    assertFalse(saved.replay(base, "hit").matches());
    assertThrows(IllegalArgumentException.class, () -> queries.atEnds("span"));
    assertEquals(3, queries.comparisons());
  }
}
