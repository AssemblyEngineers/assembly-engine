package org.assemblyengine.engine.language;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.SourceRange;
import org.assemblyengine.engine.editor.DesignChange;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.MemberEdit;
import org.assemblyengine.engine.solve.DesignRewrite;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.NestedBlock;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercise both member printers and the batch entry points with the same written capture.
class TemplateWritesConformanceTest {
  private static final String PATH = "main/design.ae";
  private static final String COMPONENT = "fixture.glint";
  private static final NestedBlock PULSE =
      new NestedBlock(
          new Name("chime"), new Name("beats"), new Name("pulse"), new Name("key"), true, Map.of());
  private static final MemberEdit.Declaration BEATS =
      new MemberEdit.Declaration(
          "RECORDS",
          true,
          List.of(),
          List.of(
              new EditorResult.Field("key", "NAME", false, List.of()),
              new EditorResult.Field("count", "INTEGER", false, List.of())),
          List.of(PULSE));
  private static final EditorResult.Kind KIND =
      new EditorResult.Kind(
          COMPONENT,
          "chime",
          Map.of("beats", "RECORDS"),
          List.of(),
          List.of(),
          Optional.empty(),
          Set.of("beats"),
          Map.of(),
          Map.of("beats", BEATS.fields()),
          Optional.empty(),
          Map.of(),
          EditorResult.Presentation.EMPTY,
          Map.of(),
          Set.of(),
          Optional.empty(),
          Optional.empty(),
          List.of(PULSE));
  private final byte[] source = TemplateFixtures.read("edits/written").getBytes(UTF_8);
  private final SiteCheck.Inspection inspection =
      new TemplateFixtures().inspect(new String(source, UTF_8), "", "");
  private final EditorResult.Metadata metadata =
      new EditorResult.Metadata(List.of(KIND), Map.of(), List.of());

  TemplateWritesConformanceTest() throws IOException {}

  private EditorResult.Element element(int index) {
    return element(inspection, index);
  }

  private static EditorResult.Element element(SiteCheck.Inspection inspection, int index) {
    var bound = inspection.elements().orElseThrow().get(index);
    return new EditorResult.Element(
        bound.name().substring("main.".length()),
        bound.kind(),
        bound.component(),
        bound.start(),
        bound.end(),
        bound.nameStart(),
        bound.nameEnd(),
        Optional.empty(),
        Optional.empty(),
        bound.members(),
        Map.of(),
        bound.origin());
  }

  @Test
  void generatedNamesKeepTheirOwnCallEvenWhenTheValueTokenIsShared(@TempDir Path root) {
    var expansion = inspection.boundSite().orElseThrow().expansion();
    assertEquals(
        expansion.origins("first").get("beats[0].count").token(),
        expansion.origins("second").get("beats[0].count").token());
    var expected = Set.of("first", "second", "first_high", "second_high", "mixed_low");
    assertEquals(expected, expansion.generated().keySet());
    assertEquals(
        expected,
        Engine.reservations(
            Set.of("first", "second"), metadata, List.of(element(0), element(1), element(2))));
    var refused =
        new Engine(root)
            .refusedName(Map.of(), metadata, List.of(element(0), element(1)), "second_high");
    assertTrue(refused.orElseThrow().reason().contains(PATH + ":4:"));
  }

  @Test
  void aNamedRowCannotBeEditedThroughItsSharedArgument(@TempDir Path root) throws IOException {
    String design =
        """
        template chime tune(n) { pulse high { count = $n } }
        chime dawn = tune(n = 3) {
          each west {}
          each east {}
        }
        """;
    var captured = new TemplateFixtures().inspect(design, "", "");
    var index = captured.boundSite().orElseThrow().expansion();
    var west = index.origins("dawn_west").get("beats[0].count");
    var east = index.origins("dawn_east").get("beats[0].count");
    assertEquals(west.token(), east.token());
    var bytes = design.getBytes(UTF_8);
    var path = root.resolve(PATH);
    Files.createDirectories(path.getParent());
    Files.write(path, bytes);
    for (int i = 0; i < 2; i++) {
      var target = element(captured, i);
      String value = "[{ key = " + target.name() + "_high count = 4 }]";
      var edit = new DesignChange.Members(Map.of("beats", value), "");
      var batch = request(bytes, target, List.of(edit), null);
      var refused =
          assertInstanceOf(DesignRewrite.Refused.class, Engine.rewriteDesign(root, batch));
      assertTrue(refused.reason().contains(target.name()), refused.reason());
      assertTrue(refused.reason().contains(PATH + ":2:"), refused.reason());
      assertTrue(refused.reason().contains(PATH + ":" + (i + 3) + ":"), refused.reason());
      assertEquals(design, Files.readString(path));
    }
    assertTrue(
        Engine.refusedMember(new EditorResult.Source(bytes), west.token().start()).isPresent());
    assertEquals(
        Set.of("dawn_west", "dawn_east", "dawn_west_high", "dawn_east_high"),
        index.generated().keySet());
  }

