package org.assemblyengine.engine.solve;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.ValueDeclarations;
import org.assemblyengine.extension.api.ValueDeclarations.Publication;
import org.assemblyengine.extension.api.ValueKey;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// The defining component can read a value from a publisher it has no dependency on.
class ValueQueriesConformanceTest {
  private static final Name RESULT = new Name("result");
  private static final Name SOURCES = new Name("sources");
  private static final ValueKey MARKS =
      new ValueKey("test.spark", new Name("marks"), ValueKey.Type.POSITIONS, 1);
  private static final ValueDeclarations READER =
      new ValueDeclarations(List.of(), List.of(MARKS), List.of(SOURCES));
  private static final Place.Position AT = new Place.Position("east/design.ae", 1, 1);
  private static final ElementScope SCOPE = ElementScope.of("east");
  private static final List<Position> POSITIONS =
      List.of(new Position(1, 4, 2), new Position(3, 4, 2));

  /// The producer can change its payload without changing the value read by its consumer.
  private static ValueEvidence producer(int limit, List<Position> positions) {
    var declaration = new Publication(RESULT, MARKS, limit);
    var published = PublishedValue.positions(declaration, positions);
    return new ValueEvidence(
        "east.a",
        "result",
        "test.glow",
        "source",
        "test.glow",
        new ValueDeclarations(List.of(declaration), List.of(), List.of()),
        List.of(published),
        Map.of());
  }

  /// Keep the reference's second position significant.
  private static EditorResult.SolvedBinding binding(ValueDeclarations source) {
    var kinds = List.of(kind("test.spark", "reader", READER), kind("test.glow", "source", source));
    var members =
        Map.of(
            "sources",
            new EditorResult.Value(
                new JsonArray(List.of(new JsonString("d"), new JsonString("a"))), AT, AT));
    var elements =
        List.of(
            new EditorResult.Element(
                "a",
                "source",
                "test.glow",
                AT,
                AT,
                AT,
                AT,
                Optional.empty(),
                Optional.empty(),
                Map.of()),
            new EditorResult.Element(
                "b",
                "reader",
                "test.spark",
                AT,
                AT,
                AT,
                AT,
                Optional.empty(),
                Optional.empty(),
                members));
    var bounds = new EditorResult.Box(0, 0, 0, 15, 15, 15);
    return new EditorResult.SolvedBinding(
        new EditorResult.Metadata(kinds, Map.of(), List.of()),
        List.of("test.spark", "test.glow"),
        new EditorResult.SiteConstraints(bounds, Map.of()),
        elements,
        List.of());
  }

  /// Supply full member declarations and the values owned by each kind.
  private static EditorResult.Kind kind(String owner, String name, ValueDeclarations values) {
    return new EditorResult.Kind(
        owner,
        name,
        Map.of("sources", "ELEMENTS", "result", "DATA_FILE"),
        List.of(),
        List.of(),
        Optional.empty(),
        Set.of("sources", "result"),
        Map.of(),
        Map.of(),
        Optional.of(Set.of("result")),
        Map.of(),
        EditorResult.Presentation.EMPTY,
        Map.of(),
        Set.of(),
        Optional.empty(),
        Optional.empty(),
        List.of(),
        Map.of(),
        values);
  }

  private static ValueQueries queries(ValueEvidence source) {
    return new ValueQueries(
        binding(source.declarations()), SCOPE, "b", "test.spark", (_, _) -> Optional.of(source));
  }

