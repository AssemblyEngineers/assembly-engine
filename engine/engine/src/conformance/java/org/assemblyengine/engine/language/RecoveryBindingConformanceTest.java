package org.assemblyengine.engine.language;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult.NameRule;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// A refused design can still establish names, visibility and dependencies across files.
class RecoveryBindingConformanceTest {
  private static final String COMPONENT = "fixture.glint";
  private static final String LIBRARY = TemplateFixtures.LIBRARY + "/design.ae";
  private static final String DESIGN = "main/design.ae";
  private static final WorldView WORLD =
      new WorldView(
          Path.of("."),
          "hall",
          List.of(COMPONENT),
          "main",
          "minecraft:overworld",
          new Box(new Position(-16, -16, -16), new Position(16, 16, 16)),
          new WorldFormat(Optional.empty(), Map.of())) {};

  private static List<Finding> check(String design, String library) throws IOException {
    var source =
        new Kinds.Declared(
            Kinds.Type.ELEMENT,
            false,
            List.of(),
            List.of(),
            false,
            Optional.empty(),
            false,
            Optional.empty(),
            new NameRule(Optional.of(List.of("bell")), false));
    var kinds =
        new Kinds(
            Map.of(COMPONENT, Map.of("bell", Map.of(), "song", Map.of("source", source))),
            Map.of(),
            Map.of(TemplateFixtures.LIBRARY, List.of(COMPONENT)));
    var files =
        Map.of(
            "world.ae",
            TemplateFixtures.read("world").getBytes(UTF_8),
            "main/assembly.ae",
            TemplateFixtures.read("assembly").getBytes(UTF_8),
            DESIGN,
            design.getBytes(UTF_8),
            LIBRARY,
            library.getBytes(UTF_8));
    var result = SiteCheck.inspect(WORLD, files, kinds, path -> false, List.of());
    assertTrue(result.boundSite().isEmpty());
    assertTrue(result.elements().isEmpty());
    return result.findings();
  }

  @Test
  void aLibraryCannotUseAnUnavailableNameFromItsCaller() throws IOException {
    var findings =
        check(
            """
            song first { source = std_bell }
            bell second = std_tone
            bell main.local { pitch : 2 }
            template bell tone { pitch : 1 }
            """,
            """
            bell std_bell { pitch : 1 }
            template bell std_tone { pitch : 1 }
            song std_song { source = local }
            bell std_second = tone
            """);
    assertEquals(
        List.of(
            Cause.UNEXPECTED_CHARACTER,
            Cause.UNEXPECTED_CHARACTER,
            Cause.UNKNOWN_ELEMENT,
            Cause.UNKNOWN_TEMPLATE,
            Cause.UNEXPECTED_CHARACTER,
            Cause.UNEXPECTED_CHARACTER),
        findings.stream().map(Finding::cause).toList());
    assertEquals(new Place.Position(LIBRARY, 3, 26), findings.get(2).place());
    assertEquals(new Place.Position(LIBRARY, 4, 19), findings.get(3).place());
  }

  @Test
  void aCycleAndAnUnreadCallLeaveTheirInstancesUnavailable() throws IOException {
    var findings =
        check(
            """
            song one { source = first }
            song two { source = second }
            song three { source = tone }
            bell first = middle { extra = 1 }
            bell second = left
            template bell left = right
            template bell right = left
            template bell middle = tone
            template bell tone { pitch : 2 }
            """,
            "");
    assertEquals(
        List.of(Code.ELEMENT_REFERENCE, Code.MEMBER, Code.TEMPLATE_CYCLE, Code.SYNTAX),
        findings.stream().map(Finding::code).toList());
    assertEquals("tone", assertInstanceOf(Finding.Named.class, findings.getFirst()).name());
    assertEquals("extra", assertInstanceOf(Finding.Named.class, findings.get(1)).name());
  }

  @Test
  void aNamedRowReservesItsWrittenSuffixButLeavesTheUnsuffixedNameFree() throws IOException {
    var findings =
        check(
            """
            song one { source = line_west }
            song two { source = line }
            bell line = tone {
              each west { pitch : 1 }
            }
            """,
            "");
    assertEquals(
        List.of(Code.ELEMENT_REFERENCE, Code.SYNTAX),
        findings.stream().map(Finding::code).toList());
    assertEquals("line", assertInstanceOf(Finding.Named.class, findings.getFirst()).name());
  }

  @Test
  void anUnreadTemplateLeavesItsWrittenInstancesUnavailable() throws IOException {
    var findings =
        check(
            """
            template bell tone { pitch : 2 }
            bell line = tone { each west {} }
            song one { source = line_west }
            song two { source = line }
            """,
            "");
    assertEquals(
        List.of(Code.SYNTAX, Code.ELEMENT_REFERENCE),
        findings.stream().map(Finding::code).toList());
    assertEquals("line", assertInstanceOf(Finding.Named.class, findings.get(1)).name());
  }

  @Test
  void anUnreadCallWithinARowLeavesTheJoinedNameUnavailable() throws IOException {
    var findings =
        check(
            """
            template bell band {}
            template pulse note { pitch : 1 }
            bell dawn = band { each west { pulse high = note } }
            song one { source = dawn_west }
            song two { source = dawn }
            """,
            "");
    assertEquals(
        List.of(Code.SYNTAX, Code.ELEMENT_REFERENCE),
        findings.stream().map(Finding::code).toList());
    assertEquals("dawn", assertInstanceOf(Finding.Named.class, findings.getLast()).name());
  }

  @Test
  void anUnmatchedCloserCannotPreventChecksOfTheNextBlock() throws IOException {
    var findings = check("}\nbell next { extra = 1 }", "");
    assertEquals(List.of(Code.SYNTAX, Code.MEMBER), findings.stream().map(Finding::code).toList());
  }

  @Test
  void aQualifiedConflictUsesBothWrittenNamesAndLeavesTheTargetUnavailable() throws IOException {
    var findings =
        check(
            """
            song one { source = main.shared_name }
            song main.shared_name { source : sound }
            song shared_name { source = nothing }
            bell shared_name { extra = 1 }
            """,
            "");
    assertEquals(
        List.of(Code.DUPLICATE_ELEMENT, Code.SYNTAX, Code.ELEMENT_REFERENCE, Code.MEMBER),
        findings.stream().map(Finding::code).toList());
    var duplicate = findings.getFirst();
    assertEquals(
        List.of(
            new Place.Position(DESIGN, 2, 6),
            new Place.Position(DESIGN, 3, 6),
            new Place.Position(DESIGN, 4, 6)),
        duplicate.marks().stream().map(mark -> mark.range().start()).toList());
    assertEquals("nothing", assertInstanceOf(Finding.Named.class, findings.get(2)).name());
  }
}
