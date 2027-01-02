package org.assemblyengine.engine.language;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorResult.NameRule;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// Check written and default references after binding has attempted every instance.
class TemplateFailedTargetConformanceTest {
  private static final String WORLD =
      "world hall { format = 2 language = 1 uses = [\"sample.music\"] }";
  private static final String ASSEMBLY =
      "assembly main { dimension = \"minecraft:overworld\" "
          + "bounds = { min = [0, 0, 0] max = [9, 9, 9] } }";

  private static Kinds.Declared source(@Nullable String byDefault) {
    return new Kinds.Declared(
        Kinds.Type.ELEMENT,
        true,
        List.of(),
        List.of(),
        false,
        Optional.empty(),
        false,
        Optional.ofNullable(byDefault),
        new NameRule(Optional.of(List.of("bell")), false));
  }

  private static List<Finding> check(String first, String second) {
    var kinds =
        new Kinds(
            Map.of(
                "sample.music",
                Map.of(
                    "bell", Map.of(),
                    "muted", Map.of(),
                    "song", Map.of("source", source(null)),
                    "fallback", Map.of("source", source("stone")))),
            Map.of(),
            Map.of());
    var world =
        new WorldView(
            Path.of("."),
            "hall",
            List.of("sample.music"),
            "main",
            "minecraft:overworld",
            new Box(new Position(0, 0, 0), new Position(9, 9, 9)),
            new WorldFormat(Optional.empty(), Map.of())) {};
    var files =
        Map.of(
            "world.ae", WORLD.getBytes(UTF_8),
            "main/assembly.ae", ASSEMBLY.getBytes(UTF_8),
            "main/a.ae", first.getBytes(UTF_8),
            "main/b.ae", second.getBytes(UTF_8));
    return SiteCheck.inspect(world, files, kinds, path -> false, List.of()).findings();
  }

  @Test
  void onlyTheUnknownTemplateIsReportedForBothUsesOfItsInstance() {
    var findings = check("bell stone = missing", "song dawn { source = stone } fallback dusk {}");
    assertEquals(List.of("AE2703"), findings.stream().map(f -> f.code().text()).toList());
  }

  @Test
  void anIndependentMissingNameIsStillReportedEvenForAnEarlierFile() {
    var findings =
        check("song dawn { source = stone } song dusk { source = absent }", "bell stone = missing");
    assertEquals(
        List.of("AE2530", "AE2703"), findings.stream().map(f -> f.code().text()).sorted().toList());
    var reference =
        (Finding.Named)
            findings.stream()
                .filter(f -> f.code() == Code.ELEMENT_REFERENCE)
                .findFirst()
                .orElseThrow();
    assertEquals("absent", reference.name());
    assertEquals(Cause.UNKNOWN_ELEMENT, reference.cause());
  }

  @Test
  void aMissingDefaultWithoutAnInstanceStillFails() {
    var finding = check("fallback dusk {}", "").getFirst();
    assertEquals(Code.MEMBER_DEFAULT, finding.code());
    assertEquals(Cause.UNKNOWN_ELEMENT, finding.cause());
  }

  @Test
  void anExpandedInstanceOfTheWrongKindStillFails() {
    var finding =
        check("template muted base {} muted stone = base", "song dawn { source = stone }")
            .getFirst();
    assertEquals(Code.ELEMENT_REFERENCE, finding.code());
    assertEquals(Cause.WRONG_KIND, finding.cause());
  }
}