  @Test
  void scratchChecksDeclarationsOutsideItsDestination(@TempDir Path root) {
    var engine = new Engine(root);
    String definitions =
        """
        template protection rule { box = { at = [0, 0, 0] size = [1, 1, 1] } }
        protection edge = rule
        template downgrade warning { code = "AE4090" reason = "example" }
        """;
    var sources =
        Map.of(
            PATH,
            new EditorResult.Source(source),
            "main/other.ae",
            new EditorResult.Source(definitions.getBytes(UTF_8)));
    for (String name : List.of("rule", "edge", "warning")) {
      var refused = engine.refusedName(sources, metadata, List.of(), name).orElseThrow();
      assertTrue(refused.reason().contains("main/other.ae:"));
    }
    assertTrue(engine.refusedName(sources, metadata, List.of(), "fresh").isEmpty());
  }

  @Test
  void bothMemberPathsRefuseBeforeValidatingAnEnclosingList(@TempDir Path root) {
    var engine = new Engine(root);
    for (int line : List.of(1, 2, 3, 4, 5)) {
      var start = new Place.Position(PATH, line, 1);
      var edit =
          engine.printMember(
              PATH,
              source,
              start,
              Map.of("beats", BEATS),
              "beats",
              new JsonArray(List.of()),
              List.of(),
              Map.of(),
              Map.of());
      var proposal =
          engine.printProposal(
              PATH,
              source,
              start,
              Map.of("beats", BEATS),
              Map.of("beats", "[]"),
              List.of(),
              Map.of(),
              Map.of());
      var refused = assertInstanceOf(MemberEdit.Template.class, edit);
      assertEquals(refused, proposal);
      assertTrue(refused.reason().contains(PATH + ":" + line + ":"));
    }
    var nested = new Place.Position(PATH, 5, 15);
    assertTrue(Engine.refusedMember(new EditorResult.Source(source), nested).isPresent());
    var plain =
        engine.printProposal(
            PATH,
            source,
            element(3).start(),
            Map.of("beats", BEATS),
            Map.of("beats", "[{ key = plain_low count = 4 }]"),
            List.of(),
            Map.of(),
            Map.of());
    assertEquals(
        "chime plain { pulse low { count = 4 } }",
        assertInstanceOf(MemberEdit.Edited.class, plain).block());
  }

  private DesignRewrite.Request request(int target, List<DesignChange> changes) {
    return request(source, element(target), changes, null);
  }

  private DesignRewrite.Request request(
      byte[] bytes,
      EditorResult.Element target,
      List<DesignChange> changes,
      EditorResult.@Nullable SiteConstraints constraints) {
    return new DesignRewrite.Request(
        Map.of(PATH, new EditorResult.Source(bytes)),
        metadata,
        new EditorResult.RegisteredLoad(Map.of(), List.of(), Optional.empty()),
        new EditorResult.AuthoringCapture(
            Map.of(), Map.of(), Map.of(), Map.of(), Optional.ofNullable(constraints)),
        List.of(),
        new DesignRewrite.Origin.Solved(target, List.of()),
        Set.of(COMPONENT),
        changes,
        Map.of());
  }

  @Test
  void movingAProtectionKeepsItsWrittenBoxForm(@TempDir Path root) throws IOException {
    var old = new EditorResult.Box(0, 0, 0, 0, 0, 0);
    var constraints =
        new EditorResult.SiteConstraints(
            new EditorResult.Box(-16, -16, -16, 16, 16, 16),
            Map.of("edge", old),
            Optional.empty(),
            Optional.empty(),
            Map.of("edge", Set.of("plain")));
    var moved = new EditorResult.Box(-2, 3, 4, 1, 3, 6);
    var guard = new DesignChange.Guard("edge", moved, Optional.empty(), List.of());
    var forms =
        Map.of(
            "at = [0, 0, 0] size = [1, 1, 1]", "at = [-2, 3, 4] size = [4, 1, 3]",
            "min = [0, 0, 0] max = [0, 0, 0]", "min = [-2, 3, 4] max = [1, 3, 6]");
    for (var form : forms.entrySet()) {
      String protection = "protection edge { box = { " + form.getKey() + " } allows = [plain] }";
      var batch = request(protection.getBytes(UTF_8), element(3), List.of(guard), constraints);
      var result = assertInstanceOf(DesignRewrite.Written.class, DesignPrinter.print(root, batch));
      var text = new String(result.files().getFirst().after().bytes(), UTF_8);
      assertTrue(text.contains(form.getValue()), text);
    }
  }

