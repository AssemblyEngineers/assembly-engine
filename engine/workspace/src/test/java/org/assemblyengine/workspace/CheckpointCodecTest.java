package org.assemblyengine.workspace;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Origin;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.SourceChain;
import org.assemblyengine.engine.core.SourceRange;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/// Checkpoint values preserve canonical bytes and captured state without demanding design cells.
class CheckpointCodecTest {
  private static final int SITE_ORIGIN = 0;
  private static final int SITE_LIMIT = 20;
  private static final int ZETA_MIN = 1;
  private static final int ZETA_MAX = 2;
  private static final int ALPHA_MIN = 8;
  private static final int ALPHA_MAX = 9;
  private static final int UNIT = 1;
  private static final int CHECKPOINT_SCHEMA_VERSION = 1;
  private static final int DIGEST_LENGTH = 64;
  @TempDir Path site;

  @Test
  void base64LengthChecksTheIndexedOutputBoundary() {
    assertEquals(2_147_483_644, CheckpointCodec.checkedBase64Length(1_610_612_733));
    assertThrows(
        CheckpointCodec.ResourceFailure.class,
        () -> CheckpointCodec.checkedBase64Length(1_610_612_734));
    assertEquals(0, CheckpointCodec.checkedBase64Length(0));
    assertEquals(4, CheckpointCodec.checkedBase64Length(1));
  }

  @Test
  void checkpointVersionIsIndependentOfTheCompileAndBufferVersions() {
    var snapshot = new BoundSnapshot("snap", Map.of(), Map.of(), List.of());
    String expected =
        "{\"compile\":null,\"elements\":[],\"format\":1,\"id\":\"snap\",\"inputs\":null,\"metadata\":null,\"settings\":[],\"sources\":{},\"versions\":{}}";

    assertArrayEquals(
        expected.getBytes(StandardCharsets.UTF_8),
        CanonicalJson.write(CheckpointCodec.write(snapshot)));
    BoundSnapshot back = CheckpointCodec.read(CheckpointCodec.write(snapshot));
    assertEquals(snapshot, back);
    assertInstanceOf(BoundSnapshot.Unknown.class, back.availability());
    assertTrue(back.registeredLoad().isEmpty());
    assertTrue(back.authoring().isEmpty());
    assertTrue(back.blocking().isEmpty());
  }

  @Test
  void whatTheCompileFoundIsKeptWithoutCells() {
    var at = new Place.Position("a.ae", 3, 4);
    var cells = new FindingCells(List.of(new FindingCells.Cell(1, 2, 3)), 0);
    var stale = new Finding.Named(Code.SOLVED_DATA, Cause.STALE, at, "trunk");
    var waiting = Finding.Named.dependency(Place.NONE, "bridge", Finding.Propagation.PENDING_SOLVE);
    var spelling =
        new Finding.Named(
            Code.RESERVED_PATH_SPELLING,
            Cause.NOT_ACCEPTED,
            new Place.WholeFile("site.ae"),
            "data/Stores");
    var refused =
        new Finding.Named(Code.LOWERING, Cause.REFUSED, at, "cut", FindingCells.NONE, "too steep");
    var falling = new Finding.Named(Code.PHYSICAL_FALLING, Cause.FALLING, Place.NONE, "cut", cells);
    var found =
        new EditorResult.Blocking(true, List.of(stale, waiting, spelling, refused, falling));
    var snapshot = new BoundSnapshot("snap", Map.of(), Map.of(), List.of()).reporting(found);

    var back = CheckpointCodec.read(CheckpointCodec.write(snapshot)).blocking().orElseThrow();

    var kept = new Finding.Named(Code.PHYSICAL_FALLING, Cause.FALLING, Place.NONE, "cut");
    assertEquals(
        new EditorResult.Blocking(true, List.of(stale, waiting, spelling, refused, kept)), back);
    var none = new EditorResult.Blocking(false, List.of());
    assertEquals(
        Optional.of(none),
        CheckpointCodec.read(CheckpointCodec.write(snapshot.reporting(none))).blocking());
  }

  @Test
  void markedFindingsRetainTheOrderOfWrittenSites() {
    var start = new Place.Position("main.ae", 1, 1);
    var end = new Place.Position("main.ae", 1, 4);
    var marks =
        List.of(
            new Origin("Instance", new SourceRange(start, end)),
            new Origin("Definition", new SourceRange(start, end)));
    var finding =
        new Finding.Plain(Code.SYNTAX, Cause.UNEXPECTED_END, start, "expected", "", marks);
    var blocking = new EditorResult.Blocking(false, List.of(finding));
    var snapshot = new BoundSnapshot("snap", Map.of(), Map.of(), List.of()).reporting(blocking);
    assertEquals(
        blocking, CheckpointCodec.read(CheckpointCodec.write(snapshot)).blocking().orElseThrow());
  }

  @Test
  void templateAdviceSurvivesTheCheckpointWithoutChangingTheMessage() {
    String message = "`ink` never uses its input `n`.";
    var finding =
        new Finding.Plain(
            Code.TEMPLATE_INPUT,
            Cause.UNUSED_INPUT,
            new Place.Position("main.ae", 1, 1),
            message,
            "",
            List.of(),
            "Use `$n` in the template or remove the input.");
    var blocking = new EditorResult.Blocking(false, List.of(finding));
    var snapshot = new BoundSnapshot("snap", Map.of(), Map.of(), List.of()).reporting(blocking);
    var restored = CheckpointCodec.read(CheckpointCodec.write(snapshot)).blocking().orElseThrow();
    assertEquals(blocking, restored);
    assertEquals(message, restored.findings().getFirst().message());
  }

  @Test
  void anUnpairedSurrogateOfAFindingIsWrittenAsTheReplacementCharacter() {
    char high = 0xD83D;
    char low = 0xDE00;
    String pair = Character.toString(high) + low;
    var refused =
        new Finding.Named(
            Code.LOWERING,
            Cause.REFUSED,
            new Place.Position("a" + low, 3, 4),
            "cut" + high,
            FindingCells.NONE,
            pair + " then " + low + high + pair + high);
    var syntax =
        new Finding.Plain(
            Code.SYNTAX, Cause.UNEXPECTED_END, new Place.WholeFile(high + "b"), "expected " + high);
    var snapshot =
        new BoundSnapshot("snap", Map.of(), Map.of(), List.of())
            .reporting(new EditorResult.Blocking(true, List.of(refused, syntax)));

    var encoded = CheckpointCodec.write(snapshot);
    var back = CheckpointCodec.read(encoded).blocking().orElseThrow().findings();

    String mark = Character.toString(0xFFFD);
    assertEquals(
        List.of(
            new Finding.Named(
                Code.LOWERING,
                Cause.REFUSED,
                new Place.Position("a" + mark, 3, 4),
                "cut" + mark,
                FindingCells.NONE,
                pair + " then " + mark + mark + pair + mark),
            new Finding.Plain(
                Code.SYNTAX,
                Cause.UNEXPECTED_END,
                new Place.WholeFile(mark + "b"),
                "expected " + mark)),
        back);
  }

  /// A checkpoint of one lowered element with no members, holding the runs.
  private static BoundSnapshot withRuns(List<CellRuns.Run> runs) {
    var at = new Place.Position("a.ae", 1, 1);
    var element =
        new EditorResult.Element(
            "wall", "cells", "kernel", at, at, at, at, Optional.empty(), Optional.empty());
    return new BoundSnapshot(
        "snap",
        Map.of("a.ae", 1),
        Map.of("a.ae", new EditorResult.Source(new byte[] {1})),
        List.of(new BoundSnapshot.Entry(element, Optional.of(runs))));
  }

