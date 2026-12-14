package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;

/// Pins what the binding of an `owns` block takes from the components: the roles every used
/// component registered, including one that registered no element kind, and none of a component the
/// site does not use. The cases of the language fixtures show the findings themselves.
class OwnsBindingTest {
  private static final String SITE =
      """
      site hall {
        language = 1
        dimension = "minecraft:overworld"
        bounds = {
          min = [0, 0, 0]
          max = [15, 15, 15]
        }
        uses = ["example.roles"]
      }
      """;
  private static final String FLOOR =
      """
      cells floor {
        box = {
          min = [0, 0, 0]
          max = [15, 0, 15]
        }
        block = "minecraft:stone"
      }

      owns floor {
        roles = ["core:base", "roles:wall", "other:wall"]
      }
      """;

  // Two locked components that register no element kind, each with a role of its own.
  private static final Kinds KINDS =
      TestSites.kinds(
          Map.of("example.roles", Map.of(), "example.other", Map.of()),
          Map.of("example.roles", Set.of("roles:wall"), "example.other", Set.of("other:wall")));

  private static Map<String, byte[]> files(String floor) {
    var files = new LinkedHashMap<String, byte[]>();
    files.put("site.ae", SITE.getBytes(StandardCharsets.UTF_8));
    files.put("floor.ae", floor.getBytes(StandardCharsets.UTF_8));

    return files;
  }

  @Test
  void aRoleOfAUsedComponentIsListedWhateverItRegisteredAndOneOfAnotherIsNot() {
    List<Finding> findings = TestSites.check(files(FLOOR), KINDS);

    // `roles:wall` is the used component's, though it registered no kind, and `other:wall`
    // belongs to a component the site does not use.
    Finding refused = assertInstanceOf(Finding.Named.class, findings.getFirst());
    assertEquals(1, findings.size(), findings.toString());
    assertEquals(Code.OWNS, refused.code());
    assertEquals(Cause.UNKNOWN_ROLE, refused.cause());
    assertEquals("other:wall", ((Finding.Named) refused).name());
    assertEquals("The owns block for other:wall cannot be used: unknown_role.", refused.message());
    assertEquals(new Place.Position("floor.ae", 10, 39), refused.place());
  }

  @Test
  void aRoleListedTwiceIsNamedForTheRoleAtEachString() {
    String floor = FLOOR.replace("\"roles:wall\", \"other:wall\"", "\"core:base\"");

    List<Finding> findings = TestSites.check(files(floor), KINDS);

    // Both strings of the text get the finding, and it names the role.
    assertEquals(2, findings.size(), findings.toString());
    for (Finding finding : findings) {
      assertEquals(Cause.DUPLICATE_ROLE, finding.cause());
      assertEquals("core:base", assertInstanceOf(Finding.Named.class, finding).name());
    }
  }

  @Test
  void aRolesValueThatIsNotAListOfStringsIsAWrongTypeAtTheValue() {
    for (String value : List.of("\"core:base\"", "[1]", "[\"core:base\", 1]")) {
      String floor = FLOOR.replace("[\"core:base\", \"roles:wall\", \"other:wall\"]", value);

      List<Finding> findings = TestSites.check(files(floor), KINDS);

      // The value starts at the same column whatever it is, and it is not looked at further.
      Finding refused = assertInstanceOf(Finding.Named.class, findings.getFirst());
      assertEquals(1, findings.size(), value + ": " + findings);
      assertEquals(Code.VALUE, refused.code());
      assertEquals(Cause.WRONG_TYPE, refused.cause());
      assertEquals("roles", ((Finding.Named) refused).name());
      assertEquals(new Place.Position("floor.ae", 10, 11), refused.place());
    }
  }

  @Test
  void anOwnsBlockNeedsNoRoleOfAComponentToListTheKernelsRole() {
    String floor = FLOOR.replace(", \"roles:wall\", \"other:wall\"", "");
    Map<String, byte[]> files = files(floor);
    files.put(
        "site.ae",
        SITE.replace("  uses = [\"example.roles\"]\n", "").getBytes(StandardCharsets.UTF_8));

    // `core:base` is registered by the kernel, so a site that locks nothing lists it.
    assertEquals(List.of(), TestSites.check(files, Kinds.NONE));
  }
}
