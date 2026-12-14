package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;

/// Pins the geometry of a box on every axis: a box is inverted when its `min` exceeds its `max` on
/// any one axis, and an element is outside the site's bounds when any one of its six limits is. The
/// fixtures show one axis each.
class SiteCheckTest {
  private static final String SITE =
      """
      site hall {
        language = 1
        dimension = "minecraft:overworld"
        bounds = {
          min = [0, 0, 0]
          max = [10, 10, 10]
        }
      }
      """;

  private static List<String> check(String min, String max) {
    String floor =
        "cells floor { box = { min = %s max = %s } block = \"minecraft:stone\" }"
            .formatted(min, max);

    Map<String, byte[]> files =
        Map.of(
            "site.ae", SITE.getBytes(StandardCharsets.UTF_8),
            "floor.ae", floor.getBytes(StandardCharsets.UTF_8));

    return TestSites.check(files).stream()
        .map(f -> f.code().text() + " " + f.cause().text())
        .toList();
  }

  @Test
  void syntaxFindingsPrecedeBindingFindingsAcrossFiles() {
    var files =
        Map.of(
            "site.ae", SITE.getBytes(StandardCharsets.UTF_8),
            "binding.ae", "unknown example {}".getBytes(StandardCharsets.UTF_8),
            "syntax.ae", "cells broken {".getBytes(StandardCharsets.UTF_8));

    assertEquals(
        List.of("AE1001"), TestSites.check(files).stream().map(f -> f.code().text()).toList());
  }

  @Test
  void inMemoryBindingReportsEveryReservedFileButIgnoresUnlockedLibraries() {
    var files =
        Map.of(
            "site.ae",
            SITE.getBytes(StandardCharsets.UTF_8),
            "data/solved/zeta.grade",
            new byte[0],
            "data/solved/alpha.grade",
            new byte[0],
            ".ae/libraries/unlocked/data/solved/spare.grade",
            new byte[0]);
    var refused =
        (Outcome.Refused<Site>) SiteCheck.inspect(files, Kinds.NONE, files::containsKey).outcome();
    assertEquals(
        List.of("data/solved/alpha.grade", "data/solved/zeta.grade"),
        refused.findings().stream()
            .map(finding -> ((org.assemblyengine.engine.core.Finding.Named) finding).name())
            .toList());
  }

  @Test
  void syntaxFindingsPrecedeFormFindingsAcrossFiles() {
    var files =
        Map.of(
            "site.ae", SITE.getBytes(StandardCharsets.UTF_8),
            "syntax.ae", "cells broken {".getBytes(StandardCharsets.UTF_8),
            "form.ae",
                "cells floor { box = { min = [-1, 0, 0] max = [1, 0, 0] } block = \"minecraft:stone\" }"
                    .getBytes(StandardCharsets.UTF_8));

    assertEquals(
        List.of("AE1001"), TestSites.check(files).stream().map(f -> f.code().text()).toList());
  }

  @Test
  void bindingFindingsPrecedeFormFindingsAcrossFiles() {
    var files =
        Map.of(
            "site.ae", SITE.getBytes(StandardCharsets.UTF_8),
            "binding.ae", "unknown example {}".getBytes(StandardCharsets.UTF_8),
            "form.ae",
                "cells floor { box = { min = [-1, 0, 0] max = [1, 0, 0] } block = \"minecraft:stone\" }"
                    .getBytes(StandardCharsets.UTF_8));

    assertEquals(
        List.of("AE2002"), TestSites.check(files).stream().map(f -> f.code().text()).toList());
  }

  @Test
  void bindingRetainsSourceRangesWhenTheFormIsRefused() {
    String text =
        "cells floor { box = { min = [-1, 0, 0] max = [1, 0, 0] } block = \"minecraft:stone\" }";
    var files =
        Map.of(
            "site.ae", SITE.getBytes(StandardCharsets.UTF_8),
            "floor.ae", text.getBytes(StandardCharsets.UTF_8));

    var inspection = SiteCheck.inspect(files, Kinds.NONE, _ -> false);

    assertEquals(true, inspection.outcome() instanceof Outcome.Refused<?>);
    var element = inspection.elements().orElseThrow().getFirst();
    assertEquals("floor", element.name());
    assertEquals("cells", element.kind());
    assertEquals("kernel", element.component());
    assertEquals(new Place.Position("floor.ae", 1, 1), element.start());
    assertEquals(new Place.Position("floor.ae", 1, text.length() + 1), element.end());
    assertEquals(new Place.Position("floor.ae", 1, 7), element.nameStart());
    assertEquals(new Place.Position("floor.ae", 1, 12), element.nameEnd());
    assertEquals(java.util.Set.of("box", "block"), element.members().keySet());
  }

