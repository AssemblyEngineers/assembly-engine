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

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.PeerAreaIntersections.Query;
import org.junit.jupiter.api.Test;

/// The historical catalog is fixture data. The actual questions and their replay use the engine.
class PeerHandoverConformanceTest {
  private static final String KIND = "trace";
  private static final EditorResult.Box P = point(0);

  private static EditorResult.Box point(int x) {
    return new EditorResult.Box(x, 64, 0, x, 64, 0);
  }

  /// A negative coordinate omits the element from this copy of the design.
  private static EditorResult.SolvedBinding site(int a, int b) {
    var kind = kind(Map.of(), KIND);
    var elements = new ArrayList<EditorResult.Element>();
    if (a >= 0) elements.add(element(kind, "a", parse("{\"path\":[[" + a + ",64,0]]}").members()));
    if (b >= 0) elements.add(element(kind, "b", parse("{\"path\":[[" + b + ",64,0]]}").members()));
    var base = binding(Map.of(), List.of(kind), elements);
    return new EditorResult.SolvedBinding(
        base.metadata(),
        base.uses(),
        base.constraints(),
        elements,
        List.of(),
        name -> {
          var values =
              elements.stream()
                  .filter(e -> e.name().equals(name))
                  .findFirst()
                  .orElseThrow()
                  .members();
          var print =
              Fingerprint.of(
                  new JsonObject(
                      Map.of("path", Objects.requireNonNull(values.get("path")).value())));
          return HexFormat.of().parseHex(print.digits());
        });
  }

  /// The keeper owns the original dirt. The writer may be elsewhere in the current design while its
  /// accepted footprint still holds P. Only a new accepted answer releases it.
  private record History(String keeper, String writer, String original, String witness) {
    /// An accepted departure schedules restoration. A second departure has no work left.
    History departed(String name) {
      if (!writer.equals(name)) return this;
      return new History(keeper, "", original, witness);
    }

    /// Only a new writer with the accepted witness and the recorded keeper may cancel restoration.
    History claim(String name, Evidence evidence, String observed) {
      if (!evidence.present() || !evidence.membership().contains(keeper)) {
        throw new IllegalArgumentException("missing keeper " + keeper);
      }
      if (!witness.equals(observed) || !evidence.atP().isEmpty() || !writer.isEmpty()) {
        throw new IllegalArgumentException("conflicting claim");
      }
      return new History(keeper, name, original, witness);
    }

    /// A departing keeper transfers its claim to the active writer only after that writer has been
    /// found at P. Without a writer the original is restored once.
    History withdraw(Evidence evidence) {
      if (writer.isEmpty()) return new History("", "", original, witness);
      if (!evidence.present() || !evidence.atP().equals(List.of(writer))) {
        throw new IllegalArgumentException("missing writer " + writer);
      }
      return new History(writer, writer, original, witness);
    }
  }

  /// The three independent questions for a recorded participant and a vacated cell.
  private record Evidence(
      PeerSelections.Saved saved, List<String> membership, List<String> atP, boolean present) {}

  /// Ask about both footprints, counting a repeated point once.
  private static Evidence ask(
      EditorResult.SolvedBinding site, String subject, int current, String participant) {
    var queries = new PeerQueries(site, COMPONENT, subject);
    var names = queries.names(KIND);
    boolean present = queries.lookup(KIND, participant).isPresent();
    queries.near(KIND, new Query(List.of(point(current))));
    var peers =
        queries.near(KIND, new Query(List.of(P))).stream().map(EditorResult.Element::name).toList();
    var saved = PeerSelections.read(queries.selections(), "", Set.of());
    assertEquals(
        new PeerSelections.Replay(true, queries.comparisons()), saved.replay(site, subject));
    return new Evidence(saved, names, peers, present);
  }

  @Test
  void vacatingAndReoccupyingTheSameCellDoesNotLoseTheDistantKeeper() {
    var initial = new History("a", "a", "dirt", "stone");
    var left = site(100, 200);
    var move = ask(left, "a", 100, "b");
    assertEquals(List.of(), move.atP());
    var restore = initial.departed("a");
    assertEquals("", restore.writer());
    var arrived = site(100, 0);
    var incoming = ask(arrived, "b", 0, restore.keeper());
    assertEquals(List.of(), incoming.atP());
    assertEquals(List.of("a"), incoming.membership());
    assertTrue(incoming.present());
    assertEquals("stone", restore.witness());
    var held = restore.claim("b", incoming, "stone");
    assertThrows(IllegalArgumentException.class, () -> restore.claim("b", incoming, "brick"));
    assertFalse(move.saved().replay(arrived, "a").matches());
    var repeated = ask(arrived, "a", 100, held.writer());
    assertEquals(List.of("b"), repeated.atP());
    assertTrue(repeated.present());
    assertEquals("dirt", held.original());
    assertEquals("a", held.keeper());
    assertEquals("b", held.writer());
    assertTrue(incoming.saved().replay(arrived, "b").matches());
    assertTrue(repeated.saved().replay(arrived, "a").matches());
    var gone = ask(left, "a", 100, held.writer());
    assertEquals(List.of(), gone.atP());
    assertTrue(gone.present());
    assertFalse(repeated.saved().replay(left, "a").matches());
    var missingWriter = ask(site(100, -1), "a", 100, held.writer());
    var missingKeeper = ask(site(-1, 0), "b", 0, held.keeper());
    assertFalse(missingWriter.present());
    assertFalse(missingKeeper.present());
    assertEquals(
        "missing writer b",
        assertThrows(IllegalArgumentException.class, () -> held.withdraw(missingWriter))
            .getMessage());
    assertEquals(
        "missing keeper a",
        assertThrows(
                IllegalArgumentException.class, () -> restore.claim("b", missingKeeper, "stone"))
            .getMessage());
    var transferred = held.withdraw(repeated);
    assertEquals(new History("b", "b", "dirt", "stone"), transferred);
    var last = transferred.departed("b");
    assertEquals("", last.writer());
    var empty = last.withdraw(gone);
    assertEquals(new History("", "", "dirt", "stone"), empty);
    assertEquals(empty, empty.departed("b").withdraw(gone));
    assertEquals(held, held.departed("a"));
    assertEquals(restore, held.departed("b"));
  }
}
