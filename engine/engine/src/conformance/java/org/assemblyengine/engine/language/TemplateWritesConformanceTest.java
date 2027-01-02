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
import org.assemblyengine.engine.editor.DesignChange;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.MemberEdit;
import org.assemblyengine.engine.solve.DesignRewrite;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.NestedBlock;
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
  void generatedNamesKeepTheirOwnCallEvenWhenTheValueTokenIsShared() {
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
    var refused = Engine.refusedName(metadata, List.of(element(0), element(1)), "second_high");
    assertTrue(refused.orElseThrow().reason().contains(PATH + ":4:"));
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
    return new DesignRewrite.Request(
        Map.of(PATH, new EditorResult.Source(source)),
        metadata,
        new EditorResult.RegisteredLoad(Map.of(), List.of(), Optional.empty()),
        new EditorResult.AuthoringCapture(Map.of(), Map.of(), Map.of(), Map.of()),
        List.of(),
        new DesignRewrite.Origin.Solved(element(target), List.of()),
        Set.of(COMPONENT),
        changes,
        Map.of());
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