  @Test
  void syntaxRefusalHasNoBoundElements() {
    var files = Map.of("broken.ae", "cells broken {".getBytes(StandardCharsets.UTF_8));

    var inspection = SiteCheck.inspect(files, Kinds.NONE, _ -> false);

    assertEquals(true, inspection.elements().isEmpty());
  }

  @Test
  void bindingRangesUseCodePointsAndEndAfterTheClosingBrace() {
    String text =
        """
        # 😀
        cells floor {
          box = { min = [0, 0, 0] max = [1, 0, 0] }
          block = "minecraft:stone"
        }
        """;
    var files =
        Map.of(
            "site.ae", SITE.getBytes(StandardCharsets.UTF_8),
            "floor.ae", text.getBytes(StandardCharsets.UTF_8));

    var element =
        SiteCheck.inspect(files, Kinds.NONE, _ -> false).elements().orElseThrow().getFirst();

    assertEquals(new Place.Position("floor.ae", 2, 1), element.start());
    assertEquals(new Place.Position("floor.ae", 2, 7), element.nameStart());
    assertEquals(new Place.Position("floor.ae", 2, 12), element.nameEnd());
    assertEquals(new Place.Position("floor.ae", 5, 2), element.end());
  }

  @Test
  void boundElementsKeepSourceOrderAndTheirRegisteredComponent() {
    var kinds = TestSites.kinds(Map.of("example.first", Map.of("pillar", Map.of())));
    var files =
        Map.of(
            "site.ae",
                SITE.replace("  bounds =", "  uses = [\"example.first\"]\n  bounds =")
                    .getBytes(StandardCharsets.UTF_8),
            "z.ae", "pillar last {}".getBytes(StandardCharsets.UTF_8),
            "a.ae", "pillar first {}\npillar second {}".getBytes(StandardCharsets.UTF_8));

    var elements = SiteCheck.inspect(files, kinds, _ -> false).elements().orElseThrow();

    assertEquals(
        List.of("first", "second", "last"),
        elements.stream().map(SiteCheck.BoundElement::name).toList());
    assertEquals(
        List.of("example.first", "example.first", "example.first"),
        elements.stream().map(SiteCheck.BoundElement::component).toList());
  }

  @Test
  void aBoxExactlyTheSizeOfTheBoundsIsInside() {
    assertEquals(List.of(), check("[0, 0, 0]", "[10, 10, 10]"));
  }

  @Test
  void aBoxIsInvertedWhenAnyOneAxisIs() {
    String inverted = "AE2004 inverted_box";

    assertEquals(List.of(inverted), check("[5, 0, 0]", "[4, 10, 10]"));
    assertEquals(List.of(inverted), check("[0, 5, 0]", "[10, 4, 10]"));
    assertEquals(List.of(inverted), check("[0, 0, 5]", "[10, 10, 4]"));
    assertEquals(List.of(), check("[5, 5, 5]", "[5, 5, 5]"));
  }

  @Test
  void aBoxIsOutsideWhenAnyOneLimitIs() {
    String outside = "AE3001 outside_bounds";

    assertEquals(List.of(outside), check("[-1, 0, 0]", "[10, 10, 10]"));
    assertEquals(List.of(outside), check("[0, -1, 0]", "[10, 10, 10]"));
    assertEquals(List.of(outside), check("[0, 0, -1]", "[10, 10, 10]"));
    assertEquals(List.of(outside), check("[0, 0, 0]", "[11, 10, 10]"));
    assertEquals(List.of(outside), check("[0, 0, 0]", "[10, 11, 10]"));
    assertEquals(List.of(outside), check("[0, 0, 0]", "[10, 10, 11]"));
  }
}