  @Test
  void aTakenRunKeepsItsTakingElementAndOtherRunsKeepTheirBytes() {
    var stone = Optional.of("minecraft:stone");
    var plain = new CellRuns.Run(0, 0, 0, 2, EditorResult.Role.WRITE, stone, Optional.empty());
    var taken =
        new CellRuns.Run(2, 0, 0, 2, EditorResult.Role.WRITE, stone, Optional.of("doorway"));
    var snapshot = withRuns(List.of(plain, taken));

    var encoded = CheckpointCodec.write(snapshot);
    String bytes = new String(CanonicalJson.write(encoded), StandardCharsets.UTF_8);

    assertEquals(1, bytes.split("takenBy", -1).length - 1);
    assertTrue(bytes.contains("\"takenBy\":\"doorway\""));
    var back = CheckpointCodec.read(encoded);
    assertEquals(List.of(plain, taken), back.elements().getFirst().runs().orElseThrow());
  }

  @Test
  void aRunWrittenBeforeTakenByExistedReadsWithNoTakingElement() {
    var run = new CellRuns.Run(0, 0, 0, 2, EditorResult.Role.WRITE, Optional.of("minecraft:stone"));
    var snapshot = withRuns(List.of(run));

    var back = CheckpointCodec.read(CheckpointCodec.write(snapshot));

    assertEquals(
        Optional.empty(), back.elements().getFirst().runs().orElseThrow().getFirst().takenBy());
    assertFalse(
        new String(CanonicalJson.write(CheckpointCodec.write(snapshot)), StandardCharsets.UTF_8)
            .contains("takenBy"));
  }

  @Test
  void retainedMetadataKeepsTheIdOfEachLockedLibrary() {
    var metadata =
        new EditorResult.Metadata(
            List.of(),
            Map.of(".ae/libraries/locked", List.of()),
            List.of(),
            List.of(),
            EditorResult.BlockStates.NONE,
            Map.of("fixture.halls", ".ae/libraries/locked"));

    var encoded = RestartMetadata.write(metadata);

    assertEquals(metadata, RestartMetadata.read(encoded));
  }

