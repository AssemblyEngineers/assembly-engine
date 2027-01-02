package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.language.TestSites;
import org.assemblyengine.engine.language.explain.Explainer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The fixing of a site's files against kinds that no component backs.
class SiteFixesTest {
  private static final Kinds KINDS =
      TestSites.declaredKinds(
          Map.of(
              "example.roads",
              Map.of(
                  "route",
                  Map.of(
                      "mode",
                      new Kinds.Declared(
                          Kinds.Type.CHOICE, false, List.of("surface", "tunnel"), List.of(), false),
                      "label",
                      Kinds.Declared.required(Kinds.Type.RESOURCE_ID))),
              "transport",
              Map.of(
                  "deck",
                  Map.of(
                      "mode",
                      new Kinds.Declared(
                          Kinds.Type.CHOICE,
                          false,
                          List.of("surface", "viaduct"),
                          List.of(),
                          false)))),
          Map.of());
  private static final String LIBRARY = ".ae/libraries/0123";
  private static final Kinds WITH_LIBRARY =
      new Kinds(KINDS.components(), KINDS.roles(), Map.of(LIBRARY, List.of("example.roads")));
  private static final String SITE =
      "site hall { language = 1 dimension = \"minecraft:overworld\" "
          + "bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"example.roads\"] }\n";

  private static String site(String uses) {
    return "site hall { language = 1 dimension = \"minecraft:overworld\" "
        + "bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = "
        + uses
        + " }\n";
  }

  private static Map<String, byte[]> files(String site, String design) {
    var files = new LinkedHashMap<String, byte[]>();
    files.put("site.ae", site.getBytes(StandardCharsets.UTF_8));
    files.put("a.ae", design.getBytes(StandardCharsets.UTF_8));
    return files;
  }

  private static Outcome<SiteFixes.Result> fix(Map<String, byte[]> files, Kinds kinds) {
    return SiteFixes.fix(files, kinds, bound -> SiteCheck.inspect(bound, kinds, _ -> false));
  }

  private static Outcome<SiteFixes.Result> fix(String design) {
    return fix(files(SITE, design), KINDS);
  }

  private static SiteFixes.Result done(Outcome<SiteFixes.Result> outcome) {
    assertInstanceOf(Outcome.Done.class, outcome);
    return ((Outcome.Done<SiteFixes.Result>) outcome).value();
  }

  private static String text(SiteFixes.Result result, String path) {
    return new String(result.files().get(path), StandardCharsets.UTF_8);
  }

  /// The titles of the fixes the editor offers for each finding of the files.
  private static List<String> offered(Map<String, byte[]> files, Kinds kinds) {
    var sources = new LinkedHashMap<String, EditorResult.Source>();
    files.forEach((path, bytes) -> sources.put(path, new EditorResult.Source(bytes)));
    var result =
        new EditorResult(
            List.of(),
            sources,
            List.of(),
            Optional.empty(),
            Optional.of(EditorProjection.metadata(kinds)),
            Optional.empty(),
            new EditorResult.Status(
                new EditorResult.Stored.Unselected(),
                new EditorResult.Stored.Unselected(),
                List.of()));
    var explainer = new Explainer(result);
    var titles = new ArrayList<String>();
    for (Finding finding : SiteCheck.inspect(files, kinds, _ -> false).findings()) {
      explainer.explain(finding).fixes().forEach(fix -> titles.add(fix.title()));
    }
    return titles;
  }

  @Test
  void aQuotedChoiceBecomesAWordAndAWordInAStringMemberIsQuoted() {
    var result = done(fix("route r { mode = \"tunnel\" label = stone }"));

    assertEquals(1 + 1, result.fixed());
    assertEquals("route r {\n  mode = tunnel\n  label = \"stone\"\n}\n", text(result, "a.ae"));
  }

  @Test
  void fixedFilesAreAFixedPoint() {
    var first = done(fix("route r { mode = \"tunnel\" }"));

    var again = done(fix(text(first, "a.ae")));

    assertEquals(0, again.fixed());
    assertArrayEquals(first.files().get("a.ae"), again.files().get("a.ae"));
  }

  @Test
  void aSyntaxFindingRefusesAndFixesNothing() {
    assertInstanceOf(Outcome.Refused.class, fix("route r { mode = \"tunnel\" "));
  }

  @Test
  void repairsOnlyOwnMembersBeforeMechanicalPasses(@TempDir Path root) throws IOException {
    var layout = world(root);
    var files = worldFiles(root, "pulse first { mode: \"steady\" }");
    String library = ".ae-world/libraries/0123";
    var kinds =
        new Kinds(
            Map.of(
                "fixture.parts",
                Map.of(
                    "pulse",
                    Map.of(
                        "mode",
                        new Kinds.Declared(
                            Kinds.Type.CHOICE, false, List.of("steady"), List.of(), false)))),
            Map.of(),
            Map.of(library, List.of("fixture.parts")));
    byte[] locked = "pulse other { mode: steady }".getBytes(StandardCharsets.UTF_8);
    files.put(library + "/lib.ae", locked.clone());

    assertInstanceOf(Outcome.Refused.class, fixWorld(layout, files, kinds));
    assertArrayEquals(locked, files.get(library + "/lib.ae"));
    files.put(
        library + "/lib.ae", "pulse other { mode = steady }".getBytes(StandardCharsets.UTF_8));
    var repaired = done(fixWorld(layout, files, kinds));
    assertEquals(2, repaired.fixed());
    assertTrue(text(repaired, "bay/a.ae").contains("mode = steady"));
    assertFalse(repaired.files().containsKey(library + "/lib.ae"));
  }