  @Test
  void aTemplatedDowngradeLeavesTheOrdinaryElementEditable(@TempDir Path root) throws IOException {
    String design =
        """
        template downgrade warning { code = "AE4090" reason = "example" }
        chime plain { pulse low { count = 3 } }
        downgrade plain = warning
        """;
    var captured = new TemplateFixtures().inspect(design, "", "");
    var expansion = captured.boundSite().orElseThrow().expansion();
    var members = new DesignChange.Members(Map.of("beats", "[{ key = plain_low count = 4 }]"), "");
    var batch = request(design.getBytes(UTF_8), element(captured, 0), List.of(members), null);
    var result =
        assertInstanceOf(
            DesignRewrite.Written.class,
            DesignPrinter.print(root, batch, null, expansion.generated()));
    String text = new String(result.files().getFirst().after().bytes(), UTF_8);
    assertEquals(design.replace("count = 3", "count = 4"), text);
    var range = new SourceRange(new Place.Position(PATH, 3, 1), new Place.Position(PATH, 3, 26));
    assertEquals(List.of("plain"), expansion.names(range));
    assertTrue(expansion.origins(range).containsKey("code"));
  }

  @Test
  void aLiteralRecordKeyIsNotAnInferredPath() throws IOException {
    String design =
        "template chime band { beats = [{ key = occupied count = 2 }] } chime first = band";
    var captured = new TemplateFixtures().inspect(design, "", "");
    var written = Set.of("band", "first");
    var reserved = Engine.reservations(written, metadata, List.of(element(captured, 0)));
    assertEquals(written, reserved);
    assertEquals(
        Set.of("first"), captured.boundSite().orElseThrow().expansion().generated().keySet());
  }

  @Test
  void aMixedBlockIdentifiesItsWrittenNestedCall() throws IOException {
    String design = "chime mixed {\n  pulse low = note\n  pulse high = note\n}\n";
    var bytes = new EditorResult.Source(design.getBytes(UTF_8));
    for (int line : List.of(1, 2, 3)) {
      var refused = Engine.refusedMember(bytes, new Place.Position(PATH, line, 3)).orElseThrow();
      String row = line == 3 ? "pulse high" : "pulse low";
      int origin = line == 3 ? 3 : 2;
      assertTrue(refused.reason().contains(row), refused.reason());
      assertTrue(refused.reason().contains("note"), refused.reason());
      assertTrue(refused.reason().contains(PATH + ":" + origin + ":"), refused.reason());
    }
    var captured = new TemplateFixtures().inspect(design, "template pulse note { count = 2 }", "");
    var generated = captured.boundSite().orElseThrow().expansion().generated().get("mixed_low");
    assertTrue(TemplateWrites.reason("mixed_low", generated).contains(PATH + ":2:"));
  }

  @Test
  void aBatchChecksAllTargetsBeforePrintingAnyBlock(@TempDir Path root) throws IOException {
    var path = root.resolve(PATH);
    Files.createDirectories(path.getParent());
    Files.write(path, source);
    var ordinary = new DesignChange.Members(Map.of("beats", "[{ key = plain_low count = 4 }]"), "");
    var occupied =
        new DesignChange.NewElement(COMPONENT, "chime", "second", Map.of(), Optional.empty());
    var batch = request(3, List.of(ordinary, occupied));
    var refusal = assertInstanceOf(DesignRewrite.Refused.class, Engine.rewriteDesign(root, batch));
    assertTrue(refusal.reason().contains("second"), refusal.reason());
    assertTrue(refusal.reason().contains(PATH + ":4:"));
    assertEquals(new String(source, UTF_8), Files.readString(path));
    var projected =
        assertThrows(
            IllegalArgumentException.class,
            () -> Engine.projectMembers(root, request(0, List.of(ordinary))));
    assertTrue(projected.getMessage().contains(PATH + ":3:"));
  }

  @Test
  void aGeneratedPathCannotBeClaimedAsAnAddition(@TempDir Path root) throws IOException {
    var ordinary = new DesignChange.Members(Map.of("beats", "[{ key = plain_low count = 4 }]"), "");
    var occupied =
        new DesignChange.NewElement(COMPONENT, "chime", "second_high", Map.of(), Optional.empty());
    var generated = inspection.boundSite().orElseThrow().expansion().generated();
    var batch = request(3, List.of(ordinary, occupied));
    var refusal =
        assertInstanceOf(
            DesignRewrite.Refused.class, DesignPrinter.print(root, batch, null, generated));
    assertTrue(refusal.reason().contains("second_high"));
    assertTrue(refusal.reason().contains(PATH + ":4:"));
    assertTrue(refusal.reason().contains(PATH + ":1:"));
  }
}