  @Test
  void retainedKindsDistinguishKnownSolvedDeclarationsFromLegacyOmissions() {
    var known =
        new EditorResult.Kind(
            "fixture",
            "route",
            Map.of("solution", "DATA_FILE", "raw", "DATA_FILE"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of("solution", "raw"),
            Map.of(),
            Map.of(),
            Optional.of(Set.of("solution")));
    var legacy =
        new EditorResult.Kind(
            "fixture",
            "old",
            Map.of(),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    var metadata = new EditorResult.Metadata(List.of(known, legacy), Map.of(), List.of());

    var encoded = RestartMetadata.write(metadata);
    assertEquals(metadata, RestartMetadata.read(encoded));
    var root = (JsonObject) encoded;
    var kinds = (JsonArray) root.members().get("kinds");
    var first = (JsonObject) kinds.elements().getFirst();
    var invalid = new LinkedHashMap<>(first.members());
    invalid.put("solved", new JsonArray(List.of(new JsonString("raw"), new JsonString("raw"))));
    var changed = new LinkedHashMap<>(root.members());
    changed.put("kinds", new JsonArray(List.of(new JsonObject(invalid))));
    assertThrows(IllegalStateException.class, () -> RestartMetadata.read(new JsonObject(changed)));
  }

  /// Rejects every ordered pair of duplicate declarations at the checkpoint read boundary.
  @ParameterizedTest(name = "{0}, then {1}")
  @CsvSource({
    "OMITTED, OMITTED",
    "OMITTED, EMPTY",
    "OMITTED, WITH_MEMBERS",
    "EMPTY, OMITTED",
    "EMPTY, EMPTY",
    "EMPTY, WITH_MEMBERS",
    "WITH_MEMBERS, OMITTED",
    "WITH_MEMBERS, EMPTY",
    "WITH_MEMBERS, WITH_MEMBERS"
  })
  void duplicateKindsAreRefusedForEverySolvedDeclarationPair(
      SolvedDeclaration first, SolvedDeclaration second) {
    var kinds = List.of(roadKind("roads", "road", first), roadKind("roads", "road", second));
    var elements =
        first == SolvedDeclaration.WITH_MEMBERS || second == SolvedDeclaration.WITH_MEMBERS
            ? List.of(roadElement("north", "roads", "road", Set.of("grade")))
            : List.<BoundSnapshot.Entry>of();

    assertInvalidSolvedCheckpoint(
        checkpoint(kinds, elements), "duplicate kind declaration in checkpoint");
  }

  @Test
  void anInterveningKindDoesNotHideADuplicate() {
    var kinds =
        List.of(
            roadKind("roads", "road", SolvedDeclaration.WITH_MEMBERS),
            roadKind("roads", "bridge", SolvedDeclaration.WITH_MEMBERS),
            roadKind("roads", "road", SolvedDeclaration.WITH_MEMBERS));

    assertInvalidSolvedCheckpoint(
        checkpoint(kinds, List.of()), "duplicate kind declaration in checkpoint");
  }

  @Test
  void theSameKindNameInDifferentComponentsIsAccepted() {
    var kinds =
        List.of(
            roadKind("roads", "road", SolvedDeclaration.WITH_MEMBERS),
            roadKind("other", "road", SolvedDeclaration.EMPTY));
    var elements =
        List.of(
            roadElement("north", "roads", "road", Set.of("grade")),
            roadElement("south", "other", "road", Set.of()));
    var encoded = checkpoint(kinds, elements);

    BoundSnapshot decoded = CheckpointCodec.read(encoded);

    assertEquals(kinds, decoded.metadata().orElseThrow().kinds());
    assertEquals(elements, decoded.elements());
  }

  @ParameterizedTest
  @EnumSource(SolvedDeclaration.class)
  void missingElementFactsAreAccepted(SolvedDeclaration declaration) {
    var kind = roadKind("roads", "road", declaration);
    var element = roadElement("north", "roads", "road", Set.of());
    var encoded = checkpoint(List.of(kind), List.of(element));

    BoundSnapshot decoded = CheckpointCodec.read(encoded);

    assertEquals(List.of(kind), decoded.metadata().orElseThrow().kinds());
    assertEquals(List.of(element), decoded.elements());
  }

  /// Rejects a supplied fact for which the element's own kind has no declaration.
  @ParameterizedTest(name = "{0} declares {1} with solved {2}")
  @CsvSource({
    "other, road, WITH_MEMBERS",
    "roads, bridge, WITH_MEMBERS",
    "roads, road, OMITTED",
    "roads, road, EMPTY"
  })
  void solvedFactsNeedADeclarationInTheElementsOwnKind(
      String component, String kindName, SolvedDeclaration declaration) {
    var kind = roadKind(component, kindName, declaration);
    var element = roadElement("north", "roads", "road", Set.of("grade"));

    assertInvalidSolvedCheckpoint(
        checkpoint(List.of(kind), List.of(element)), "undeclared solved member in checkpoint");
  }

  @Test
  void solvedFactsNeedMetadata() {
    var entry = roadElement("north", "roads", "road", Set.of("grade"));
    var snapshot = new BoundSnapshot("snap", Map.of(), Map.of(), List.of(entry));
    var encoded = CheckpointCodec.write(snapshot);
    var legacy = new LinkedHashMap<>(encoded.members());
    legacy.remove("metadata");

    assertInvalidSolvedCheckpoint(encoded, "undeclared solved member in checkpoint");
    assertInvalidSolvedCheckpoint(new JsonObject(legacy), "undeclared solved member in checkpoint");
  }

  @Test
  void everyFactOnEveryElementNeedsItsOwnDeclaration() {
    var kinds =
        List.of(
            roadKind("roads", "road", SolvedDeclaration.WITH_MEMBERS),
            roadKind("other", "road", SolvedDeclaration.EMPTY));
    var valid = roadElement("north", "roads", "road", Set.of("grade"));
    var invalid = roadElement("south", "roads", "road", Set.of("grade", "mesh"));

    assertInvalidSolvedCheckpoint(
        checkpoint(kinds, List.of(valid, invalid)), "undeclared solved member in checkpoint");
  }

  private static void assertInvalidSolvedCheckpoint(JsonObject checkpoint, String message) {
    var failure =
        assertThrows(IllegalArgumentException.class, () -> CheckpointCodec.read(checkpoint));
    assertEquals(message, failure.getMessage());
  }

  private static JsonObject checkpoint(
      List<EditorResult.Kind> kinds, List<BoundSnapshot.Entry> elements) {
    var metadata = new EditorResult.Metadata(kinds, Map.of(), List.of());
    var snapshot = new BoundSnapshot("snap", Map.of(), Map.of(), elements);
    var members = new LinkedHashMap<>(CheckpointCodec.write(snapshot).members());
    members.put("metadata", RestartMetadata.write(metadata));
    return new JsonObject(members);
  }

  /// The three wire forms of a kind's solved declaration.
  private enum SolvedDeclaration {
    OMITTED,
    EMPTY,
    WITH_MEMBERS;

    Optional<Set<String>> members() {
      return switch (this) {
        case OMITTED -> Optional.empty();
        case EMPTY -> Optional.of(Set.of());
        case WITH_MEMBERS -> Optional.of(Set.of("grade", "crown"));
      };
    }
  }

  /// Gives each declaration the same member types so that only its solved list varies.
  private static EditorResult.Kind roadKind(
      String component, String name, SolvedDeclaration declaration) {
    return new EditorResult.Kind(
        component,
        name,
        Map.of("grade", "DATA_FILE", "crown", "DATA_FILE", "mesh", "DATA_FILE"),
        List.of(),
        List.of(),
        Optional.empty(),
        Set.of("grade", "crown", "mesh"),
        Map.of(),
        Map.of(),
        declaration.members());
  }

  /// Supplies retained facts separately from the element's declaration.
  private static BoundSnapshot.Entry roadElement(
      String name, String component, String kind, Set<String> solvedMembers) {
    var facts = new LinkedHashMap<String, EditorResult.SolveState>();
    solvedMembers.forEach(member -> facts.put(member, EditorResult.SolveState.ABSENT));
    var at = new Place.Position("road.ae", UNIT, UNIT);
    var element =
        new EditorResult.Element(
            name,
            kind,
            component,
            at,
            at,
            at,
            at,
            Optional.empty(),
            Optional.empty(),
            Map.of(),
            facts);
    return new BoundSnapshot.Entry(element, Optional.empty());
  }

  @Test
  void retainedRecordFieldsKeepTheirDeclaredPresenceAndOrder() {
    var fields =
        List.of(
            new EditorResult.Field("length", "INTEGER", false, List.of()),
            new EditorResult.Field("smooth", "INTEGER", true, List.of()));
    var kind =
        new EditorResult.Kind(
            "fixture",
            "route",
            Map.of("segments", "RECORDS"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of("segments", fields));
    var metadata = new EditorResult.Metadata(List.of(kind), Map.of(), List.of());

    var retained = RestartMetadata.read(RestartMetadata.write(metadata));

    assertEquals(fields, retained.kinds().getFirst().fields().get("segments"));
  }

  @Test
  void aRetainedIntegerListMemberKeepsItsTypeAndPresence() {
    var kind =
        new EditorResult.Kind(
            "fixture",
            "line",
            Map.of("radius", "INTEGERS", "heights", "INTEGERS"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of("radius"),
            Map.of(),
            Map.of());
    var metadata = new EditorResult.Metadata(List.of(kind), Map.of(), List.of());

    var retained = RestartMetadata.read(RestartMetadata.write(metadata));

    assertEquals(metadata, retained);
    assertEquals("INTEGERS", retained.kinds().getFirst().members().get("radius"));
    assertEquals(Set.of("radius"), retained.kinds().getFirst().optional());
  }

  @Test
  void theMembersThatNameAKitSurviveTheCheckpointAndAreDataFiles() {
    var kind =
        new EditorResult.Kind(
            "fixture",
            "line",
            Map.of("kit", "DATA_FILE", "length", "INTEGER"),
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
    var metadata = new EditorResult.Metadata(List.of(kind), Map.of(), List.of());

    var encoded = (JsonObject) RestartMetadata.write(metadata);

    assertEquals(Set.of("kit"), RestartMetadata.read(encoded).kinds().getFirst().kits());
    var kinds = (JsonArray) encoded.members().get("kinds");
    var values = new LinkedHashMap<>(((JsonObject) kinds.elements().getFirst()).members());
    values.put("kits", new JsonArray(List.of(new JsonString("length"))));
    var changed = new LinkedHashMap<>(encoded.members());
    changed.put("kinds", new JsonArray(List.of(new JsonObject(values))));
    assertThrows(IllegalStateException.class, () -> RestartMetadata.read(new JsonObject(changed)));
  }

  @Test
  void aRetainedPropertiesMemberRoundTripsAndNoStatesAreRestored() {
    var kind =
        new EditorResult.Kind(
            "kernel",
            "cells",
            new java.util.LinkedHashMap<>(
                Map.of("block", "RESOURCE_ID", "properties", "PROPERTIES")),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of("properties"),
            Map.of(),
            Map.of());
    var states =
        new EditorResult.BlockStates(
            Map.of("minecraft:grass_block", Map.of("snowy", List.of("true", "false"))));
    var metadata = new EditorResult.Metadata(List.of(kind), Map.of(), List.of(), List.of(), states);

    var retained = RestartMetadata.read(RestartMetadata.write(metadata));

    assertEquals("PROPERTIES", retained.kinds().getFirst().members().get("properties"));
    assertEquals(EditorResult.BlockStates.NONE, retained.blockStates());
    assertEquals(new EditorResult.Metadata(List.of(kind), Map.of(), List.of()), retained);
  }

  @Test
  void aRecordFieldOfTypePropertiesIsRefused() {
    var kind =
        new EditorResult.Kind(
            "fixture",
            "route",
            Map.of("segments", "RECORDS"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of(
                "segments",
                List.of(new EditorResult.Field("extra", "PROPERTIES", false, List.of()))));
    var metadata = new EditorResult.Metadata(List.of(kind), Map.of(), List.of());

    org.junit.jupiter.api.Assertions.assertThrows(
        RuntimeException.class, () -> RestartMetadata.read(RestartMetadata.write(metadata)));
  }

  @Test
  void capturedPeerAreaRolesRetainTheirBoxDeclarations() {
    var kind =
        new EditorResult.Kind(
            "fixture",
            "cut",
            Map.of("area", "BOX", "areas", "RECORDS"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of("areas", List.of(new EditorResult.Field("box", "BOX", true, List.of()))),
            Optional.empty(),
            Map.of("area", List.of(), "areas", List.of("box")));
    var metadata = new EditorResult.Metadata(List.of(kind), Map.of(), List.of());

    var encoded = (JsonObject) RestartMetadata.write(metadata);
    assertEquals(metadata, RestartMetadata.read(encoded));

    var kinds = (JsonArray) encoded.members().get("kinds");
    var values = new LinkedHashMap<>(((JsonObject) kinds.elements().getFirst()).members());
    values.put("peerAreas", new JsonObject(Map.of("areas", new JsonArray(List.of()))));
    var changed = new LinkedHashMap<>(encoded.members());
    changed.put("kinds", new JsonArray(List.of(new JsonObject(values))));
    assertThrows(IllegalStateException.class, () -> RestartMetadata.read(new JsonObject(changed)));
  }

  @Test
  void capturedPresentationSurvivesTheCheckpointAndRefusesFactsOfNoDeclaration() {
    var facts =
        new JsonObject(Map.of("label", new JsonString("Depth"), "default", new JsonInteger(3)));
    var group =
        new JsonObject(Map.of("id", new JsonString("shape"), "label", new JsonString("Shape")));
    var presentation =
        new EditorResult.Presentation(
            Map.of("depth", new EditorResult.MemberPresentation(facts, Map.of())), List.of(group));
    var kind =
        new EditorResult.Kind(
            "fixture",
            "cut",
            Map.of("depth", "INTEGER"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of("depth"),
            Map.of(),
            Map.of(),
            Optional.empty(),
            Map.of(),
            presentation);
    var metadata = new EditorResult.Metadata(List.of(kind), Map.of(), List.of());

    var encoded = (JsonObject) RestartMetadata.write(metadata);

    assertEquals(metadata, RestartMetadata.read(encoded));
    var kinds = (JsonArray) encoded.members().get("kinds");
    var values = new LinkedHashMap<>(((JsonObject) kinds.elements().getFirst()).members());
    var stray =
        new JsonObject(
            Map.of(
                "members",
                new JsonObject(
                    Map.of(
                        "other",
                        new JsonObject(
                            Map.of(
                                "facts",
                                new JsonObject(Map.of()),
                                "fields",
                                new JsonObject(Map.of()))))),
                "groups",
                new JsonArray(List.of())));
    values.put("presentation", stray);
    var changed = new LinkedHashMap<>(encoded.members());
    changed.put("kinds", new JsonArray(List.of(new JsonObject(values))));
    assertThrows(IllegalStateException.class, () -> RestartMetadata.read(new JsonObject(changed)));
  }

  @Test
  void authoringCaptureSurvivesCheckpointAndCopiesBytes() {
    byte[] file = {1, 2, 3};
    byte[] own = new byte[32];
    byte[] named = new byte[32];
    named[0] = 9;
    var capture =
        new EditorResult.AuthoringCapture(
            Map.of("data/road.bin", new EditorResult.Source(file)),
            Map.of("road", Map.of("solved", "data/road.bin")),
            Map.of("road", new EditorResult.Source(own)),
            Map.of("road", new EditorResult.Source(named)),
            Optional.of(
                new EditorResult.SiteConstraints(
                    new EditorResult.Box(
                        SITE_ORIGIN, SITE_ORIGIN, SITE_ORIGIN, SITE_LIMIT, SITE_LIMIT, SITE_LIMIT),
                    Map.of(
                        "zeta",
                        new EditorResult.Box(
                            ZETA_MIN, ZETA_MIN, ZETA_MIN, ZETA_MAX, ZETA_MAX, ZETA_MAX),
                        "alpha",
                        new EditorResult.Box(
                            ALPHA_MIN, ALPHA_MIN, ALPHA_MIN, ALPHA_MAX, ALPHA_MAX, ALPHA_MAX)))));
    var snapshot =
        new BoundSnapshot(
            "snap",
            Map.of(),
            Map.of(),
            List.of(),
            Optional.of(CHECKPOINT_SCHEMA_VERSION),
            Optional.empty(),
            List.of(),
            Optional.of(
                List.of(
                    new EditorResult.Input(
                        "data", "data/road.bin", Optional.of(Fingerprint.of(file).digits())))),
            new BoundSnapshot.Unknown(),
            Optional.empty(),
            Optional.of(capture));
    file[0] = 8;
    var restored = CheckpointCodec.read(CheckpointCodec.write(snapshot)).authoring().orElseThrow();
    assertArrayEquals(new byte[] {1, 2, 3}, restored.data().get("data/road.bin").bytes());
    assertEquals("data/road.bin", restored.files().get("road").get("solved"));
    assertArrayEquals(own, restored.own().get("road").bytes());
    assertArrayEquals(named, restored.named().get("road").bytes());
    assertEquals(capture.constraints(), restored.constraints());

    var encoded = CheckpointCodec.write(snapshot);
    var authoring = (JsonObject) encoded.members().get("authoring");
    var changed = new LinkedHashMap<>(authoring.members());
    changed.put("data", new JsonObject(Map.of("data/road.bin", new JsonString("BAUG"))));
    var invalid = new LinkedHashMap<>(encoded.members());
    invalid.put("authoring", new JsonObject(changed));
    assertThrows(
        IllegalArgumentException.class, () -> CheckpointCodec.read(new JsonObject(invalid)));

    var legacy = new LinkedHashMap<>(authoring.members());
    legacy.remove("constraints");
    var legacyCheckpoint = new LinkedHashMap<>(encoded.members());
    legacyCheckpoint.put("authoring", new JsonObject(legacy));
    assertTrue(
        CheckpointCodec.read(new JsonObject(legacyCheckpoint))
            .authoring()
            .orElseThrow()
            .constraints()
            .isEmpty());

    var constraints = (JsonObject) authoring.members().get("constraints");
    var invalidConstraints = new LinkedHashMap<>(constraints.members());
    invalidConstraints.put("bounds", constraints.members().get("protections"));
    var invalidCapture = new LinkedHashMap<>(authoring.members());
    invalidCapture.put("constraints", new JsonObject(invalidConstraints));
    var invalidCheckpoint = new LinkedHashMap<>(encoded.members());
    invalidCheckpoint.put("authoring", new JsonObject(invalidCapture));
    assertThrows(
        IllegalArgumentException.class,
        () -> CheckpointCodec.read(new JsonObject(invalidCheckpoint)));
  }

  @Test
  void worldSelectionIsRetainedAndMustMatchTheSelectedInput() throws Exception {
    String digest = "bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7";
    String path = ".ae/snapshots/" + digest + ".json";
    byte[] bytes =
        Files.readAllBytes(
            Path.of(System.getProperty("assembly.fixtureRoot"), "lowering", "base", "site", path));
    var world = selectedWorld(path, bytes);
    var inputs = List.of(new EditorResult.Input("snapshot", path, Optional.of(digest)));
    var selected =
        assertInstanceOf(
            EditorResult.WorldSelection.Selected.class,
            roundTripWorldSelection(snapshotWithWorld(world, inputs)));
    assertEquals(path, selected.path());
    assertArrayEquals(bytes, selected.files().get(path).bytes());

    byte[] changedBytes = bytes.clone();
    changedBytes[0] ^= 1;
    assertThrows(
        IllegalArgumentException.class,
        () -> snapshotWithWorld(selectedWorld(path, changedBytes), inputs),
        "the selected bytes must match the captured input digest");

    var otherInput =
        List.of(new EditorResult.Input("snapshot", path, Optional.of("a".repeat(DIGEST_LENGTH))));
    assertThrows(
        IllegalArgumentException.class,
        () -> snapshotWithWorld(world, otherInput),
        "a different digest cannot name the selected bytes");

    var absent = new EditorResult.WorldSelection.Absent();
    assertInstanceOf(
        EditorResult.WorldSelection.Absent.class,
        roundTripWorldSelection(snapshotWithWorld(absent, List.of())));
    assertThrows(
        IllegalArgumentException.class,
        () -> snapshotWithWorld(absent, inputs),
        "a captured snapshot input requires a selected world");
  }

  private static EditorResult.WorldSelection.Selected selectedWorld(String path, byte[] bytes) {
    return new EditorResult.WorldSelection.Selected(
        path, Map.of(path, new EditorResult.Source(bytes)));
  }

  private static BoundSnapshot snapshotWithWorld(
      EditorResult.WorldSelection world, List<EditorResult.Input> inputs) {
    var constraints =
        new EditorResult.SiteConstraints(
            new EditorResult.Box(SITE_ORIGIN, SITE_ORIGIN, SITE_ORIGIN, UNIT, UNIT, UNIT),
            Map.of(),
            Optional.of(world));
    var capture =
        new EditorResult.AuthoringCapture(
            Map.of(), Map.of(), Map.of(), Map.of(), Optional.of(constraints));
    return new BoundSnapshot(
        "snap",
        Map.of(),
        Map.of(),
        List.of(),
        Optional.of(CHECKPOINT_SCHEMA_VERSION),
        Optional.empty(),
        List.of(),
        Optional.of(inputs),
        new BoundSnapshot.Unknown(),
        Optional.empty(),
        Optional.of(capture));
  }

  private static EditorResult.WorldSelection roundTripWorldSelection(BoundSnapshot snapshot) {
    return CheckpointCodec.read(CheckpointCodec.write(snapshot))
        .authoring()
        .orElseThrow()
        .constraints()
        .orElseThrow()
        .world()
        .orElseThrow();
  }

  @Test
  void registrySelectionMustMatchItsCapturedInput() {
    byte[] bytes = {1, 2, 3};
    String digest = Fingerprint.of(bytes).digits();
    String path = ".ae/registry/" + digest + ".json";
    var selected =
        new EditorResult.RegistrySelection.Selected(path, new EditorResult.Source(bytes));
    var constraints =
        new EditorResult.SiteConstraints(
            new EditorResult.Box(SITE_ORIGIN, SITE_ORIGIN, SITE_ORIGIN, UNIT, UNIT, UNIT),
            Map.of(),
            Optional.of(new EditorResult.WorldSelection.Absent()),
            Optional.of(selected));
    var capture =
        new EditorResult.AuthoringCapture(
            Map.of(), Map.of(), Map.of(), Map.of(), Optional.of(constraints));
    var inputs = List.of(new EditorResult.Input("registry", path, Optional.of(digest)));
    var snapshot =
        new BoundSnapshot(
            "snap",
            Map.of(),
            Map.of(),
            List.of(),
            Optional.of(CHECKPOINT_SCHEMA_VERSION),
            Optional.empty(),
            List.of(),
            Optional.of(inputs),
            new BoundSnapshot.Unknown(),
            Optional.empty(),
            Optional.of(capture));
    var encoded = CheckpointCodec.write(snapshot);
    var restored =
        CheckpointCodec.read(encoded).authoring().orElseThrow().constraints().orElseThrow();
    var registry =
        assertInstanceOf(
            EditorResult.RegistrySelection.Selected.class, restored.registry().orElseThrow());
    assertEquals(path, registry.path());
    assertArrayEquals(bytes, registry.bytes().bytes());

    var wrong =
        new EditorResult.RegistrySelection.Selected(path, new EditorResult.Source(new byte[] {4}));
    var wrongCapture =
        new EditorResult.AuthoringCapture(
            Map.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            Optional.of(
                new EditorResult.SiteConstraints(
                    constraints.bounds(), Map.of(), constraints.world(), Optional.of(wrong))));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new BoundSnapshot(
                "snap",
                Map.of(),
                Map.of(),
                List.of(),
                Optional.of(CHECKPOINT_SCHEMA_VERSION),
                Optional.empty(),
                List.of(),
                Optional.of(inputs),
                new BoundSnapshot.Unknown(),
                Optional.empty(),
                Optional.of(wrongCapture)));
  }

  @Test
  void absentRegistryIsDistinctFromLegacyOmission() {
    var bounds = new EditorResult.Box(SITE_ORIGIN, SITE_ORIGIN, SITE_ORIGIN, UNIT, UNIT, UNIT);
    var constraints =
        new EditorResult.SiteConstraints(
            bounds,
            Map.of(),
            Optional.of(new EditorResult.WorldSelection.Absent()),
            Optional.of(new EditorResult.RegistrySelection.Absent()));
    var capture =
        new EditorResult.AuthoringCapture(
            Map.of(), Map.of(), Map.of(), Map.of(), Optional.of(constraints));
    var snapshot =
        new BoundSnapshot(
            "snap",
            Map.of(),
            Map.of(),
            List.of(),
            Optional.of(CHECKPOINT_SCHEMA_VERSION),
            Optional.empty(),
            List.of(),
            Optional.of(List.of()),
            new BoundSnapshot.Unknown(),
            Optional.empty(),
            Optional.of(capture));
    var encoded = CheckpointCodec.write(snapshot);
    var restored =
        CheckpointCodec.read(encoded).authoring().orElseThrow().constraints().orElseThrow();
    assertInstanceOf(
        EditorResult.RegistrySelection.Absent.class, restored.registry().orElseThrow());

    var withInput =
        List.of(
            new EditorResult.Input(
                "registry", "registry.json", Optional.of("a".repeat(DIGEST_LENGTH))));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new BoundSnapshot(
                "snap",
                Map.of(),
                Map.of(),
                List.of(),
                Optional.of(CHECKPOINT_SCHEMA_VERSION),
                Optional.empty(),
                List.of(),
                Optional.of(withInput),
                new BoundSnapshot.Unknown(),
                Optional.empty(),
                Optional.of(capture)));
    var legacy = new EditorResult.SiteConstraints(bounds, Map.of(), constraints.world());
    assertTrue(legacy.registry().isEmpty());
  }

  @Test
  void allowedNamesAreCarriedAndACheckpointWithoutThemStillReads() {
    var box = new EditorResult.Box(SITE_ORIGIN, SITE_ORIGIN, SITE_ORIGIN, UNIT, UNIT, UNIT);
    var allowing = constraintsSnapshot(box, Map.of("bore", Set.of("shaft", "floor")));
    var plain = constraintsSnapshot(box, Map.of());

    var encoded = CheckpointCodec.write(allowing);
    String bytes = new String(CanonicalJson.write(encoded), StandardCharsets.UTF_8);
    assertTrue(bytes.contains("\"allows\":{\"bore\":[\"floor\",\"shaft\"]}"), bytes);
    assertEquals(allowing, CheckpointCodec.read(encoded));

    var before = CheckpointCodec.write(plain);
    assertFalse(new String(CanonicalJson.write(before), StandardCharsets.UTF_8).contains("allows"));
    assertEquals(plain, CheckpointCodec.read(before));
  }

  @Test
  void allowedNamesOfNoProtectionAndAnEmptyListAreRefused() {
    var box = new EditorResult.Box(SITE_ORIGIN, SITE_ORIGIN, SITE_ORIGIN, UNIT, UNIT, UNIT);

    for (var allows : List.of(Map.of("shell", Set.of("shaft")), Map.of("bore", Set.<String>of()))) {
      var encoded = CheckpointCodec.write(constraintsSnapshot(box, allows));

      var refused =
          assertThrows(IllegalArgumentException.class, () -> CheckpointCodec.read(encoded));
      assertEquals("invalid allowed names", refused.getMessage());
    }
  }

  private static BoundSnapshot constraintsSnapshot(
      EditorResult.Box box, Map<String, Set<String>> allows) {
    var constraints =
        new EditorResult.SiteConstraints(
            box, Map.of("bore", box), Optional.empty(), Optional.empty(), allows);
    var capture =
        new EditorResult.AuthoringCapture(
            Map.of(), Map.of(), Map.of(), Map.of(), Optional.of(constraints));

    return new BoundSnapshot(
        "snap",
        Map.of(),
        Map.of(),
        List.of(),
        Optional.of(CHECKPOINT_SCHEMA_VERSION),
        Optional.empty(),
        List.of(),
        Optional.of(List.of()),
        new BoundSnapshot.Unknown(),
        Optional.empty(),
        Optional.of(capture));
  }

  @Test
  void registeredLoadRetainsCheckedJarBytesAndRejectsDifferentBytes() {
    byte[] jar = {1, 2, 3};
    String digest = Fingerprint.of(jar).digits();
    String path = ".ae/components/" + digest + ".jar";
    byte[] lock =
        ("{\"components\":{\"fixture.used\":\"sha256:" + digest + "\"},\"libraries\":{}}")
            .getBytes(StandardCharsets.UTF_8);
    var load =
        new EditorResult.RegisteredLoad(
            Map.of("fixture.used", "sha256:" + digest),
            List.of("fixture.used"),
            Optional.of(lock),
            Optional.of(Map.of(path, new EditorResult.Source(jar))));
    var inputs =
        List.of(
            new EditorResult.Input("jar", path, Optional.of(digest)),
            new EditorResult.Input("lock", "ae.lock", Optional.of(Fingerprint.of(lock).digits())));
    var snapshot =
        new BoundSnapshot(
            "snap",
            Map.of(),
            Map.of(),
            List.of(),
            Optional.of(CHECKPOINT_SCHEMA_VERSION),
            Optional.empty(),
            List.of(),
            Optional.of(inputs),
            new BoundSnapshot.Unknown(),
            Optional.of(load));
    var encoded = CheckpointCodec.write(snapshot);
    var restored = CheckpointCodec.read(encoded).registeredLoad().orElseThrow();
    assertArrayEquals(jar, restored.jars().orElseThrow().get(path).bytes());

    var registered = (JsonObject) encoded.members().get("registeredLoad");
    var changedLoad = new LinkedHashMap<>(registered.members());
    changedLoad.put("jars", new JsonObject(Map.of(path, new JsonString("BAUG"))));
    var changed = new LinkedHashMap<>(encoded.members());
    changed.put("registeredLoad", new JsonObject(changedLoad));
    assertThrows(
        IllegalArgumentException.class, () -> CheckpointCodec.read(new JsonObject(changed)));
  }

  @Test
  void registeredLoadPreservesLibraryCaptureAndLegacyOmission() {
    byte[] descriptor = "{\"uses\":[]}".getBytes(StandardCharsets.UTF_8);
    var library =
        new EditorResult.LibraryCapture(
            Map.of("library.json", Fingerprint.of(descriptor).text()),
            new EditorResult.Source(descriptor));
    var load =
        new EditorResult.RegisteredLoad(
            Map.of(),
            List.of(),
            Optional.empty(),
            Optional.of(Map.of()),
            Optional.of(Map.of("library", library)));
    var snapshot =
        new BoundSnapshot(
            "snap",
            Map.of(),
            Map.of(),
            List.of(),
            Optional.of(CHECKPOINT_SCHEMA_VERSION),
            Optional.empty(),
            List.of(),
            Optional.of(List.of(new EditorResult.Input("lock", "ae.lock", Optional.empty()))),
            new BoundSnapshot.Unknown(),
            Optional.of(load));
    var encoded = CheckpointCodec.write(snapshot);
    var restored = CheckpointCodec.read(encoded).registeredLoad().orElseThrow();
    var retained = restored.libraries().orElseThrow().get("library");
    assertEquals(library.manifest(), retained.manifest());
    assertArrayEquals(descriptor, retained.descriptor().bytes());

    var registered = (JsonObject) encoded.members().get("registeredLoad");
    var legacyLoad = new LinkedHashMap<>(registered.members());
    legacyLoad.remove("libraries");
    var legacy = new LinkedHashMap<>(encoded.members());
    legacy.put("registeredLoad", new JsonObject(legacyLoad));
    assertTrue(
        CheckpointCodec.read(new JsonObject(legacy))
            .registeredLoad()
            .orElseThrow()
            .libraries()
            .isEmpty());
    legacyLoad.put("libraries", new JsonObject(Map.of()));
    legacy.put("registeredLoad", new JsonObject(legacyLoad));
    assertEquals(
        Optional.of(Map.of()),
        CheckpointCodec.read(new JsonObject(legacy)).registeredLoad().orElseThrow().libraries());
  }

  @Test
  void registeredLoadSurvivesRestartAndMustMatchCapturedJars() {
    String digest = "a".repeat(64);
    byte[] lock =
        ("{\"components\":{\"fixture.used\":\"sha256:" + digest + "\"},\"libraries\":{}}")
            .getBytes(StandardCharsets.UTF_8);
    var load =
        new EditorResult.RegisteredLoad(
            Map.of("fixture.used", "sha256:" + digest), List.of("fixture.used"), Optional.of(lock));
    var inputs =
        List.of(
            new EditorResult.Input("jar", ".ae/components/" + digest + ".jar", Optional.of(digest)),
            new EditorResult.Input("lock", "ae.lock", Optional.of(Fingerprint.of(lock).digits())));
    var snapshot =
        new BoundSnapshot(
            "snap",
            Map.of(),
            Map.of(),
            List.of(),
            Optional.of(1),
            Optional.empty(),
            List.of(),
            Optional.of(inputs),
            new BoundSnapshot.Unknown(),
            Optional.of(load));

    var encoded = CheckpointCodec.write(snapshot);
    var restored = CheckpointCodec.read(encoded).registeredLoad().orElseThrow();
    assertEquals(load.fingerprints(), restored.fingerprints());
    assertEquals(load.uses(), restored.uses());
    assertArrayEquals(lock, restored.lockBytes().orElseThrow());
    assertArrayEquals(
        CanonicalJson.write(encoded),
        CanonicalJson.write(CheckpointCodec.write(CheckpointCodec.read(encoded))));

    var changed = new LinkedHashMap<>(encoded.members());
    changed.put(
        "inputs",
        CheckpointCodec.write(new BoundSnapshot("snap", Map.of(), Map.of(), List.of()))
            .members()
            .get("inputs"));
    assertThrows(
        IllegalArgumentException.class, () -> CheckpointCodec.read(new JsonObject(changed)));
    assertThrows(
        IllegalArgumentException.class,
        () -> new EditorResult.RegisteredLoad(Map.of(), List.of("fixture.used"), Optional.empty()));
  }

  @Test
  void registeredLoadRejectsLockBytesWhoseDigestDiffersFromCapturedInput() {
    String first = "a".repeat(64);
    String second = "b".repeat(64);
    byte[] original =
        ("{\"components\":{\"fixture.a\":\"sha256:"
                + first
                + "\",\"fixture.b\":\"sha256:"
                + second
                + "\"},\"libraries\":{}}")
            .getBytes(StandardCharsets.UTF_8);
    byte[] swapped =
        ("{\"components\":{\"fixture.a\":\"sha256:"
                + second
                + "\",\"fixture.b\":\"sha256:"
                + first
                + "\"},\"libraries\":{}}")
            .getBytes(StandardCharsets.UTF_8);
    var inputs =
        List.of(
            new EditorResult.Input(
                "lock", "ae.lock", Optional.of(Fingerprint.of(original).digits())),
            new EditorResult.Input("jar", ".ae/components/" + first + ".jar", Optional.of(first)),
            new EditorResult.Input(
                "jar", ".ae/components/" + second + ".jar", Optional.of(second)));
    var load =
        new EditorResult.RegisteredLoad(
            Engine.capturedComponents(original), List.of("fixture.a"), Optional.of(original));
    var snapshot =
        new BoundSnapshot(
            "snap",
            Map.of(),
            Map.of(),
            List.of(),
            Optional.of(1),
            Optional.empty(),
            List.of(),
            Optional.of(inputs),
            new BoundSnapshot.Unknown(),
            Optional.of(load));
    var encoded = CheckpointCodec.write(snapshot);
    var changed = new LinkedHashMap<>(encoded.members());
    changed.put(
        "registeredLoad",
        new JsonObject(
            Map.of(
                "lock",
                new JsonString(java.util.Base64.getEncoder().encodeToString(swapped)),
                "uses",
                new JsonArray(List.of(new JsonString("fixture.a"))))));

    assertThrows(
        IllegalArgumentException.class, () -> CheckpointCodec.read(new JsonObject(changed)));
  }

  @Test
  void registeredAbsentLockIsDistinctFromLegacyUnknown() {
    var load = new EditorResult.RegisteredLoad(Map.of(), List.of(), Optional.empty());
    var inputs = List.of(new EditorResult.Input("lock", "ae.lock", Optional.empty()));
    var snapshot =
        new BoundSnapshot(
            "snap",
            Map.of(),
            Map.of(),
            List.of(),
            Optional.of(1),
            Optional.empty(),
            List.of(),
            Optional.of(inputs),
            new BoundSnapshot.Unknown(),
            Optional.of(load));
    var encoded = CheckpointCodec.write(snapshot);
    assertEquals(
        JsonNull.NULL,
        ((JsonObject) encoded.members().get("registeredLoad")).members().get("lock"));
    assertTrue(CheckpointCodec.read(encoded).registeredLoad().isPresent());
  }

  @Test
  void unsupportedFormatsAreRejectedBeforeReadingBoundData() {
    for (var invalid :
        List.<Map<String, JsonValue>>of(Map.of(), Map.of("format", new JsonInteger(0)))) {
      assertThrows(
          IllegalArgumentException.class, () -> CheckpointCodec.read(new JsonObject(invalid)));
    }
  }

  @Test
  void retainedConstraintsFollowProtectionInstancesAcrossFiles() throws IOException {
    Files.createDirectories(site.resolve("bay"));
    Files.createDirectories(site.resolve(".ae-world"));
    Files.writeString(
        site.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    Files.writeString(site.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.writeString(
        site.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0, 0, 0] max = [1, 1, 1] } }");
    String rule = "template protection rule { box = { at = [0, 0, 0] size = [1, 1, 1] } }";
    Files.writeString(site.resolve("bay/defs.ae"), rule);
    var unused = protectionCheckpoint("");
    var empty = unused.authoring().orElseThrow().constraints().orElseThrow();
    assertTrue(empty.protections().isEmpty());
    assertTrue(Engine.validCapturedConstraints(unused.sources(), empty));

    var applied = protectionCheckpoint("protection edge = rule");
    var constraints = applied.authoring().orElseThrow().constraints().orElseThrow();
    var edge = new EditorResult.Box(0, 0, 0, 0, 0, 0);
    assertEquals(Map.of("edge", edge), constraints.protections());
    assertTrue(Engine.validCapturedConstraints(applied.sources(), constraints));
    assertFalse(Engine.validCapturedConstraints(applied.sources(), empty));
    assertFalse(
        Engine.validCapturedConstraints(
            unused.sources(),
            new EditorResult.SiteConstraints(empty.bounds(), Map.of("rule", edge))));
    var changed = new LinkedHashMap<>(applied.sources());
    changed.put(
        "bay/defs.ae",
        new EditorResult.Source(
            rule.replace("1, 1, 1", "2, 1, 1").getBytes(StandardCharsets.UTF_8)));
    assertFalse(Engine.validCapturedConstraints(changed, constraints));
    changed.put("bay/defs.ae", new EditorResult.Source(new byte[0]));
    assertFalse(Engine.validCapturedConstraints(changed, empty));

    Files.writeString(
        site.resolve("bay/defs.ae"),
        "template protection guard(who) = rule { allows = [$who] }\n" + rule);
    var allowed =
        protectionCheckpoint(
            """
            cells bay.part { box = { at = [0, 0, 0] size = [1, 1, 1] } block = "minecraft:stone" }
            protection edge = guard(who = bay.part)
            """);
    var withAllows = allowed.authoring().orElseThrow().constraints().orElseThrow();
    assertEquals(Map.of("edge", Set.of("part")), withAllows.allows());
    assertTrue(Engine.validCapturedConstraints(allowed.sources(), withAllows));
    assertFalse(Engine.validCapturedConstraints(allowed.sources(), constraints));
  }

  private BoundSnapshot protectionCheckpoint(String instance) throws IOException {
    Files.writeString(site.resolve("bay/main.ae"), instance);
    var result = new Engine(WorldLayout.open(site)).compileForEditor(EditorInputs.NONE, Map.of());
    var snapshot =
        BoundSnapshot.capture(
            result.bound().orElseThrow(),
            Map.of(),
            result.sources(),
            result.metadata().orElseThrow());
    var restored = CheckpointCodec.read(CheckpointCodec.write(snapshot));
    assertTrue(restored.hasCapturedIdentity());
    return restored;
  }

  @Test
  void sharedTokensKeepDistinctOrderedCallsAcrossCheckpointRoundTrips() {
    var token =
        new SourceRange(new Place.Position("defs.ae", 3, 1), new Place.Position("defs.ae", 3, 4));
    var entries = new java.util.ArrayList<BoundSnapshot.Entry>();
    for (int line : List.of(1, 2)) {
      var start = new Place.Position("main.ae", line, 1);
      var end = new Place.Position("main.ae", line, 9);
      var block = new SourceRange(start, end);
      var instance = new Origin("Instance", block);
      var chain = new SourceChain(token, List.of(instance, new Origin("Field", token)));
      var rows = new JsonArray(List.of(new JsonObject(Map.of("pitch", new JsonString("0.5")))));
      var value = new EditorResult.Value(rows, start, end, List.of(), Map.of("[0].pitch", chain));
      var element =
          new EditorResult.Element(
              "band" + line,
              "chime",
              "fixture",
              start,
              end,
              start,
              end,
              Optional.empty(),
              Optional.empty(),
              Map.of("beats", value),
              Map.of(),
              Optional.of(new SourceChain(block, List.of(instance))));
      entries.add(new BoundSnapshot.Entry(element, Optional.empty()));
    }
    var encoded = CheckpointCodec.write(new BoundSnapshot("snap", Map.of(), Map.of(), entries));
    var restored = CheckpointCodec.read(encoded);
    assertEquals(entries, restored.elements());
    assertArrayEquals(
        CanonicalJson.write(encoded), CanonicalJson.write(CheckpointCodec.write(restored)));
  }

  @Test
  void capturedValuesAndUnloweredAvailabilitySurvive() {
    BoundSnapshot snapshot = unloweredCapture();
    JsonObject encoded = CheckpointCodec.write(snapshot);
    var sources = (JsonObject) encoded.members().get("sources");
    assertEquals(new JsonString("AA0K/w=="), sources.members().get("a.ae"));
    BoundSnapshot back = CheckpointCodec.read(encoded);
    assertEquals(snapshot.id(), back.id());
    assertEquals(snapshot.versions(), back.versions());
    assertArrayEquals(snapshot.sources().get("a.ae").bytes(), back.sources().get("a.ae").bytes());
    assertEquals(snapshot.elements(), back.elements());
    assertEquals(snapshot.compile(), back.compile());
    assertEquals(snapshot.metadata(), back.metadata());
    assertEquals(snapshot.settings(), back.settings());
    assertEquals(snapshot.inputs(), back.inputs());
    assertInstanceOf(BoundSnapshot.Unlowered.class, back.availability());
    assertArrayEquals(
        CanonicalJson.write(encoded), CanonicalJson.write(CheckpointCodec.write(back)));

    var altered = new LinkedHashMap<>(encoded.members());
    var entries = (JsonArray) altered.get("elements");
    var extra = new LinkedHashMap<>(((JsonObject) entries.elements().getFirst()).members());
    extra.put("solved", new JsonObject(Map.of("rows", new JsonString("CURRENT"))));
    altered.put("elements", new JsonArray(List.of(new JsonObject(extra))));
    assertThrows(
        IllegalArgumentException.class,
        () -> CheckpointCodec.read(new JsonObject(altered)),
        "record values cannot be restored as solved facts");
  }

  private static BoundSnapshot unloweredCapture() {
    var start = new Place.Position("a.ae", 1, 1);
    var end = new Place.Position("a.ae", 2, 3);
    var value = new EditorResult.Value(new JsonString("1/6"), start, end);
    var completeRow =
        new JsonObject(Map.of("slope", new JsonString("1/3"), "anchor", new JsonString("pier")));
    var sparseRow = new JsonObject(Map.of("slope", new JsonString("2/3")));
    var rows = new EditorResult.Value(new JsonArray(List.of(completeRow, sparseRow)), start, end);

    var element =
        new EditorResult.Element(
            "deck",
            "platform",
            "fixture",
            start,
            end,
            start,
            end,
            Optional.of(new EditorResult.Box(0, 1, 2, 3, 4, 5)),
            Optional.empty(),
            Map.of("size", value, "rows", rows),
            Map.of(
                "grade", EditorResult.SolveState.CURRENT, "mesh", EditorResult.SolveState.STALE));
    var entry =
        new BoundSnapshot.Entry(
            element,
            Optional.of(
                List.of(
                    new CellRuns.Run(
                        2, 3, 4, 5, EditorResult.Role.WRITE, Optional.of("minecraft:stone")))));

    var types = new LinkedHashMap<String, String>();
    types.put("size", "NUMBER");
    types.put("rows", "RECORDS");
    types.put("grade", "DATA_FILE");
    types.put("mesh", "DATA_FILE");
    var fields =
        List.of(
            new EditorResult.Field("slope", "NUMBER", List.of()),
            new EditorResult.Field("anchor", "ELEMENT", true, List.of()));
    var kind =
        new EditorResult.Kind(
            "fixture",
            "platform",
            types,
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of("grade", "mesh"),
            Map.of(),
            Map.of("rows", fields),
            Optional.of(Set.of("grade", "mesh")));
    var metadata =
        new EditorResult.Metadata(
            List.of(kind),
            Map.of("lib", List.of("fixture")),
            List.of("minecraft:stone"),
            List.of());
    var source = new EditorResult.Source(new byte[] {0, 13, 10, -1});
    return new BoundSnapshot(
        "snap",
        Map.of("a.ae", 9),
        Map.of("a.ae", source),
        List.of(entry),
        Optional.of(7),
        Optional.of(metadata),
        List.of(new EditorResult.Setting("traffic", "fixture", start, end, Map.of("size", value))),
        Optional.of(
            List.of(new EditorResult.Input("library", "lib/site.ae", Optional.of("a".repeat(64))))),
        new BoundSnapshot.Unlowered());
  }

  @Test
  void readyEncodingAndDecodingLeaveTheDesignLazy() throws Exception {
    Path fixture = Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box");
    for (String name :
        List.of(
            "site.ae",
            "floor.ae",
            ".ae/snapshots/bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json",
            ".ae/registry/0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json")) {
      Files.createDirectories(site.resolve(name).getParent());
      Files.copy(fixture.resolve(name), site.resolve(name));
    }
    var inputs =
        new EditorInputs(
            Optional.of(new DigestPrefix("bda5")), Optional.of(new DigestPrefix("0fd2")));
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newFixedThreadPool(2);
    try (var workspace =
        new Workspace(
            site, EditorContext.start(inputs), new Workspace.Threads(timer, workers), _ -> {})) {
      workspace.start();
      BoundSnapshot snapshot =
          workspace.currentView().get(10, TimeUnit.SECONDS).bound().orElseThrow();
      var original = assertInstanceOf(BoundSnapshot.Ready.class, snapshot.availability()).recipe();
      var design = original.design();
      assertFalse(design.isWorkedOut());

      JsonObject encoded = CheckpointCodec.write(snapshot);
      var encodedDesign = (JsonObject) encoded.members().get("design");
      assertEquals(
          new JsonString(
              java.util.Base64.getEncoder().encodeToString(Engine.encodeDesignRecipe(original))),
          encodedDesign.members().get("recipe"));
      BoundSnapshot back = CheckpointCodec.read(encoded);
      var restored = assertInstanceOf(BoundSnapshot.Ready.class, back.availability()).recipe();
      assertFalse(design.isWorkedOut());
      assertFalse(restored.design().isWorkedOut());
      assertArrayEquals(Engine.encodeDesignRecipe(original), Engine.encodeDesignRecipe(restored));
      assertArrayEquals(
          CanonicalJson.write(encoded), CanonicalJson.write(CheckpointCodec.write(back)));
    } finally {
      timer.shutdownNow();
      workers.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  @Test
  void malformedReadyRemainsAnEngineFault() {
    var members =
        new LinkedHashMap<>(
            CheckpointCodec.write(new BoundSnapshot("snap", Map.of(), Map.of(), List.of()))
                .members());
    members.put(
        "design",
        new JsonObject(Map.of("tag", new JsonString("ready"), "recipe", new JsonString("!"))));

    assertThrows(EngineFault.class, () -> CheckpointCodec.read(new JsonObject(members)));
  }
}