  @Test
  void refusesTruncatedAnswersAndForeignSolverAuthority() {
    var first = producer(17, POSITIONS);
    var query = queries(first);
    var source = query.reference(SOURCES, 1);
    query.ask(source, MARKS, ValueQueries.Mode.REQUIRED);
    var rows = new java.util.LinkedHashMap<>(query.observations());
    rows.replaceAll((question, answer) ->
        question.equals(source.origin())
            ? answer
            : new JsonArray(List.of(new JsonString("known"))));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new ValueEvidence(
                "east.b", "result", "test.spark", "reader", "test.spark", READER, List.of(), rows));
    var foreign =
        new ValueQueries(
            binding(first.declarations()), SCOPE, "b", "test.other", (_, _) -> Optional.of(first));
    assertThrows(
        IllegalArgumentException.class,
        () -> foreign.ask(foreign.reference(SOURCES, 1), MARKS, ValueQueries.Mode.REQUIRED));
  }

  @Test
  void replaysOnlyTheSelectedProjection() {
    var first = producer(17, POSITIONS);
    var query = queries(first);
    var source = query.reference(SOURCES, 1);
    assertEquals("a", source.name());
    var value = query.ask(source, MARKS, ValueQueries.Mode.REQUIRED).orElseThrow();
    assertEquals(first.publication(MARKS).fingerprint(), value.fingerprint());
    query.ask(source, MARKS, ValueQueries.Mode.REQUIRED);
    assertEquals(2, query.observations().size());
    var record =
        new ValueEvidence(
            "east.b",
            "result",
            "test.spark",
            "reader",
            "test.spark",
            READER,
            List.of(),
            query.observations());
    var restored = ValueEvidence.read(record.encode());
    assertEquals(Set.of("east.a"), queries(first).dependencies(restored));
    var count = new AtomicInteger();
    var replay =
        new ValueQueries(
            binding(first.declarations()),
            SCOPE,
            "b",
            "test.spark",
            (_, _) -> {
              count.incrementAndGet();
              return Optional.of(first);
            });
    assertTrue(replay.mismatch(restored).isEmpty());
    assertEquals(1, count.get());
    assertTrue(queries(producer(17, List.of())).mismatch(restored).isPresent());
    assertTrue(queries(producer(17, POSITIONS.reversed())).mismatch(restored).isEmpty());
  }

  @Test
  void distinguishesAbsentOversizeAndStale() {
    var absent =
        new ValueQueries(
            binding(ValueDeclarations.none()),
            SCOPE,
            "b",
            "test.spark",
            (_, _) -> Optional.empty());
    assertTrue(
        absent.ask(absent.reference(SOURCES, 1), MARKS, ValueQueries.Mode.OPTIONAL).isEmpty());
    var large = producer(16, POSITIONS);
    var query = queries(large);
    var source = query.reference(SOURCES, 1);
    assertTrue(query.ask(source, MARKS, ValueQueries.Mode.OPTIONAL).orElseThrow().unavailable());
    var failure =
        assertThrows(
            IllegalArgumentException.class,
            () -> query.ask(source, MARKS, ValueQueries.Mode.REQUIRED));
    assertTrue(failure.getMessage().contains("east.a"));
    assertTrue(failure.getMessage().contains("17 bytes, limit 16"));
    var stale =
        new ValueQueries(
            binding(large.declarations()), SCOPE, "b", "test.spark", (_, _) -> Optional.empty());
    var wait =
        assertThrows(
            ValueQueries.Wait.class,
            () -> stale.ask(stale.reference(SOURCES, 1), MARKS, ValueQueries.Mode.OPTIONAL));
    var rows = wait.evidence().elements();
    var selection = ((JsonArray) rows.getFirst()).elements();
    var read = ((JsonArray) rows.getLast()).elements();
    assertEquals(source.origin(), selection.getFirst());
    assertEquals(new JsonString("east.a"), selection.getLast());
    assertEquals(source.origin(), ((JsonArray) read.getFirst()).elements().get(1));
    assertEquals(
        new JsonArray(List.of(new JsonString("stale"), new JsonString("missing"))), read.getLast());
  }

  @Test
  void rejectsUnknownVersionsBeforeLoadingTheProducer() {
    var declaration =
        new Publication(RESULT, new ValueKey("test.spark", MARKS.name(), MARKS.type(), 2), 17);
    var query =
        new ValueQueries(
            binding(new ValueDeclarations(List.of(declaration), List.of(), List.of())),
            SCOPE,
            "b",
            "test.spark",
            (_, _) -> Optional.empty());
    var failure =
        assertThrows(
            IllegalArgumentException.class,
            () -> query.ask(query.reference(SOURCES, 1), MARKS, ValueQueries.Mode.REQUIRED));
    assertTrue(failure.getMessage().contains("version 1"));
    assertTrue(failure.getMessage().contains("version 2"));
  }

  @Test
  void keepsTheRecordInsideTheCheckedEnvelope() {
    var source = producer(17, POSITIONS);
    var context =
        "{\"bounds\":[[0,0,0],[15,15,15]],\"groups\":[],\"member\":\"result\",\"protections\":[]}"
            .getBytes(StandardCharsets.UTF_8);
    var payload = new byte[] {7, 8, 9};
    var file = SolvedData.write(context, payload, source);
    var checked = SolvedData.read(file).orElseThrow();
    assertArrayEquals(payload, checked.payload());
    assertEquals(source.encode(), checked.values().orElseThrow().encode());
    assertFalse(
        SolvedData.read(SolvedData.write(context, payload)).orElseThrow().values().isPresent());
    file[8] = 1;
    assertTrue(SolvedData.read(file).isEmpty());
  }
}
