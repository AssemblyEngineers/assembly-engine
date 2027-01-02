package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.CapturedKits;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.lsp.ToolProjection;
import org.assemblyengine.serve.ToolBinding;
import org.junit.jupiter.api.Test;

/// Adapts distinct captured element, file, digest and setting values for a tool.
class WorkerBindingTest {
  @Test
  void suppliesLocalNamesAndResolvesTheFullDigestKeysOfTheSelectedAssembly() {
    var at = new Place.Position("bay/part.ae", 1, 1);
    var kind =
        new EditorResult.Kind(
            "fixture.parts",
            "sample",
            Map.of("ref", "ELEMENT"),
            List.of(),
            List.of(new EditorResult.KindRead("ref", EditorResult.ReadKind.DIGEST, "")),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    var element =
        new EditorResult.Element(
            "bay.part",
            "sample",
            "fixture.parts",
            at,
            at,
            at,
            at,
            Optional.empty(),
            Optional.empty(),
            Map.of("ref", new EditorResult.Value(new JsonString("other"), at, at)));
    var other =
        new EditorResult.Element(
            "bay.other",
            "sample",
            "fixture.parts",
            at,
            at,
            at,
            at,
            Optional.empty(),
            Optional.empty());
    var digest = new EditorResult.Source(new byte[32]);
    var digests = Map.of("bay.part", digest, "bay.other", digest);
    var constraints =
        new EditorResult.SiteConstraints(new EditorResult.Box(0, 0, 0, 1, 1, 1), Map.of());
    var capture =
        new EditorResult.AuthoringCapture(
            Map.of(),
            Map.of("bay.part", Map.of(), "bay.other", Map.of()),
            digests,
            digests,
            Optional.of(constraints));
    var facts =
        new ToolBinding.Facts(
            List.of(element, other),
            List.of(),
            Optional.empty(),
            Optional.of(new EditorResult.RegisteredLoad(Map.of(), List.of(), Optional.empty())),
            Optional.of(capture));
    var binding =
        new ToolBinding(
            "snapshot",
            Optional.of(1),
            Map.of(),
            Map.of(),
            Optional.of(new EditorResult.Metadata(List.of(kind), Map.of(), List.of())),
            facts);
    var value = WorkerBinding.element(binding, element).orElseThrow();
    assertEquals(new Name("part"), value.name());
    var local = WorkerBinding.localBinding(binding, element);
    assertEquals(
        List.of("part", "other"),
        local.elements().stream().map(EditorResult.Element::name).toList());
    assertEquals(32, local.ownDigests().apply("other").length);
    verifyWorldIdentities(binding, element);
  }

  /// The graph and the report refer to the same local names as the extension.
  private static void verifyWorldIdentities(ToolBinding binding, EditorResult.Element element) {
    var order =
        org.assemblyengine.engine.solve.StaleOrder.of(
            binding.facts().elements(), binding.metadata().orElseThrow());
    assertEquals(List.of("bay.other", "bay.part"), order.prerequisites(Set.of("bay.part")));
    assertEquals("data/solved/part.shape", WorkerResult.destination(element.name(), "shape"));
    assertEquals(
        "bay/data/solved/part.shape",
        WorkerBinding.visibleData(
            element.name(), WorkerResult.destination(element.name(), "shape")));
    assertEquals(
        "bay/data/stores/fixture.parts",
        WorkerBinding.visibleData(element.name(), "data/stores/fixture.parts"));
    assertEquals("bay.part", binding.facts().elements().getFirst().name());
    var subject =
        new org.assemblyengine.authoring.api.StopSubject(new Name("part"), new Name("ref"));
    assertEquals(StopSubjects.Resolution.ACCEPTED, StopSubjects.resolve(subject, binding));
    verifyPick(binding);
  }

  /// A world selection keeps the client's identifiers while the extension receives local Names.
  private static void verifyPick(ToolBinding binding) {
    var kind = new Name("sample");
    var handle =
        org.assemblyengine.authoring.api.ToolDeclaration.handles(
            new Name("sample"), List.of(kind), List.of());
    var control =
        new org.assemblyengine.authoring.api.Pick(new Name("targets"), List.of(kind), 1, 1);
    var declaration =
        new org.assemblyengine.authoring.api.ToolDeclaration(
            handle.name(),
            handle.kinds(),
            handle.handles(),
            handle.tool(),
            List.of(control),
            List.of());
    var inputs =
        new ToolInputs(declaration, binding.facts().elements(), WorkerBinding.reader(binding));
    var request =
        ToolRequest.read(
            "ae/tool/pick",
            new JsonObject(
                Map.of(
                    "session",
                    new JsonString("1"),
                    "pick",
                    new JsonString("targets"),
                    "elements",
                    new JsonArray(List.of(new JsonString("bay.other"))))));
    var selection =
        (ToolInputs.Checked.Selection) inputs.pick((ToolRequest.Pick) request.orElseThrow());
    assertEquals(List.of(new Name("other")), selection.names());
    inputs.accept(selection);
    var pick = (JsonObject) inputs.picks().elements().getFirst();
    assertEquals(
        new JsonArray(List.of(new JsonString("bay.other"))), pick.members().get("elements"));
    assertTrue(
        inputs.pick(new ToolRequest.Pick("1", "targets", List.of("other")))
            instanceof ToolInputs.Checked.Refused);
  }

  @Test
  void selectsAnElementUsingTheCapturedSourceAndClientEncoding() {
    var start = new Place.Position("road.ae", 1, 2);
    var element =
        new EditorResult.Element(
            "r",
            "road",
            "fixture.road",
            start,
            start,
            start,
            start,
            Optional.empty(),
            Optional.empty());
    var facts =
        new ToolBinding.Facts(
            List.of(element), List.of(), Optional.empty(), Optional.empty(), Optional.empty());
    var binding =
        new ToolBinding(
            "snapshot",
            Optional.of(1),
            Map.of(),
            Map.of(
                "road.ae", new EditorResult.Source("😀road r {}".getBytes(StandardCharsets.UTF_8))),
            Optional.empty(),
            facts);
    var projection =
        ToolProjection.from(
                new JsonObject(
                    Map.of(
                        "rootUri",
                        new JsonString(Path.of("/site").toUri().toString()),
                        "capabilities",
                        new JsonObject(Map.of()))))
            .orElseThrow();
    assertEquals(
        Optional.of(element),
        WorkerBinding.target(
            binding, projection, new ToolRequest.Target("road.ae", 0, 2, Optional.empty())));
    assertTrue(
        WorkerBinding.target(
                binding, projection, new ToolRequest.Target("road.ae", 0, 1, Optional.empty()))
            .isEmpty());
    assertTrue(
        WorkerBinding.target(
                binding, projection, new ToolRequest.Target("other.ae", 0, 2, Optional.empty()))
            .isEmpty());
  }

  @Test
  void incompleteRetainedInputsAreNotPassedToTheTool() {
    var at = new Place.Position("road.ae", 1, 1);
    var kind =
        new EditorResult.Kind(
            "fixture.road",
            "road",
            Map.of("solved", "DATA_FILE", "refs", "ELEMENTS"),
            List.of(),
            List.of(new EditorResult.KindRead("refs", EditorResult.ReadKind.DIGEST, "")),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    var element =
        new EditorResult.Element(
            "r",
            "road",
            "fixture.road",
            at,
            at,
            at,
            at,
            Optional.empty(),
            Optional.empty(),
            Map.of(
                "solved", new EditorResult.Value(new JsonString("r.bin"), at, at),
                "refs",
                    new EditorResult.Value(
                        new JsonArray(List.of(new JsonString("other"))), at, at)));
    var metadata = new EditorResult.Metadata(List.of(kind), Map.of(), List.of(), List.of());
    var load = new EditorResult.RegisteredLoad(Map.of(), List.of(), Optional.empty());
    var digest = new EditorResult.Source(new byte[32]);
    var noElement = new EditorResult.AuthoringCapture(Map.of(), Map.of(), Map.of(), Map.of());
    var noFile =
        new EditorResult.AuthoringCapture(
            Map.of(), Map.of("r", Map.of()), Map.of("r", digest), Map.of("r", digest));
    var noNamed =
        new EditorResult.AuthoringCapture(
            Map.of("data/r.bin", new EditorResult.Source(new byte[] {1})),
            Map.of("r", Map.of("solved", "data/r.bin")),
            Map.of("r", digest),
            Map.of("r", digest));

    for (var capture : List.of(noElement, noFile, noNamed)) {
      var facts =
          new ToolBinding.Facts(
              List.of(element),
              List.of(),
              Optional.of(List.of()),
              Optional.of(load),
              Optional.of(capture));
      var binding =
          new ToolBinding(
              "snapshot", Optional.of(1), Map.of(), Map.of(), Optional.of(metadata), facts);
      assertTrue(WorkerBinding.element(binding, element).isEmpty());
    }
  }

  @Test
  void honorsThePresenceOfEachDeclaredRecordField() {
    var at = new Place.Position("road.ae", 1, 1);
    var kind =
        new EditorResult.Kind(
            "fixture.road",
            "road",
            Map.of("segments", "RECORDS"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of(
                "segments",
                List.of(
                    new EditorResult.Field("length", "INTEGER", false, List.of()),
                    new EditorResult.Field("smooth", "INTEGER", true, List.of()))));
    var row = new JsonObject(Map.of("length", new JsonInteger(3)));
    var segments = new EditorResult.Value(new JsonArray(List.of(row)), at, at);
    var element =
        new EditorResult.Element(
            "r",
            "road",
            "fixture.road",
            at,
            at,
            at,
            at,
            Optional.empty(),
            Optional.empty(),
            Map.of("segments", segments));

    var metadata = new EditorResult.Metadata(List.of(kind), Map.of(), List.of());
    var load = new EditorResult.RegisteredLoad(Map.of(), List.of(), Optional.empty());
    var digests = Map.of("r", new EditorResult.Source(new byte[32]));
    var capture =
        new EditorResult.AuthoringCapture(Map.of(), Map.of("r", Map.of()), digests, digests);
    var facts =
        new ToolBinding.Facts(
            List.of(element), List.of(), Optional.empty(), Optional.of(load), Optional.of(capture));
    var binding =
        new ToolBinding(
            "snapshot", Optional.of(1), Map.of(), Map.of(), Optional.of(metadata), facts);

    var value = WorkerBinding.element(binding, element).orElseThrow();
    var record = value.record(new Name("segments"), 0);

    var smooth = new Name("smooth");
    var length = new Name("length");
    assertFalse(record.has(smooth));
    assertThrows(IllegalStateException.class, () -> record.integer(smooth));
    assertThrows(IllegalArgumentException.class, () -> record.has(length));
    assertEquals(3, record.integer(length));
  }

  @Test
  void givesAToolTheLocalNamesOfMembersAndRecordFields() {
    var at = new Place.Position("road.ae", 1, 1);
    var names = new EditorResult.LocalNames("guide", EditorResult.NameUse.DEFINES);
    var kind =
        new EditorResult.Kind(
            "fixture.road",
            "road",
            Map.of("main", "NAME", "guides", "RECORDS"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of(
                "guides",
                List.of(
                    new EditorResult.Field("name", "NAME", false, List.of(), Optional.of(names)))),
            Optional.empty(),
            Map.of(),
            EditorResult.Presentation.EMPTY,
            Map.of("main", new EditorResult.LocalNames("guide", EditorResult.NameUse.REFERS)));
    var row = new JsonObject(Map.of("name", new JsonString("deck")));
    var element =
        new EditorResult.Element(
            "r",
            "road",
            "fixture.road",
            at,
            at,
            at,
            at,
            Optional.empty(),
            Optional.empty(),
            Map.of(
                "main", new EditorResult.Value(new JsonString("deck"), at, at),
                "guides", new EditorResult.Value(new JsonArray(List.of(row)), at, at)));
    var digests = Map.of("r", new EditorResult.Source(new byte[32]));
    var capture =
        new EditorResult.AuthoringCapture(Map.of(), Map.of("r", Map.of()), digests, digests);
    var load = new EditorResult.RegisteredLoad(Map.of(), List.of(), Optional.empty());
    var facts =
        new ToolBinding.Facts(
            List.of(element), List.of(), Optional.empty(), Optional.of(load), Optional.of(capture));
    var binding =
        new ToolBinding(
            "snapshot",
            Optional.of(1),
            Map.of(),
            Map.of(),
            Optional.of(new EditorResult.Metadata(List.of(kind), Map.of(), List.of())),
            facts);

    var value = WorkerBinding.element(binding, element).orElseThrow();

    assertEquals(new Name("deck"), value.name(new Name("main")));
    assertEquals(new Name("deck"), value.record(new Name("guides"), 0).name(new Name("name")));
  }

  @Test
  void adaptsTheRetainedValuesAndDeclaredDigestOrder() {
    var at = new Place.Position("road.ae", 1, 1);
    var element =
        new EditorResult.Element(
            "r",
            "road",
            "fixture.road",
            at,
            at,
            at,
            at,
            Optional.empty(),
            Optional.empty(),
            Map.of(
                "width", new EditorResult.Value(new JsonInteger(7), at, at),
                "solved", new EditorResult.Value(new JsonString("r.bin"), at, at),
                "refs",
                    new EditorResult.Value(
                        new JsonArray(List.of(new JsonString("b"), new JsonString("a"))), at, at)));
    var setting =
        new EditorResult.Setting(
            "road_settings",
            "fixture.road",
            at,
            at,
            Map.of("limit", new EditorResult.Value(new JsonInteger(11), at, at)));
    var facts =
        new ToolBinding.Facts(
            List.of(element),
            List.of(setting),
            Optional.of(List.of()),
            Optional.of(registeredRoad()),
            Optional.of(retainedRoadValues()));
    var binding =
        new ToolBinding(
            "snapshot", Optional.of(1), Map.of(), Map.of(), Optional.of(roadMetadata()), facts);

    var value = WorkerBinding.element(binding, element).orElseThrow();
    assertEquals(7, value.integer(new Name("width")));
    assertEquals(ByteBuffer.wrap(new byte[] {8, 9}), value.dataFile(new Name("solved")));
    assertEquals(2, value.digest().get());
    assertEquals(3, value.digestOf(new Name("refs"), 0).get());
    assertEquals(4, value.digestOf(new Name("refs"), 1).get());
    assertEquals(11, value.setting(new Name("limit")).integer());
    assertTrue(value.digest().isReadOnly());
  }

  @Test
  void aRetainedKitMemberGivesTheKitOfItsCapturedFile() {
    var element = kitMemberElement();
    var binding =
        kitMemberBinding(element, "kit plain {\n  version = 1\n  roles = {}\n  legend = {}\n}\n");

    var value = WorkerBinding.element(binding, element).orElseThrow();

    assertEquals(new Name("plain"), value.kit(new Name("kit")).name());
    // The member is still a data file, whose bytes are the kit file's.
    assertEquals('k', value.dataFile(new Name("kit")).get());
  }

  @Test
  void elementsThatNameOneFileReadItOnceAndShareItsBytes() {
    var binding = bindingOfSharedFiles();
    var elements = binding.facts().elements();
    var capture = binding.facts().authoring().orElseThrow();
    var read = new ArrayList<String>();
    var parsed = new ArrayList<String>();
    var held = new TreeMap<String, byte[]>();
    CapturedKits kits = Engine.capturedKits(capture);
    var reader =
        WorkerBinding.reader(
            binding,
            path -> {
              read.add(path);
              byte[] bytes = Objects.requireNonNull(capture.data().get(path)).bytes();
              held.put(path, bytes);
              return bytes;
            },
            (path, bytes, turning) -> {
              parsed.add(path);
              return kits.kit(path, bytes, turning);
            });

    var picked = elements.stream().map(element -> reader.apply(element).orElseThrow()).toList();
    var again = reader.apply(elements.getFirst()).orElseThrow();

    assertEquals(List.of("data/notes.txt", "data/plain.aekit"), read.stream().sorted().toList());
    assertEquals(List.of("data/plain.aekit"), parsed);
    var notes = new Name("notes");
    ByteBuffer first = picked.getFirst().dataFile(notes);
    assertTrue(first.isReadOnly());
    first.get();
    assertEquals(3, picked.getFirst().dataFile(notes).remaining());
    assertEquals(3, picked.getLast().dataFile(notes).remaining());
    // A change to the one array read shows in every element, so none of them holds a copy.
    held.get("data/notes.txt")[0] = 'x';
    for (var element : Stream.concat(picked.stream(), Stream.of(again)).toList()) {
      assertEquals('x', element.dataFile(notes).get(0));
    }
  }

  /// A binding of three elements that all name one kit and one other data file.
  private static ToolBinding bindingOfSharedFiles() {
    var at = new Place.Position("road.ae", 1, 1);
    var files = Map.of("kit", "data/plain.aekit", "notes", "data/notes.txt");
    var elements =
        Stream.of("r", "s", "t")
            .map(name ->
                new EditorResult.Element(
                    name,
                    "road",
                    "fixture.road",
                    at,
                    at,
                    at,
                    at,
                    Optional.empty(),
                    Optional.empty(),
                    Map.of(
                        "kit", new EditorResult.Value(new JsonString("plain.aekit"), at, at),
                        "notes", new EditorResult.Value(new JsonString("notes.txt"), at, at))))
            .toList();
    var kind =
        new EditorResult.Kind(
            "fixture.road",
            "road",
            Map.of("kit", "DATA_FILE", "notes", "DATA_FILE"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of(),
            Optional.empty(),
            Map.of(),
            EditorResult.Presentation.EMPTY,
            Map.of(),
            Set.of("kit"));
    var digests = Map.of("r", digest((byte) 1), "s", digest((byte) 2), "t", digest((byte) 3));
    var capture =
        new EditorResult.AuthoringCapture(
            Map.of(
                "data/plain.aekit",
                new EditorResult.Source(
                    "kit plain {\n  version = 1\n  roles = {}\n  legend = {}\n}\n"
                        .getBytes(StandardCharsets.UTF_8)),
                "data/notes.txt",
                new EditorResult.Source(new byte[] {'o', 'n', 'e'})),
            Map.of("r", files, "s", files, "t", files),
            digests,
            digests);
    var facts =
        new ToolBinding.Facts(
            elements,
            List.of(),
            Optional.of(List.of()),
            Optional.of(registeredRoad()),
            Optional.of(capture));
    var metadata = new EditorResult.Metadata(List.of(kind), Map.of(), List.of(), List.of());
    return new ToolBinding(
        "snapshot", Optional.of(1), Map.of(), Map.of(), Optional.of(metadata), facts);
  }

  @Test
  void aCapturedKitWithAFindingLeavesItsElementIncomplete() {
    var element = kitMemberElement();
    var binding = kitMemberBinding(element, "kit plain {}\n");

    assertTrue(WorkerBinding.element(binding, element).isEmpty());
  }

  private static EditorResult.Element kitMemberElement() {
    var at = new Place.Position("road.ae", 1, 1);
    return new EditorResult.Element(
        "r",
        "road",
        "fixture.road",
        at,
        at,
        at,
        at,
        Optional.empty(),
        Optional.empty(),
        Map.of("kit", new EditorResult.Value(new JsonString("r.aekit"), at, at)));
  }

  /// A binding of one element whose kit member names a captured file of the given text.
  private static ToolBinding kitMemberBinding(EditorResult.Element element, String kit) {
    var kind =
        new EditorResult.Kind(
            "fixture.road",
            "road",
            Map.of("kit", "DATA_FILE"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of(),
            Optional.empty(),
            Map.of(),
            EditorResult.Presentation.EMPTY,
            Map.of(),
            Set.of("kit"));
    var facts =
        new ToolBinding.Facts(
            List.of(element),
            List.of(),
            Optional.of(List.of()),
            Optional.of(registeredRoad()),
            Optional.of(retainedKit(kit)));
    var metadata = new EditorResult.Metadata(List.of(kind), Map.of(), List.of(), List.of());
    return new ToolBinding(
        "snapshot", Optional.of(1), Map.of(), Map.of(), Optional.of(metadata), facts);
  }

  private static EditorResult.AuthoringCapture retainedKit(String kit) {
    var digests = Map.of("r", digest((byte) 2));
    return new EditorResult.AuthoringCapture(
        Map.of("data/r.aekit", new EditorResult.Source(kit.getBytes(StandardCharsets.UTF_8))),
        Map.of("r", Map.of("kit", "data/r.aekit")),
        digests,
        digests);
  }

  private static EditorResult.Metadata roadMetadata() {
    var kind =
        new EditorResult.Kind(
            "fixture.road",
            "road",
            Map.of("width", "INTEGER", "solved", "DATA_FILE", "refs", "ELEMENTS"),
            List.of(),
            List.of(new EditorResult.KindRead("refs", EditorResult.ReadKind.DIGEST, "")),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    var group =
        new EditorResult.Group(
            "fixture.road",
            "road_settings",
            Map.of("limit", "INTEGER"),
            Set.of(),
            Map.of(),
            Map.of());
    return new EditorResult.Metadata(List.of(kind), Map.of(), List.of(), List.of(group));
  }

  private static EditorResult.AuthoringCapture retainedRoadValues() {
    // The references are declared as b, a so lookup by sorted name would reverse these digests.
    var digests = Map.of("r", digest((byte) 2), "a", digest((byte) 4), "b", digest((byte) 3));
    return new EditorResult.AuthoringCapture(
        Map.of("data/r.bin", new EditorResult.Source(new byte[] {8, 9})),
        Map.of("r", Map.of("solved", "data/r.bin"), "a", Map.of(), "b", Map.of()),
        digests,
        digests);
  }

  private static EditorResult.Source digest(byte firstByte) {
    byte[] bytes = new byte[32];
    bytes[0] = firstByte;
    return new EditorResult.Source(bytes);
  }

  private static EditorResult.RegisteredLoad registeredRoad() {
    return new EditorResult.RegisteredLoad(
        Map.of("fixture.road", "sha256:" + "a".repeat(64)),
        List.of("fixture.road"),
        Optional.empty());
  }

  @Test
  void restoresExactSettingDefaultsAndPrefersAWrittenValue() {
    String component = "fixture.road";
    var limit = new Name("limit");
    var facts =
        new EditorResult.MemberPresentation(
            new JsonObject(Map.of("default", new JsonString("3/2"))), Map.of());
    var presentation = new EditorResult.Presentation(Map.of("limit", facts), List.of());
    var group =
        new EditorResult.Group(
            component,
            "road_settings",
            Map.of("limit", "NUMBER"),
            Set.of("limit"),
            Map.of(),
            Map.of(),
            presentation);
    var metadata = new EditorResult.Metadata(List.of(), Map.of(), List.of(), List.of(group));
    var load = registeredRoad();

    var unset = WorkerBinding.settings(metadata, load, List.of()).own(component, limit);
    assertFalse(unset.has());
    assertEquals(new Rational(3, 2), unset.numberOrDefault());

    var at = new Place.Position("settings.ae", 1, 1);
    var written =
        new EditorResult.Setting(
            "road_settings",
            component,
            at,
            at,
            Map.of("limit", new EditorResult.Value(new JsonString("2.5"), at, at)));
    var set = WorkerBinding.settings(metadata, load, List.of(written)).own(component, limit);
    assertTrue(set.has());
    assertEquals(new Rational(5, 2), set.numberOrDefault());
  }
}
