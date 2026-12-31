package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises the world-rooted design walk and the local identities delivered to lowering.
class WorldDesignTest {
  private static final String PART =
      "cells part { box = { min = [0,0,0] max = [0,0,0] } " + "block = \"minecraft:stone\" }";
  private static final String PROTECTION =
      "protection guard { box = { min = [0,0,0] " + "max = [0,0,0] } allows = [bay.part] }";

  @TempDir Path root;

  @BeforeEach
  void world() throws IOException {
    write("world.ae", "world hall { format = 2 language = 1 }");
    write(
        "bay/assembly.ae",
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");
    write(".ae-world/format.json", "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
  }

  private void write(String path, String text) throws IOException {
    Path file = root.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }

  @Test
  void capturedHeadersAreExcludedButHeaderNamedKindsRemainAvailable() throws IOException {
    var sources =
        new java.util.LinkedHashMap<String, org.assemblyengine.engine.editor.EditorResult.Source>();
    for (String path : List.of("world.ae", "bay/assembly.ae")) {
      sources.put(
          path,
          new org.assemblyengine.engine.editor.EditorResult.Source(
              Files.readAllBytes(root.resolve(path))));
    }
    sources.put(
        "bay/part.ae",
        new org.assemblyengine.engine.editor.EditorResult.Source(
            "world item {}\nassembly bay.other {}\n"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    assertEquals(Set.of("item", "other"), org.assemblyengine.engine.Engine.blockNames(sources));
    sources.put(
        "other/part.ae",
        new org.assemblyengine.engine.editor.EditorResult.Source(
            "world outside {}\nassembly other.item {}\n"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    assertEquals(Set.of("item", "other"), DesignPrinter.names(sources, WorldLayout.open(root)));
    String library = ".ae-world/libraries/locked";
    sources.put(
        library + "/signs.ae",
        new org.assemblyengine.engine.editor.EditorResult.Source(
            "world bay.gate {}\n".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    assertEquals(
        Set.of("item", "other", "gate"),
        org.assemblyengine.engine.Engine.blockNames(
            WorldLayout.open(root), Set.of(library), sources));
  }

  @Test
  void printerDataMembersUseTheAssemblyLocalKeyInAllThreeEditPaths() throws IOException {
    var engine = new org.assemblyengine.engine.Engine(WorldLayout.open(root));
    var path = "bay/part.ae";
    var source = "sample part {}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    var start = new Place.Position(path, 1, 1);
    var fields =
        Map.of(
            "input",
            new org.assemblyengine.engine.editor.MemberEdit.Declaration(
                "DATA_FILE", true, List.of(), List.of()));
    var inputs =
        List.of(
            new org.assemblyengine.engine.editor.EditorResult.Input(
                "data", "bay/data/sample", java.util.Optional.of("digest")));
    var changes = Map.of("input", "\"sample\"");
    var edited = org.assemblyengine.engine.editor.MemberEdit.Edited.class;
    org.junit.jupiter.api.Assertions.assertInstanceOf(
        edited,
        engine.printMember(
            path,
            source,
            start,
            fields,
            "input",
            new org.assemblyengine.canonical.json.JsonString("sample"),
            inputs,
            Map.of(),
            Map.of()));
    org.junit.jupiter.api.Assertions.assertInstanceOf(
        edited,
        engine.printProposal(path, source, start, fields, changes, inputs, Map.of(), Map.of()));
    org.junit.jupiter.api.Assertions.assertInstanceOf(
        edited,
        engine.printScratch(
            path, source, "sample", "other", fields, changes, inputs, Map.of(), Map.of()));
    assertTrue(
        engine.printMember(
                path,
                source,
                start,
                fields,
                "input",
                new org.assemblyengine.canonical.json.JsonString("absent"),
                inputs,
                Map.of(),
                Map.of())
            instanceof org.assemblyengine.engine.editor.MemberEdit.InvalidValue);
  }

  @Test
  void mappedDesignIsEditableOnlyWhilePresentInTheCaptureAndOnDisk() throws IOException {
    write(
        ".ae-world/format.json",
        "{\"features\":[],\"format\":2,\"legacy\":{\"acceptances\":0,\"archive\":\"sha256:"
            + "0".repeat(64)
            + "\",\"assembly\":\"bay\",\"design_paths\":{\"assembly.ae\":\"assembly_design.ae\"},"
            + "\"manifest\":null,\"plans\":{},\"receipts\":0},\"world\":\"hall\"}");
    var layout = WorldLayout.open(root);
    var mapped = layout.designPath("assembly.ae");
    assertEquals("bay/assembly_design.ae", mapped);
    write(mapped, PART);
    assertEquals("", DesignPrinter.refusedFile(layout, Set.of(mapped), Set.of(mapped), mapped));
    assertFalse(DesignPrinter.refusedFile(layout, Set.of(), Set.of(), mapped).isEmpty());
    Files.delete(root.resolve(mapped));
    assertFalse(
        DesignPrinter.refusedFile(layout, Set.of(mapped), Set.of(mapped), mapped).isEmpty());
    assertFalse(DesignPrinter.refusedFile(layout, Set.of(), Set.of(), mapped).isEmpty());
  }

  @Test
  void designOffersKeepQualifiedNamesAndRefuseHeaderOrForeignDestinations() throws IOException {
    var layout = WorldLayout.open(root);
    var files = Set.of("world.ae", "bay/assembly.ae", "bay/part.ae");
    for (String rejected :
        List.of("world.ae", "bay/assembly.ae", "other/part.ae", "bay/../part.ae")) {
      assertFalse(DesignPrinter.refusedFile(layout, files, files, rejected).isEmpty());
    }
    assertEquals("", DesignPrinter.refusedFile(layout, files, files, "bay/part.ae"));
    assertEquals("", DesignPrinter.refusedFile(layout, files, files, "bay/world.ae"));
    Files.createSymbolicLink(root.resolve("bay/part.ae"), root.resolve("world.ae"));
    assertFalse(DesignPrinter.refusedFile(layout, files, files, "bay/part.ae").isEmpty());
    var input = "sample bay.part { value = 1 }".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    var sources =
        Map.of("bay/part.ae", new org.assemblyengine.engine.editor.EditorResult.Source(input));
    assertEquals(Set.of("part"), DesignPrinter.names(sources, layout));
    var field =
        new org.assemblyengine.engine.editor.MemberEdit.Declaration(
            "INTEGER", false, List.of(), List.of());
    var result =
        MemberPrinter.proposal(
            "bay/part.ae",
            input,
            new Place.Position("bay/part.ae", 1, 1),
            Map.of("value", field),
            Map.of("value", "2"),
            List.of(),
            Map.of(),
            Map.of());
    var edited =
        org.junit.jupiter.api.Assertions.assertInstanceOf(
            org.assemblyengine.engine.editor.MemberEdit.Edited.class, result);
    assertEquals("sample bay.part {\n  value = 2\n}", edited.block());
  }

  @Test
  void qualifiedEditorNamesAndTypedReferencesSurvivePrintingAndDigesting() throws IOException {
    var engine = new org.assemblyengine.engine.Engine(WorldLayout.open(root));
    var path = "bay/part.ae";
    var start = new Place.Position(path, 1, 1);
    var kind =
        new org.assemblyengine.engine.editor.EditorResult.Kind(
            "fixture.parts",
            "world",
            Map.of("target", "ELEMENT", "value", "INTEGER"),
            List.of(),
            List.of(),
            java.util.Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    var inputs =
        List.of(
            new org.assemblyengine.engine.editor.EditorResult.Input(
                "design", "world.ae", java.util.Optional.empty()));
    var local = "world item { target = part value = 1 }";
    var qualified = "world bay.item { target = bay.part value = 1 }";
    var bytes = qualified.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    var sources = Map.of(path, new org.assemblyengine.engine.editor.EditorResult.Source(bytes));
    assertEquals(Set.of("item"), DesignPrinter.names(sources, WorldLayout.open(root)));
    var field =
        new org.assemblyengine.engine.editor.MemberEdit.Declaration(
            "INTEGER", false, List.of(), List.of());
    var edit =
        engine.printMember(
            path,
            bytes,
            start,
            Map.of("value", field),
            "value",
            new org.assemblyengine.canonical.json.JsonInteger(2),
            inputs,
            Map.of(),
            Map.of());
    var changed =
        org.junit.jupiter.api.Assertions.assertInstanceOf(
            org.assemblyengine.engine.editor.MemberEdit.Edited.class, edit);
    assertTrue(changed.block().contains("target = bay.part"));
    assertEquals(
        DesignPrinter.digestTexts(
                path,
                local.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                start,
                kind,
                Map.of("value", "2"),
                inputs,
                Map.of(),
                Map.of())
            .orElseThrow(),
        DesignPrinter.digestTexts(
                path, bytes, start, kind, Map.of("value", "2"), inputs, Map.of(), Map.of())
            .orElseThrow());
    assertEquals("bay/settings.ae", engine.designPath("settings.ae"));
    assertFalse(engine.editableDesign("world.ae"));
    assertFalse(engine.editableDesign("bay/assembly.ae"));
    assertTrue(engine.editableDesign(path));
  }

  @Test
  void readsOnlyAssemblyDesignsAndTheHeadersInWorldRelativeOrder() throws IOException {
    write("other.ae", PART);
    write("bay/.hidden/other.ae", PART);
    write("bay/data/other.ae", PART);
    write("bay/sub/assembly.ae", PART);
    write("bay/parts.ae", PROTECTION);
    write("bay/site.ae", "owns part { roles = [\"core:base\"] }");
    write(".ae-world/undo.pack.bin", "unrelated");
    var layout = WorldLayout.open(root);
    assertEquals(
        List.of(
            "bay/assembly.ae", "bay/parts.ae", "bay/site.ae", "bay/sub/assembly.ae", "world.ae"),
        SiteDirectory.list(layout, List.of()));
    var inspection = inspect(layout);
    assertEquals(List.of(), inspection.findings());
    var site = inspection.boundSite().orElseThrow();
    assertEquals("hall", site.name());
    assertEquals(Set.of("part"), site.allows().get("guard"));
    assertEquals(Set.of("core:base"), site.roles().get("part"));
    assertEquals(
        SiteDirectory.list(layout, List.of()),
        site.files().stream().map(Site.ModelFile::path).toList());
  }

  @Test
  void comparesQualifiedNamesAfterBindingButKeepsTheWrittenSpanAndHash() throws IOException {
    write("bay/part.ae", PART);
    var layout = WorldLayout.open(root);
    var local = inspect(layout);
    write("bay/part.ae", PART.replace("cells part", "cells bay.part"));
    var full = inspect(layout);
    assertEquals(List.of(), full.findings());
    assertEquals(
        local.boundSite().orElseThrow().elements(), full.boundSite().orElseThrow().elements());
    assertFalse(
        local.boundSite().orElseThrow().files().equals(full.boundSite().orElseThrow().files()));
    var element = full.elements().orElseThrow().getFirst();
    assertEquals("bay.part", element.name());
    assertEquals(new Place.Position("bay/part.ae", 1, 7), element.nameStart());
    assertEquals(new Place.Position("bay/part.ae", 1, 15), element.nameEnd());
    write("bay/again.ae", PART);
    assertEquals(
        List.of("bay.part", "bay.part"),
        inspect(layout).findings().stream()
            .filter(finding -> finding.code() == Code.DUPLICATE_ELEMENT)
            .map(Finding.Named.class::cast)
            .map(Finding.Named::name)
            .toList());
  }

  @Test
  void preservesLocalExtensionInputsAndCanonicalMemberText() throws IOException {
    write("world.ae", "world hall { language = 1 format = 2 uses = [\"fixture.parts\"] }");
    var layout = WorldLayout.open(root);
    var fields =
        Map.of(
            "target",
            Kinds.Declared.required(Kinds.Type.ELEMENT),
            "others",
            Kinds.Declared.required(Kinds.Type.ELEMENTS),
            "label",
            Kinds.Declared.required(Kinds.Type.NAME));
    var kinds = new Kinds(Map.of("fixture.parts", Map.of("world", fields)), Map.of(), Map.of());
    String local = "world item { target = part others = [item,part] label = label }";
    write("bay/parts.ae", PART + "\n" + local);
    var original = inspect(layout, kinds).boundSite().orElseThrow().extensions().getFirst();
    write(
        "bay/parts.ae",
        PART
            + "\n"
            + "world bay.item { target = bay.part others = [bay.item,bay.part] label = label }");
    var qualified = inspect(layout, kinds).boundSite().orElseThrow().extensions().getFirst();
    assertEquals(original, qualified);
    assertEquals(new Site.MemberValue.ElementValue("part"), qualified.members().get("target"));
    assertEquals(
        new Site.MemberValue.ElementsValue(List.of("item", "part")),
        qualified.members().get("others"));
    write("bay/parts.ae", local.replace("label = label", "label = bay.label"));
    assertFalse(inspect(layout, kinds).findings().isEmpty());
  }

  @Test
  void bindsUsesFromTheCurrentHeaderInTheirDeclaredOrder() throws IOException {
    var kinds =
        new Kinds(
            Map.of(
                "fixture.old", Map.of("first", Map.of()),
                "fixture.new", Map.of("second", Map.of()),
                "fixture.extra", Map.of()),
            Map.of(),
            Map.of());
    write("world.ae", "world hall { format = 2 language = 1 uses = [\"fixture.old\"] }");
    write("bay/part.ae", "first item {}");
    var layout = WorldLayout.open(root);
    assertEquals(List.of("fixture.old"), inspect(layout, kinds).uses().orElseThrow());

    String changed =
        "world hall { format = 2 language = 1 uses = [\"fixture.new\", \"fixture.extra\"] }";
    var buffers =
        Map.of(
            "world.ae", changed.getBytes(java.nio.charset.StandardCharsets.UTF_8),
            "bay/part.ae", "second item {}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    var captured = SiteDirectory.captureWithDisk(layout, List.of(), buffers);
    var unsaved = SiteCheck.inspect(layout, captured.effective(), kinds, path -> false, List.of());
    assertEquals(List.of("fixture.new", "fixture.extra"), unsaved.uses().orElseThrow());
    write("world.ae", changed);
    assertTrue(inspect(layout, kinds).boundSite().isEmpty());
    write("bay/part.ae", "second item {}");
    var edited = inspect(layout, kinds);
    assertEquals(List.of("fixture.new", "fixture.extra"), edited.uses().orElseThrow());
    assertEquals(
        unsaved.boundSite().orElseThrow().extensions(),
        edited.boundSite().orElseThrow().extensions());
    assertEquals(
        inspect(WorldLayout.open(root), kinds).boundSite().orElseThrow().extensions(),
        edited.boundSite().orElseThrow().extensions());
    write("world.ae", "world hall { format = 2 language = 1 }");
    assertTrue(inspect(layout, kinds).boundSite().isEmpty());
  }

  @Test
  void refusesChangedHeadersDuringCapture() throws IOException {
    var layout = WorldLayout.open(root);
    write("world.ae", "world other { language = 1 format = 2 }");
    assertFalse(inspect(layout).findings().isEmpty());
    write("world.ae", "world hall { language = 1 format = 1 }");
    assertTrue(inspect(layout).boundSite().isEmpty());
    write("world.ae", "");
    assertFalse(inspect(layout).findings().isEmpty());
    write("world.ae", "world hall { language = 1 format = 2 }");
    write(
        "bay/assembly.ae",
        Files.readString(root.resolve("bay/assembly.ae")).replace("bay", "other"));
    assertTrue(inspect(layout).boundSite().isEmpty());
    Files.delete(root.resolve("bay/assembly.ae"));
    assertTrue(inspect(layout).boundSite().isEmpty());
  }

  @Test
  void rejectsForeignNamesAndDottedNonElementPositions() throws IOException {
    var layout = WorldLayout.open(root);
    for (String text :
        List.of(
            PART.replace("part", "other.part"),
            PART.replace("part", "bay.other.part"),
            PART.replace("part", "bay."),
            PART.replace("part", ".part"),
            PART.replace("part", "bay..part"),
            PART.replace("part", "bay.part").replace("block =", "block = bay.part other ="),
            PROTECTION.replace("guard", "bay.guard"),
            PROTECTION.replace("bay.part", "other.part"),
            PART.replace("block =", "properties = { mode = bay.part } block ="))) {
      write("bay/part.ae", text);
      assertFalse(inspect(layout).findings().isEmpty(), text);
    }
    write("bay/part.ae", PART + "\n" + PROTECTION.replace("bay.part", "part, bay.part"));
    assertTrue(inspect(layout).findings().stream().anyMatch(f -> f.code() == Code.PROTECTION));
  }

  private static SiteCheck.Inspection inspect(WorldLayout layout) throws IOException {
    return inspect(layout, Kinds.NONE);
  }

  /// Read the exact bytes selected by the walk, with synthetic declarations supplied directly.
  private static SiteCheck.Inspection inspect(WorldLayout layout, Kinds kinds) throws IOException {
    var files = new java.util.LinkedHashMap<String, byte[]>();
    for (String path : SiteDirectory.list(layout, List.of())) {
      files.put(path, Files.readAllBytes(layout.root().resolve(path)));
    }
    return SiteCheck.inspect(layout, files, kinds, path -> false, List.of());
  }
}