  @Test
  void refusesTwoFindingsClaimingTheSameColon(@TempDir Path root) throws IOException {
    var layout = world(root);
    var files = worldFiles(root, "pulse first { size: 1 }");
    var result =
        SiteFixes.fix(
            files,
            KINDS,
            bound -> {
              var inspection = SiteCheck.inspect(layout, bound, KINDS, _ -> false, List.of());
              var finding = inspection.findings().getFirst();
              return new SiteCheck.Inspection(
                  List.of(finding, finding),
                  Optional.empty(),
                  Optional.empty(),
                  List.of(),
                  Optional.empty());
            },
            layout);
    assertInstanceOf(Outcome.Refused.class, result);
  }

  @Test
  void refusesAColonThatWouldCreateANestedCall(@TempDir Path root) throws IOException {
    var layout = world(root);
    var files = worldFiles(root, "pulse first { note second: tone() }");
    assertInstanceOf(Outcome.Refused.class, fixWorld(layout, files, KINDS));
  }

  @Test
  void refusesAColonInALegacyDesign() {
    assertInstanceOf(Outcome.Refused.class, fix("pulse first { size: 1 }"));
  }

  private static Outcome<SiteFixes.Result> fixWorld(
      WorldLayout layout, Map<String, byte[]> files, Kinds kinds) {
    return SiteFixes.fix(
        files,
        kinds,
        bound -> SiteCheck.inspect(layout, bound, kinds, _ -> false, List.of()),
        layout);
  }

  private static WorldLayout world(Path root) throws IOException {
    Files.createDirectories(root.resolve("bay"));
    Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(
        root.resolve("world.ae"),
        "world hall { format = 2 language = 1 uses = [\"fixture.parts\"] }");
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [15,15,15] } }");
    Files.writeString(
        root.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    return WorldLayout.open(root);
  }

  private static Map<String, byte[]> worldFiles(Path root, String design) throws IOException {
    var files = new LinkedHashMap<String, byte[]>();
    files.put("world.ae", Files.readAllBytes(root.resolve("world.ae")));
    files.put("bay/assembly.ae", Files.readAllBytes(root.resolve("bay/assembly.ae")));
    files.put("bay/a.ae", design.getBytes(StandardCharsets.UTF_8));
    return files;
  }

  @Test
  void aFixTheCatalogDoesNotMarkMechanicalIsOfferedButNeverApplied() {
    String design = "route r { mod = tunnel label = \"minecraft:stone\" }";

    assertTrue(
        offered(files(SITE, design), KINDS).stream().anyMatch(title -> title.contains("mode")));
    var result = done(fix(design));

    assertEquals(0, result.fixed());
    assertTrue(text(result, "a.ae").contains("mod = tunnel"));
  }

  @Test
  void aFixAppliedInOnePassLetsTheNextPassFindWhatItHid() {
    // The word in `uses` makes the site use no component, so the deck's quoted choice is not
    // checked until the first pass has quoted the component id.
    var files = files(site("[transport]"), "deck d { mode = \"viaduct\" }");

    var result = done(fix(files, KINDS));

    assertEquals(1 + 1, result.fixed());
    assertTrue(text(result, "site.ae").contains("uses = [\"transport\"]"), text(result, "site.ae"));
    assertEquals("deck d {\n  mode = viaduct\n}\n", text(result, "a.ae"));
  }

  @Test
  void aLockedLibrarysFilesAreNeitherFixedNorReturned() {
    var files = files(SITE, "route r { mode = \"tunnel\" }");
    files.put(
        LIBRARY + "/lib.ae", "route l { mode = \"tunnel\" }\n".getBytes(StandardCharsets.UTF_8));

    var result = done(fix(files, WITH_LIBRARY));

    assertEquals(1, result.fixed());
    assertEquals(List.of("a.ae", "site.ae"), List.copyOf(result.files().keySet()));
  }

  @Test
  void aWordThatIsTheWholeValueOfUsesIsLeftAndOffersNoFix() {
    var files = files(site("example"), "route r { mode = tunnel }");

    var result = done(fix(files, KINDS));

    assertEquals(0, result.fixed());
    assertTrue(text(result, "site.ae").contains("uses = example"), text(result, "site.ae"));
    assertFalse(offered(files, KINDS).contains("Add quotes"), offered(files, KINDS).toString());
  }

  @Test
  void aWordThatIsTheWholeValueOfUsesStillHasItsFindingAfterTheRun() {
    var result = done(fix(files(site("example"), "route r { mode = tunnel }"), KINDS));

    var rerun = new LinkedHashMap<String, byte[]>();
    result.files().forEach(rerun::put);
    var findings = SiteCheck.inspect(rerun, KINDS, _ -> false).findings();

    assertTrue(
        findings.stream().anyMatch(finding -> finding.code() == Code.VALUE), findings.toString());
  }

  @Test
  void aWordInsideTheListOfUsesIsQuoted() {
    var files = files(site("[example]"), "route r { mode = tunnel }");

    assertTrue(offered(files, KINDS).contains("Add quotes"), offered(files, KINDS).toString());
  }
}
