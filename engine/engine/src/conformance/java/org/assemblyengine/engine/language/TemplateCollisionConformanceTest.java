package org.assemblyengine.engine.language;

import static org.assemblyengine.engine.language.TemplateBindingConformanceTest.checkFindings;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.util.List;
import org.assemblyengine.engine.core.Outcome;
import org.junit.jupiter.api.Test;

/// Generated paths share the namespace of declared elements regardless of binding order.
class TemplateCollisionConformanceTest {
  private final TemplateFixtures fixtures = new TemplateFixtures();

  TemplateCollisionConformanceTest() throws IOException {}

  @Test
  void generatedPathCannotTakeADeclarationInEitherOrder() throws IOException {
    String written = TemplateFixtures.read("edits/written");
    for (String declaration :
        List.of(
            "chime first_high {}",
            "chime main.first_high {}",
            "chime first_high = band",
            "template chime first_high {}")) {
      String token = declaration.contains("main.") ? "main.first_high" : "first_high";
      check(written + declaration, "2 high | 3 first | 7 " + token, "high", "first");
      check(declaration + "\n" + written, "3 high | 4 first | 1 " + token, "high", "first");
    }
  }

  @Test
  void aNestedCallReservesItsPathEvenWhenTheParentIsOrdinary() {
    String written =
        """
        template pulse note { count = 1 }
        chime first { pulse high = note }
        chime first_high {}
        """;
    check(written, "2 high | 2 first | 3 first_high", "high", "first");
  }

  @Test
  void namedNestedRowsPointToTheSuffixInEitherOrder() {
    String definition = "template pulse note { count = 1 }\n";
    String generated = "pulse high = note { each west {} }";
    String plain = "pulse high_west { count = 2 }";
    for (String body : List.of(generated + "\n" + plain, plain + "\n" + generated)) {
      String ranges = body.startsWith(generated) ? "3 west | 4 high_west" : "4 west | 3 high_west";
      check(definition + "chime dawn {\n" + body + "\n}", ranges, "west", "dawn_high");
    }
    check(
        definition + "chime dawn { " + generated + " }\nchime dawn_high_west {}",
        "2 west | 2 dawn | 3 dawn_high_west",
        "west",
        "dawn_high");
  }

  @Test
  void anInheritedChildReservesItsFullPath() {
    String written =
        """
        template pulse note { count = 1 pulse echo { count = 2 } }
        chime first { pulse high = note }
        chime first_high_echo {}
        """;
    check(written, "1 echo | 2 first | 3 first_high_echo", "echo", "first_high");
  }

  @Test
  void aliasesAcrossParentBoundariesRetainBothInstances() {
    String written =
        """
        template chime band { pulse high_echo { count = 1 } }
        template chime pair { pulse echo { count = 2 } }
        chime first = band
        chime first_high = pair
        """;
    check(written, "2 echo | 4 first_high | 1 high_echo | 3 first", "echo", "first_high");
  }

  @Test
  void ordinaryPathsAreLocalUntilOneIsGenerated() {
    String ordinary = "chime first_high { pulse echo { count = 2 } }";
    String written = "chime first { pulse high_echo { count = 1 } }\n";
    bound(written + ordinary + "\nchime first_high_echo {}");
    bound("template chime unused {}\n" + written + ordinary + "\nchime first_high_echo {}");
    String generated =
        "template chime band { pulse high_echo { count = 1 } }\nchime first = band\n";
    check(
        generated + ordinary,
        "1 high_echo | 2 first | 3 echo | 3 first_high",
        "high_echo",
        "first");
    check(
        ordinary + "\n" + generated,
        "2 high_echo | 3 first | 1 echo | 1 first_high",
        "high_echo",
        "first");
  }

  @Test
  void ancillaryNamesCanStillDescribeAnElement() {
    String written =
        """
        template chime band { pulse high { count = 1 } }
        chime first = band
        template downgrade warning { code = "AE4090" reason = "example" }
        downgrade first = warning
        """;
    bound(written);
  }

  private void check(String source, String ranges, String row, String instance) {
    var result = fixtures.bind(source);
    checkFindings(source, result, List.of("AE2707 duplicate_element | " + ranges));
    var finding = ((Outcome.Refused<?>) result).findings().getFirst();
    assertEquals(
        "Row `"
            + row
            + "` of `"
            + instance
            + "` would make another `"
            + instance
            + "_"
            + row
            + "`.",
        finding.message());
  }

  private void bound(String source) {
    var result = fixtures.bind(source);
    assertInstanceOf(Outcome.Done.class, result, result.toString());
  }
}
