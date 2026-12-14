package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;

/// Pins each character that makes a `downgrade` block's reason blank. A design file is UTF-8 with
/// no escape for these characters, so they are given here by code point, which the formatter keeps
/// as written where it would turn a Java escape into an invisible character; the cases of the
/// language fixtures show the finding itself with U+0020 and U+3000.
class DowngradeBindingTest {
  private static final String SITE =
      """
      site hall {
        language = 1
        dimension = "minecraft:overworld"
        bounds = {
          min = [0, 0, 0]
          max = [15, 15, 15]
        }
      }
      """;

  /// The characters of the Unicode categories Zs, Zl and Zp that make a reason blank: U+0020,
  /// U+00A0, U+1680, U+2000 to U+200A, U+2028, U+2029, U+202F, U+205F and U+3000.
  private static final List<String> BLANKS =
      List.of(
              0x0020, 0x00A0, 0x1680, 0x2000, 0x2001, 0x2002, 0x2003, 0x2004, 0x2005, 0x2006,
              0x2007, 0x2008, 0x2009, 0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000)
          .stream()
          .map(Character::toString)
          .toList();

  // The findings of a site whose floor has a `downgrade` block with the reason given.
  private static List<Finding> check(String reason) {
    String floor =
        """
        cells floor {
          box = {
            min = [0, 0, 0]
            max = [15, 0, 15]
          }
          block = "minecraft:stone"
        }

        downgrade floor {
          code = "AE4171"
          reason = "%s"
        }
        """
            .replace("%s", reason);

    var files = new LinkedHashMap<String, byte[]>();
    files.put("site.ae", SITE.getBytes(StandardCharsets.UTF_8));
    files.put("floor.ae", floor.getBytes(StandardCharsets.UTF_8));

    return TestSites.check(files, Kinds.NONE);
  }

  @Test
  void aReasonOfEachBlankCharacterAloneOrOfAllOfThemIsBlank() {
    var reasons = new ArrayList<>(BLANKS);
    reasons.add(String.join("", BLANKS));

    for (String reason : reasons) {
      List<Finding> findings = check(reason);

      String at = name(reason);
      assertEquals(1, findings.size(), at + " " + findings);
      Finding finding = assertInstanceOf(Finding.Named.class, findings.getFirst());
      assertEquals(Code.DOWNGRADE, finding.code(), at);
      assertEquals(Cause.BLANK_REASON, finding.cause(), at);
      assertEquals("floor", ((Finding.Named) finding).name(), at);
      assertEquals(new Place.Position("floor.ae", 11, 12), finding.place(), at);
    }
  }

  @Test
  void aBlankCharacterWithALetterIsAReason() {
    for (String blank : BLANKS) {
      assertEquals(List.of(), check(blank + "a"), name(blank));
    }
  }

  // The code points of a reason, for a failure message.
  private static String name(String reason) {
    return reason.codePoints().mapToObj(Integer::toHexString).toList().toString();
  }
}
