package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.build.fixtures.AssetsBuildLine.Accepted;
import org.assemblyengine.build.fixtures.AssetsBuildLine.Build;
import org.assemblyengine.build.fixtures.AssetsBuildLine.Usage;
import org.assemblyengine.build.fixtures.AssetsBuildModel.Content;
import org.assemblyengine.build.fixtures.AssetsBuildModel.Item;
import org.assemblyengine.build.fixtures.AssetsBuildModel.Literal;
import org.assemblyengine.build.fixtures.AssetsBuildModel.Tree;
import org.assemblyengine.build.reference.ReferenceJson;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class AssetsBuildOrderingTest {
  private static final String ASSET = "assets/example/models/block/stone.json";
  private static final String VERSION = "{\"id\":\"test\"}";
  private static final String OUTPUT = "out.zip";

  @Test
  void usageStopsAtTheFirstFaultAndPreservesPackOrderOnAcceptedLines() {
    assertEquals(
        new Usage("unexpected_argument", Set.of("usage-second-without-value")),
        AssetsBuildLine.read(List.of("assets", "build", "--out", "first.zip", "--out"))
            .orElseThrow());
    assertEquals(
        new Usage(
            "invalid_value", Set.of("usage-game-bad-character", "usage-invalid-before-unknown")),
        AssetsBuildLine.read(List.of("assets", "build", "--game", "bad/game", "--unknown"))
            .orElseThrow());
    assertEquals(
        new Usage("unknown_option", Set.of("usage-unknown-option", "usage-unknown-before-invalid")),
        AssetsBuildLine.read(List.of("assets", "build", "--unknown", "--game", "bad/game"))
            .orElseThrow());

    Accepted accepted =
        assertInstanceOf(
            Accepted.class,
            AssetsBuildLine.read(
                    List.of(
                        "--json",
                        "assets",
                        "build",
                        "--pack",
                        "-z.zip",
                        "--out",
                        OUTPUT,
                        "--mods",
                        "mods",
                        "--client",
                        "client.jar",
                        "--pack",
                        "A.zip",
                        "--game",
                        "test"))
                .orElseThrow());
    assertTrue(accepted.json());
    assertEquals(
        new Build(
            "test", "client.jar", OUTPUT, Optional.of("mods"), List.of("-z.zip", "A.zip"), true),
        accepted.build());
    assertEquals(
        Set.of(
            "options-in-another-order",
            "pack-option-before-mods-option",
            "pack-repeated",
            "value-starts-with-dash"),
        accepted.facts());
  }

  @Test
  void nestedSourcesFinishBeforeTheirSiblingsAndProgressCountsOnlyTopLevelInputs() {
    String firstNested = "META-INF/jars/first.jar";
    String grandchild = "META-INF/jars/child.jar";
    String sibling = "META-INF/jars/sibling.jar";
    Tree inputs =
        tree(
            Map.of(
                "client.jar/version.json",
                VERSION,
                "client.jar/" + ASSET,
                "overwritten",
                "mods/a.jar/" + ASSET,
                "mod",
                "mods/B.jar/" + firstNested + "/" + grandchild + "/" + ASSET,
                "leaf",
                "mods/B.jar/" + sibling + "/" + ASSET,
                "sib",
                "z.zip/" + ASSET,
                "pack",
                "A.zip/" + ASSET,
                "last"),
            Set.of());
    var result =
        new AssetsBuildModel(4, 4, 32, "{name}: {cause}")
            .run(build("client.jar", OUTPUT, "z.zip", "A.zip"), true, inputs, false);
    assertEquals(0, result.exit());
    var archive = result.archive().orElseThrow();
    assertEquals(
        List.of(AssetsBuildModel.MANIFEST, ASSET), List.copyOf(archive.entries().keySet()));
    assertEquals(literal("last"), archive.entries().get(ASSET));
    Literal manifest =
        assertInstanceOf(Literal.class, archive.entries().get(AssetsBuildModel.MANIFEST));
    var names = new ArrayList<String>();
    var supplied = new ArrayList<Integer>();
    for (var source : new ObjectMapper().readTree(manifest.bytes()).path("sources")) {
      names.add(source.path("name").asString());
      supplied.add(source.path("supplied").asInt());
    }
    assertEquals(
        List.of(
            "client.jar",
            "B.jar",
            "B.jar!/" + firstNested,
            "B.jar!/" + firstNested + "!/" + grandchild,
            "B.jar!/" + sibling,
            "a.jar",
            "z.zip",
            "A.zip"),
        names);
    assertEquals(List.of(0, 0, 0, 0, 0, 0, 0, 1), supplied);
    assertEquals(
        List.of(progress(1, 5), progress(2, 5), progress(3, 5), progress(4, 5), progress(5, 5)),
        result.stdout().lines().filter(line -> line.contains("\"event\":\"progress\"")).toList());
    assertTrue(
        result
            .facts()
            .containsAll(
                Set.of(
                    "total-at-bound",
                    "replaced-entry-past-bound",
                    "replaced-entries-not-counted",
                    "nested-jar-with-jars-of-its-own-before-a-sibling")));
  }

  @Test
  void nestedDepthWinsOverSizeAndEarlierSourceFindingsStayFirst() {
    String nestedEntry = "META-INF/jars/child.jar";
    String deepest = "mods/root.jar" + ("/" + nestedEntry).repeat(8);
    String sibling = "META-INF/jars/sibling.jar";
    Tree inputs =
        tree(
            Map.of(
                "client.jar/" + ASSET,
                "one",
                "client.jar/" + ASSET + "#2",
                "two",
                deepest,
                "too large",
                "mods/root.jar/" + sibling,
                "bad"),
            Set.of());
    var result =
        new AssetsBuildModel(4, 4, 4, "{name}: {cause}")
            .run(build("client.jar", OUTPUT, "absent.zip"), true, inputs, false);
    assertEquals(
        List.of(
            new Item("duplicate_entry", "client.jar"),
            new Item("nested_too_deep", "mods/root.jar" + ("!/" + nestedEntry).repeat(8)),
            new Item("not_a_zip", "mods/root.jar!/" + sibling),
            new Item("missing", "absent.zip")),
        result.findings());
    assertTrue(
        result
            .facts()
            .containsAll(
                Set.of("duplicate-before-no-version", "nested-too-deep-though-too-large")));
  }

  @Test
  void outputIdentityPrecedesIoAndAnIoFailureStopsProgressAndSuppressesFindings() {
    Tree inputs = tree(Map.of("mods/a.jar", "bad"), Set.of("locked.zip"));
    var model = new AssetsBuildModel(4, 4, 4, "{name}: {cause}");
    var collision = model.run(build("absent.jar", "mods/A.JAR", "locked.zip"), true, inputs, true);
    assertEquals(List.of(new Item("output_is_input", "mods/A.JAR")), collision.findings());
    assertTrue(
        collision
            .facts()
            .containsAll(
                Set.of(
                    "output-is-input-before-an-unreadable-source",
                    "out-names-a-mod-by-another-case")));

    var failure =
        model.run(build("absent.jar", OUTPUT, "locked.zip", "later.zip"), true, inputs, false);
    assertEquals(4, failure.exit());
    assertEquals("locked.zip", failure.faultPath());
    assertTrue(failure.findings().isEmpty());
    assertEquals(
        List.of(
            "{\"command\":\"assets"
                + " build\",\"event\":\"started\",\"game\":\"test\",\"out\":\"out.zip\"}",
            progress(1, 4),
            progress(2, 4)),
        failure.stdout().lines().toList());
  }

  private static Build build(String client, String out, String... packs) {
    return new Build("test", client, out, Optional.of("mods"), List.of(packs), false);
  }

  private static String progress(int done, int total) {
    return "{\"done\":" + done + ",\"event\":\"progress\",\"total\":" + total + "}";
  }

  private static Tree tree(Map<String, String> files, Set<String> unreadable) {
    var contents = new TreeMap<String, Content>(ReferenceJson::compareCodePoints);
    files.forEach((path, text) -> contents.put(path, literal(text)));
    return new Tree(contents, new TreeMap<>(ReferenceJson::compareCodePoints), unreadable);
  }

  private static Literal literal(String text) {
    return new Literal(text.getBytes(StandardCharsets.UTF_8));
  }
}
