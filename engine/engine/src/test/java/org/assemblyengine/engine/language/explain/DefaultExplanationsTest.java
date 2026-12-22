package org.assemblyengine.engine.language.explain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// What the editor says about members with a default element or file: the hover of the member's
/// name, the advice for a default the site does not have and for one that cannot be read.
class DefaultExplanationsTest {
  private static final String SITE = "site test { uses = [\"fixture.posts\"] }";
  private static final String FILE = "fixture.kit:kits/plain.aekit";
  private static final EditorResult.Status NOTHING_RAN =
      new EditorResult.Status(
          new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of());

  /// A kind whose two element members share a default, with a kit that has one and a number that
  /// has its own.
  private static EditorResult.Kind post() {
    var members = new LinkedHashMap<String, String>();
    members.put("left", "ELEMENT");
    members.put("right", "ELEMENT");
    members.put("kit", "DATA_FILE");
    members.put("height", "INTEGER");
    var presentation =
        new EditorResult.Presentation(
            Map.of(
                "left", stands("plain_style"),
                "right", stands("plain_style"),
                "kit", stands(FILE),
                "height",
                    new EditorResult.MemberPresentation(
                        new JsonObject(
                            Map.of(
                                "default", new org.assemblyengine.canonical.json.JsonInteger(3))),
                        Map.of())),
            List.of());
    return new EditorResult.Kind(
        "fixture.posts",
        "post",
        members,
        List.of(),
        List.of(new EditorResult.KindRead("left", EditorResult.ReadKind.FACET, "posts:shell")),
        Optional.empty(),
        Set.of("left", "right", "kit", "height"),
        Map.of(),
        Map.of(),
        Optional.empty(),
        Map.of(),
        presentation,
        Map.of());
  }

  private static EditorResult.MemberPresentation stands(String named) {
    return new EditorResult.MemberPresentation(
        new JsonObject(Map.of("default", new JsonString(named))), Map.of());
  }

  private static EditorResult result(String design) {
    return new EditorResult(
        List.of(),
        Map.of(
            "site.ae", new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
            "a.ae", new EditorResult.Source(design.getBytes(StandardCharsets.UTF_8))),
        List.of(),
        Optional.empty(),
        Optional.of(new EditorResult.Metadata(List.of(post()), Map.of(), List.of())),
        Optional.empty(),
        NOTHING_RAN);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      textBlock =
          """
          left   | post a { }                     | Default: `plain_style`.
          left   | post a { left = "other" }      | Default: `plain_style`.
          kit    | post a { kit = "kits/a.aekit" }| Default: `"fixture.kit:kits/plain.aekit"`.
          """)
  void theHoverOfAMemberNamesItsDefault(String member, String block, String says) {
    String design = block.contains(member + " =") ? block : "post a { " + member + " = }";

    var doc =
        new EditorQueries(result(design))
            .hover("a.ae", design.indexOf(member + " ="))
            .orElseThrow()
            .doc();

    assertTrue(doc.summary().endsWith(says), doc.summary());
  }

  @Test
  void theHoverOfANumberShowsNoDefault() {
    String design = "post a { height = 2 }";

    var doc =
        new EditorQueries(result(design))
            .hover("a.ae", design.indexOf("height"))
            .orElseThrow()
            .doc();

    assertTrue(!doc.summary().contains("Default"), doc.summary());
  }

  private static Explanation explain(String design, Code code, Cause cause, String named) {
    var at = new Place.Position("a.ae", 1, design.indexOf(" a ") + 2);
    return new Explainer(result(design)).explain(new Finding.Named(code, cause, at, named));
  }

  @Test
  void aDefaultElementIsExplainedByItsMembersAndTheComponentsLibrary() {
    var explanation =
        explain("post a { }", Code.MEMBER_DEFAULT, Cause.UNKNOWN_ELEMENT, "plain_style");

    assertEquals(
        "`post a` leaves out `left` and `right`, which stand for the element `plain_style`, and no"
            + " design file declares an element of that name.",
        explanation.summary());
    assertEquals(
        "Add the library `fixture.posts` under `libraries` in `ae.lock`, for `plain_style` to come"
            + " from it, or write `left` and `right` on the element.",
        explanation.steps().getFirst().text());
  }

  @Test
  void aMemberTheBlockWritesStandsForNothing() {
    var explanation =
        explain(
            "post a { left = \"other\" }",
            Code.MEMBER_DEFAULT,
            Cause.UNKNOWN_ELEMENT,
            "plain_style");

    assertTrue(
        explanation.summary().startsWith("`post a` leaves out `right`, which stands for"),
        explanation.summary());
  }

  @ParameterizedTest
  @CsvSource({
    "UNLOCKED_LIBRARY, `ae.lock` does not lock that library.",
    "MISSING, the locked library has no such file.",
    "UNREADABLE_KIT, 'that kit has findings, which are reported in the kit.'"
  })
  void aDefaultFileIsExplainedByItsLibrary(Cause cause, String why) {
    var explanation = explain("post a { }", Code.MEMBER_DEFAULT, cause, FILE);

    assertEquals(
        "`post a` leaves out `kit`, which stands for the file `\""
            + FILE
            + "\"` of the library `fixture.kit`, and "
            + why,
        explanation.summary());
    assertTrue(explanation.steps().getFirst().text().contains("`fixture.kit`"));
  }

  @Test
  void aReadOfADefaultThatCannotBeReadSaysTheMemberIsLeftOut() {
    var explanation =
        explain("post a { }\ncells plain_style { }\n", Code.LOWERING, Cause.UNKNOWN_READ, "a");

    assertTrue(
        explanation.summary().contains("The block leaves `left` out, so it names its default."),
        explanation.summary());
  }
}
