package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.authoring.api.Problem.ValueMode;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.ValueAnswer;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.ValueDeclarations;
import org.assemblyengine.extension.api.ValueKey;
import org.assemblyengine.serve.ToolBinding;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Solver callbacks cannot turn a refusal into a successful offer by catching it.
class WorkerValuesTest {
  private static final Name MEMBER = new Name("source");
  private static final Name RESULT = new Name("result");
  private static final ValueKey LEVEL =
      new ValueKey("test.spark", new Name("level"), ValueKey.Type.INTEGER, 1);
  private static final ValueDeclarations READS =
      new ValueDeclarations(List.of(), List.of(LEVEL), List.of(MEMBER));

  @Test
  void keepsAuthorityInsideOneProblem(@TempDir Path root) throws IOException {
    var world = world(root);
    var reader = worker(world, READS);
    var source = reader.reference(MEMBER, 0);
    assertEquals(new ValueAnswer.Absent(), reader.value(source, LEVEL, ValueMode.OPTIONAL));
    var other = worker(world, READS);
    assertThrows(
        IllegalArgumentException.class, () -> other.value(source, LEVEL, ValueMode.OPTIONAL));
    assertThrows(IllegalArgumentException.class, () -> other.check(solution()));
    assertThrows(
        IllegalArgumentException.class, () -> reader.value(source, LEVEL, ValueMode.REQUIRED));
    assertThrows(IllegalArgumentException.class, () -> reader.check(solution()));
  }

  @Test
  void refusesCaughtPublicationFaultsAndUndeclaredFeatures(@TempDir Path root) throws IOException {
    var world = world(root);
    var declaration = new ValueDeclarations.Publication(RESULT, LEVEL, 2);
    var publisher =
        worker(world, new ValueDeclarations(List.of(declaration), List.of(), List.of()));
    var number = new ValueAnswer.IntegerValue(6);
    publisher.publish(RESULT, LEVEL, number);
    assertThrows(IllegalArgumentException.class, () -> publisher.publish(RESULT, LEVEL, number));
    assertThrows(IllegalArgumentException.class, () -> publisher.check(solution()));
    var legacy = worker(null, ValueDeclarations.none());
    assertThrows(IllegalArgumentException.class, () -> legacy.reference(MEMBER, 0));
    assertThrows(IllegalArgumentException.class, () -> legacy.check(solution()));
    var undeclared = worker(world, ValueDeclarations.none());
    assertThrows(IllegalArgumentException.class, () -> undeclared.members(new Name("plain")));
    assertThrows(IllegalArgumentException.class, () -> undeclared.check(solution()));
  }

  private static Solution solution() {
    return new Solution(RESULT, ByteBuffer.allocate(0), "result", List.of());
  }

  /// The second element has no publication, so its optional lookup needs no file.
  private static EditorResult.Kind reader(ValueDeclarations declarations) {
    return new EditorResult.Kind(
        "test.spark",
        "reader",
        Map.of("source", "ELEMENT", "result", "DATA_FILE"),
        List.of(),
        List.of(),
        Optional.empty(),
        Set.of("result"),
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
        declarations);
  }

  private static WorkerValues worker(@Nullable WorldLayout world, ValueDeclarations declarations) {
    var at = new Place.Position("east/design.ae", 1, 1);
    var reader = reader(declarations);
    var plain =
        new EditorResult.Kind(
            "test.spark",
            "plain",
            Map.of(),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of(),
            Optional.of(Set.of()));
    var metadata = new EditorResult.Metadata(List.of(reader, plain), Map.of(), List.of());
    var members = Map.of("source", new EditorResult.Value(new JsonString("a"), at, at));
    var target =
        new EditorResult.Element(
            "east.b",
            "reader",
            "test.spark",
            at,
            at,
            at,
            at,
            Optional.empty(),
            Optional.empty(),
            members);
    var producer =
        new EditorResult.Element(
            "east.a",
            "plain",
            "test.spark",
            at,
            at,
            at,
            at,
            Optional.empty(),
            Optional.empty(),
            Map.of());
    var facts =
        new ToolBinding.Facts(
            List.of(target, producer),
            List.of(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty());
    var capture =
        new ToolBinding(
            "id", Optional.of(1), Map.of(), Map.of(), Optional.of(metadata), facts, true);
    var constraints =
        new EditorResult.SiteConstraints(new EditorResult.Box(0, 0, 0, 1, 1, 1), Map.of());
    var binding =
        new EditorResult.SolvedBinding(
            metadata,
            List.of("test.spark"),
            constraints,
            facts.elements().stream().map(WorkerBinding::localElement).toList(),
            List.of());
    return new WorkerValues(capture, reader, target, binding, "test.spark", world);
  }

  /// Use a real feature declaration to exercise the worker's gate.
  private static WorldLayout world(Path root) throws IOException {
    Files.createDirectories(root.resolve("east"));
    Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(root.resolve("world.ae"), "world hall { language = 1 format = 2 }");
    Files.writeString(
        root.resolve("east/assembly.ae"),
        "assembly east { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");
    Files.writeString(
        root.resolve(".ae-world/format.json"),
        "{\"features\":[\"published_values\"],\"format\":2,\"world\":\"hall\"}");
    return WorldLayout.open(root);
  }
}
