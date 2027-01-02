package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.assemblyengine.build.findings.Finding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Mutates golden transcripts to prove the independent checker rejects incorrect expected behavior.
class LspFixturesTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path REPOSITORY =
      Path.of(System.getProperty("assembly.engineDir")).getParent();
  @TempDir Path temp;

  @Test
  void plannerProjectionRequiresVisiblePlacesAndPreservesOpaqueText() throws IOException {
    var findings =
        JSON.readTree(
            """
            [{"code":"AE3003","name":"bay.unit","path":"bay/item.ae",
              "message":"bay.unit cannot be lowered: refused: bay.unit is reserved"},
             {"code":"AE4360","name":"bay.unit","message":"bay.unit is reserved"}]
            """);
    var projected = LspPlanning.originalFindings(findings);
    assertEquals("item.ae", projected.get(0).path("path").asString());
    assertEquals("unit", projected.get(0).path("name").asString());
    assertEquals(
        "unit cannot be lowered: refused: bay.unit is reserved",
        projected.get(0).path("message").asString());
    assertEquals("bay.unit", projected.get(1).path("name").asString());
    assertEquals("bay.unit is reserved", projected.get(1).path("message").asString());
    for (String invalid :
        List.of("item.ae", "other/item.ae", ".ae/components/input.jar", "bay/../item.ae")) {
      assertThrows(IOException.class, () -> FixtureWorld.originalPlace(invalid));
    }
    for (String invalid : List.of("unit", "other.unit", "bay.", "bay.bay.unit")) {
      assertThrows(IOException.class, () -> FixtureWorld.localElement(invalid));
    }
  }

  @Test
  void lifetimeTracesRejectReusedLoadsAndPrematureRelease() throws IOException {
    Path root = FixtureRoots.resolve(REPOSITORY, "engine/conformance/fixtures/lsp-lifetime");
    Set<String> ids = LspFixtures.requirementIds(REPOSITORY);
    assertEquals(List.of(), LspLifetimeFixtures.check(root, ids, new HashSet<>()));
    Path copies = temp.resolve("lifetime");
    Files.createDirectories(copies);
    String repeated = Files.readString(root.resolve("repeated.json"));
    Files.writeString(
        copies.resolve("case.json"), repeated.replace("\"load\":\"l2\"", "\"load\":\"l1\""));
    assertReported(
        LspLifetimeFixtures.check(copies, ids, new HashSet<>()),
        "fresh compile and load identities");

    Files.writeString(
        copies.resolve("case.json"), repeated.replace("\"lowerings\":1", "\"lowerings\":1.5"));
    assertReported(LspLifetimeFixtures.check(copies, ids, new HashSet<>()), "fresh static state");
    Files.writeString(
        copies.resolve("case.json"),
        repeated.replace("\"lowerings\":1", "\"lowerings\":4294967297"));
    assertReported(LspLifetimeFixtures.check(copies, ids, new HashSet<>()), "fresh static state");

    String retirement = Files.readString(root.resolve("retirement.json"));
    Files.writeString(
        copies.resolve("case.json"),
        retirement.replace("\"required\":[\"g1\",\"g2\"]", "\"required\":[\"g2\"]"));
    assertReported(LspLifetimeFixtures.check(copies, ids, new HashSet<>()), "required generations");

    Files.writeString(
        copies.resolve("case.json"),
        repeated.replace(
            "\"editorBlock\":\"minecraft:stone\"", "\"editorBlock\":\"minecraft:dirt\""));
    assertReported(LspLifetimeFixtures.check(copies, ids, new HashSet<>()), "fresh static state");
    String changes = Files.readString(root.resolve("changes.json"));
    Files.writeString(
        copies.resolve("case.json"),
        changes.replace("AE8006:fingerprint_mismatch", "AE8006:missing"));
    assertReported(LspLifetimeFixtures.check(copies, ids, new HashSet<>()), "capture outcome");
  }

  @Test
  void aMachineFailureEndsTheServerWithStatusThreeAndNothingAfterIt() throws IOException {
    Path root = FixtureRoots.resolve(REPOSITORY, "engine/conformance/fixtures/lsp-lifetime");
    Set<String> ids = LspFixtures.requirementIds(REPOSITORY);
    String failure = Files.readString(root.resolve("machine-failure.json"));

    Files.writeString(temp.resolve("case.json"), failure.replace("\"status\":3", "\"status\":4"));
    assertReported(LspLifetimeFixtures.check(temp, ids, new HashSet<>()), "with status 3");
    Files.writeString(
        temp.resolve("case.json"),
        failure.replace("]}]}", "]},{\"op\":\"unrelated-watch\",\"required\":[]}]}"));
    assertReported(LspLifetimeFixtures.check(temp, ids, new HashSet<>()), "after the server ended");
  }

  @Test
  void emptyLifetimeFixturesFail() throws IOException {
    assertReported(LspLifetimeFixtures.check(temp, Set.of(), new HashSet<>()), "has no fixtures");
  }

  @Test
  void anEmptyFixtureDirectoryFails() throws IOException {
    var files = new FixtureFiles(REPOSITORY, temp);
    files.copy("contracts", "contracts");
    Files.createDirectories(temp.resolve(LspFixtures.FIXTURES));
    assertReported(LspFixtures.check(temp, _ -> clean()), "has no fixtures");
  }

  @Test
  void requirementInventoryRejectsEmptyMalformedAndDuplicateEntries() throws IOException {
    Path inventory = temp.resolve(LspFixtures.REQUIREMENTS);
    Files.createDirectories(inventory.getParent());
    for (String invalid : List.of("", "R-LSP-01\n", "R-LSP-1\nR-LSP-1\n")) {
      Files.writeString(inventory, invalid);
      assertThrows(IOException.class, () -> LspFixtures.requirementIds(temp));
    }
    Files.writeString(inventory, "R-LSP-1\nR-LSP-3\n");
    assertEquals(Set.of("R-LSP-1", "R-LSP-3"), LspFixtures.requirementIds(temp));
  }

  @Test
  void completionTracksMembersOnlyInTheCurrentBlock() throws IOException {
    Files.writeString(
        temp.resolve("edit.ae"), "cells first { block = \"minecraft:stone\" }\ncells second { bl");
    var language = LspFixtures.language(REPOSITORY);
    var editor =
        new LspEditorFixtures(new LspEditorFixtures.Inputs(REPOSITORY, temp, language, true));
    JsonNode request =
        JSON.readTree(
            """
            {"method":"textDocument/completion","params":{"position":{"line":1,"character":17},"textDocument":{"uri":"file:///site/edit.ae"}}}
            """);
    JsonNode expected =
        JSON.readTree(
            """
            {"isIncomplete":false,"items":[{"label":"block","kind":10,"detail":"RESOURCE_ID"}]}
            """);
    assertEquals(expected, editor.answer(request));
  }

  @Test
  void invalidPositionsRequireAnError() throws IOException {
    Path fixture = copy("editor-navigation");
    assertEquals(List.of(), LspFixtures.checkCase(REPOSITORY, fixture, _ -> clean()));
    mutate(
        fixture,
        "11",
        node -> {
          ((ObjectNode) node).remove("error");
          ((ObjectNode) node).putNull("result");
        });
    assertReported(LspFixtures.checkCase(REPOSITORY, fixture, _ -> clean()), "request error");

    fixture = copy("utf16");
    LspFixtures.Planner planner =
        _ ->
            planned(
                """
                [{"code":"AE1001","cause":"unexpected_character","message":"The file cannot be read as the .ae language: unexpected_character.","path":"emoji.ae","line":1,"column":23}]
                """);
    assertEquals(List.of(), LspFixtures.checkCase(REPOSITORY, fixture, planner));
    mutate(
        fixture,
        "2",
        node -> {
          ((ObjectNode) node).remove("error");
          ((ObjectNode) node).putNull("result");
        });
    assertReported(LspFixtures.checkCase(REPOSITORY, fixture, planner), "request error");
  }

  @Test
  void aKitFormatsOnlyWhenItIsADataFileOfTheSite() throws IOException {
    Path fixture = copy("format-kit");
    assertEquals(List.of(), LspFixtures.checkCase(REPOSITORY, fixture, _ -> clean()));
    String transcript = Files.readString(fixture.resolve("client.jsonl"));

    for (String other : List.of("drafts/x.aekit", "data/solved/x.aekit", "data/stores/x.aekit")) {
      Files.writeString(
          fixture.resolve("client.jsonl"), transcript.replace("data/kits/wall.aekit", other));
      assertReported(LspFixtures.checkCase(REPOSITORY, fixture, _ -> clean()), "request error");
    }
  }

  @Test
  void aLockedLibrarysKitHasNoEdit() throws IOException {
    Path fixture = copy("format-kit");
    String digest = "a".repeat(64);
    Files.writeString(
        fixture.resolve("site/ae.lock"),
        "{\"components\": {}, \"libraries\": {\"fixture.halls\": \"sha256:" + digest + "\"}}");
    // The server's side moves too, since it publishes what an open kit has wrong with it.
    for (String side : List.of("client.jsonl", "server.jsonl")) {
      String transcript = Files.readString(fixture.resolve(side));
      Files.writeString(
          fixture.resolve(side),
          transcript.replace(
              "data/kits/wall.aekit", ".ae/libraries/" + digest + "/data/wall.aekit"));
    }
    assertReported(
        LspFixtures.checkCase(REPOSITORY, fixture, _ -> clean()), "library's kit has no edit");

    mutate(fixture, "2", node -> ((ObjectNode) node).putArray("result"));
    assertEquals(List.of(), LspFixtures.checkCase(REPOSITORY, fixture, _ -> clean()));
  }

  @Test
  void confidenceRequiresAnOptInAndAgreesWithThePublishedFix() throws IOException {
    Path fixture = copy("input-free");
    LspFixtures.Planner planner =
        root ->
            Files.readString(root.resolve("floor.ae")).contains("block:")
                ? planned(
                    """
                    [{"code":"AE1001","cause":"unexpected_character",
                      "message":"The file cannot be read as the .ae language: unexpected_character.",
                      "path":"floor.ae","line":6,"column":8}]
                    """)
                : clean();
    assertEquals(List.of(), LspFixtures.checkCase(REPOSITORY, fixture, planner));
    mutate(fixture, "textDocument/publishDiagnostics", LspFixturesTest::addConfidence);
    assertReported(
        LspFixtures.checkCase(REPOSITORY, fixture, planner), "unexpected fix confidence");

    Path client = fixture.resolve("client.jsonl");
    Files.writeString(
        client,
        Files.readString(client)
            .replace("\"status\":true", "\"fixConfidence\":true,\"status\":true"));
    restore(fixture, "input-free");
    assertReported(LspFixtures.checkCase(REPOSITORY, fixture, planner), "no valid confidence");
    mutate(fixture, "textDocument/publishDiagnostics", LspFixturesTest::addConfidence);
    mutate(
        fixture,
        "7",
        message -> {
          JsonNode action = message.path("result").path(0);
          addConfidence(action);
          ((ObjectNode) action.path("data")).put("sure", "certain");
        });
    assertEquals(List.of(), LspFixtures.checkCase(REPOSITORY, fixture, planner));
    mutate(
        fixture,
        "7",
        message ->
            ((ObjectNode) message.path("result").path(0).path("data")).put("sure", "likely"));
    assertReported(LspFixtures.checkCase(REPOSITORY, fixture, planner), "diagnostic fix");
  }

  private static void addConfidence(JsonNode message) {
    JsonNode params = message.has("params") ? message.path("params") : message;
    for (JsonNode diagnostic : params.path("diagnostics")) {
      for (JsonNode fix : diagnostic.path("data").path("fixes")) {
        ((ObjectNode) fix).put("sure", "certain");
      }
    }
  }

  @Test
  void realTokenExamplePassesAndChangedCodeMessageOrMemberFails() throws IOException {
    Path fixture = copy("token-range");
    LspFixtures.Planner planner =
        _ ->
            planned(
                """
                [{"code":"AE2003","cause":"unknown","message":"The member mystery is unknown.","name":"mystery","path":"floor.ae","line":4,"column":3}]
                """);
    assertEquals(List.of(), LspFixtures.checkCase(REPOSITORY, fixture, planner));

    mutate(
        fixture,
        "textDocument/publishDiagnostics",
        node ->
            ((ObjectNode) node.path("params").path("diagnostics").get(0).path("data"))
                .put("primaryLabel", "Wrong label"));
    assertReported(LspFixtures.checkCase(REPOSITORY, fixture, planner), "primary label");
    restore(fixture, "token-range");
    mutate(
        fixture,
        "textDocument/publishDiagnostics",
        node ->
            ((ObjectNode) node.path("params").path("diagnostics").get(0).path("data"))
                .remove("primaryLabel"));
    assertReported(LspFixtures.checkCase(REPOSITORY, fixture, planner), "primary label");
    restore(fixture, "token-range");
    mutate(
        fixture,
        "textDocument/publishDiagnostics",
        node -> ((ObjectNode) node.path("params").path("diagnostics").get(0)).put("code", "wrong"));
    assertReported(LspFixtures.checkCase(REPOSITORY, fixture, planner), "same-byte ae plan");
    restore(fixture, "token-range");
    mutate(
        fixture,
        "textDocument/publishDiagnostics",
        node -> {
          var details =
              (tools.jackson.databind.node.ArrayNode)
                  node.path("params").path("diagnostics").get(0).path("data").path("details");
          details.set(details.size() - 1, JSON.getNodeFactory().stringNode("Raw catalog text"));
        });
    assertReported(LspFixtures.checkCase(REPOSITORY, fixture, planner), "catalog background");
    restore(fixture, "token-range");
    mutate(
        fixture,
        "textDocument/publishDiagnostics",
        node ->
            ((ObjectNode) node.path("params").path("diagnostics").get(0).path("data"))
                .put("catalogMessage", "wrong"));
    assertReported(LspFixtures.checkCase(REPOSITORY, fixture, planner), "same-byte ae plan");
    restore(fixture, "token-range");
    mutate(
        fixture,
        "textDocument/publishDiagnostics",
        node ->
            ((ObjectNode) node.path("params").path("diagnostics").get(0)).put("message", "wrong"));
    assertReported(
        LspFixtures.checkCase(REPOSITORY, fixture, planner), "does not end with its first step");
    restore(fixture, "token-range");
    mutate(
        fixture,
        "textDocument/publishDiagnostics",
        node ->
            ((ObjectNode) node.path("params").path("diagnostics").get(0).path("data"))
                .put("category", "wrong"));
    assertReported(LspFixtures.checkCase(REPOSITORY, fixture, planner), "no valid category");
    restore(fixture, "token-range");
    mutate(
        fixture,
        "textDocument/publishDiagnostics",
        node ->
            ((ObjectNode) node.path("params").path("diagnostics").get(0).path("data"))
                .putNull("member"));
    assertReported(LspFixtures.checkCase(REPOSITORY, fixture, planner), "same-byte ae plan");
  }

  @Test
  void utf16RangesCountTheSupplementaryCharacterTwice() throws IOException {
    Path fixture = copy("utf16");
    LspFixtures.Planner planner =
        _ ->
            planned(
                """
                [{"code":"AE1001","cause":"unexpected_character","message":"The file cannot be read as the .ae language: unexpected_character.","path":"emoji.ae","line":1,"column":23}]
                """);
    assertEquals(List.of(), LspFixtures.checkCase(REPOSITORY, fixture, planner));

    mutate(
        fixture,
        "textDocument/publishDiagnostics",
        node ->
            ((ObjectNode)
                    node.path("params").path("diagnostics").get(0).path("range").path("start"))
                .put("character", 22));
    assertReported(LspFixtures.checkCase(REPOSITORY, fixture, planner), "same-byte ae plan");
  }

  @Test
  void diagnosticOrderIsNotRecoveredFromTheExpectedTranscript() throws IOException {
    Path fixture = copy("unsaved-overlay");
    LspFixtures.Planner planner =
        site -> {
          if (!Files.readString(site.resolve("floor.ae"), StandardCharsets.UTF_8)
              .contains("mystery")) {
            return clean();
          }
          return planned(
              """
              [{"code":"AE2003","cause":"missing","message":"The member block is missing.","name":"block","path":"floor.ae","line":1,"column":1},
               {"code":"AE2003","cause":"missing","message":"The member box is missing.","name":"box","path":"floor.ae","line":1,"column":1},
               {"code":"AE2003","cause":"unknown","message":"The member mystery is unknown.","name":"mystery","path":"floor.ae","line":1,"column":15}]
              """);
        };
    assertEquals(List.of(), LspFixtures.checkCase(REPOSITORY, fixture, planner));

    mutate(
        fixture,
        "textDocument/publishDiagnostics",
        node -> {
          var ordered = new ArrayList<JsonNode>();
          node.path("params").path("diagnostics").forEach(ordered::add);
          Collections.reverse(ordered);
          ((ObjectNode) node.path("params")).set("diagnostics", JSON.valueToTree(ordered));
        });
    assertReported(LspFixtures.checkCase(REPOSITORY, fixture, planner), "same-byte ae plan");
  }

  @Test
  void schemasAndRelationshipsRejectWrongCellRolesBlocksVersionsAndSplits() throws IOException {
    Path fixture = copy("element-cells");
    LspFixtures.Planner planner = _ -> isolatedCells();
    assertEquals(List.of(), LspFixtures.checkCase(REPOSITORY, fixture, planner));

    mutate(
        fixture,
        "3",
        node -> ((ObjectNode) node.path("result").path("runs").get(0)).put("length", 0));
    assertReported(LspFixtures.checkCase(REPOSITORY, fixture, planner), "cells schema");
    restore(fixture, "element-cells");

    mutate(
        fixture,
        "3",
        node ->
            ((ObjectNode) node.path("result").path("runs").get(0)).put("block", "minecraft:stone"));
    assertReported(LspFixtures.checkCase(REPOSITORY, fixture, planner), "roles and blocks differ");
    restore(fixture, "element-cells");

    mutate(
        fixture,
        "4",
        node ->
            ((ObjectNode) node.path("result").path("runs").get(0)).put("block", "minecraft:air"));
    assertReported(LspFixtures.checkCase(REPOSITORY, fixture, planner), "cells schema");
    restore(fixture, "element-cells");

    mutate(
        fixture,
        "3",
        node -> ((ObjectNode) node.path("result").path("versions")).put("alpha.ae", 7));
    assertReported(LspFixtures.checkCase(REPOSITORY, fixture, planner), "cell versions");
    restore(fixture, "element-cells");

    mutate(
        fixture,
        "3",
        node ->
            ((ObjectNode) node.path("result").path("runs").get(2))
                .put("block", "minecraft:grass_block"));
    assertReported(LspFixtures.checkCase(REPOSITORY, fixture, planner), "not maximal");
  }

  @Test
  void excludedKernelRolesEmitNoCellsWhileExtensionClearsRemain() throws IOException {
    Path fixture = copy("owned-kernel-role");
    JsonNode expected =
        JSON.readTree(
            """
            {"findings":[],"lowered":{"_bound":true,
              "floor":{"lowered":true,"cells":[]},
              "remove":{"lowered":true,"cells":[]},
              "alpha":{"lowered":true,"cells":[{"at":[0,-1,2],"role":"clear","block":"minecraft:air"},{"at":[1,-1,2],"role":"write","block":"minecraft:grass_block"},{"at":[6,-1,2],"role":"clear","block":"minecraft:air"}]}}}
            """);
    assertEquals(List.of(), LspFixtures.checkCase(REPOSITORY, fixture, _ -> expected));

    JsonNode oldUnfilteredOracle =
        JSON.readTree(
            """
            {"findings":[],"lowered":{"_bound":true,
              "floor":{"lowered":true,"cells":[{"at":[0,-1,2],"role":"write","block":"minecraft:stone"}]},
              "remove":{"lowered":true,"cells":[{"at":[1,-1,3],"role":"clear","block":"minecraft:air"}]},
              "alpha":{"lowered":true,"cells":[{"at":[0,-1,2],"role":"clear","block":"minecraft:air"},{"at":[1,-1,2],"role":"write","block":"minecraft:grass_block"},{"at":[6,-1,2],"role":"clear","block":"minecraft:air"}]}}}
            """);
    assertReported(
        LspFixtures.checkCase(REPOSITORY, fixture, _ -> oldUnfilteredOracle),
        "lowered cells require a box");

    JsonNode airExemption =
        JSON.readTree(
            """
            {"findings":[],"lowered":{"_bound":true,
              "floor":{"lowered":true,"cells":[]},
              "remove":{"lowered":true,"cells":[{"at":[1,-1,3],"role":"clear","block":"minecraft:air"}]},
              "alpha":{"lowered":true,"cells":[{"at":[0,-1,2],"role":"clear","block":"minecraft:air"},{"at":[1,-1,2],"role":"write","block":"minecraft:grass_block"},{"at":[6,-1,2],"role":"clear","block":"minecraft:air"}]}}}
            """);
    assertReported(
        LspFixtures.checkCase(REPOSITORY, fixture, _ -> airExemption),
        "lowered cells require a box");

    JsonNode droppedExtensionClear =
        JSON.readTree(
            """
            {"findings":[],"lowered":{"_bound":true,
              "floor":{"lowered":true,"cells":[]},"remove":{"lowered":true,"cells":[]},
              "alpha":{"lowered":true,"cells":[{"at":[1,-1,2],"role":"write","block":"minecraft:grass_block"}]}}}
            """);
    assertReported(
        LspFixtures.checkCase(REPOSITORY, fixture, _ -> droppedExtensionClear),
        "roles and blocks differ");
  }

  @Test
  void snapshotDigestIsComputedFromBytes() throws IOException {
    Path fixture = copy("element-cells");
    mutate(
        fixture, "2", node -> ((ObjectNode) node.path("result")).put("snapshot", "f".repeat(64)));
    assertReported(
        LspFixtures.checkCase(REPOSITORY, fixture, _ -> isolatedCells()), "snapshot digest");
  }

  @Test
  void elementSetAndComponentsAreDerivedFromSources() throws IOException {
    Path fixture = copy("element-cells");
    mutate(
        fixture,
        "2",
        node ->
            ((ObjectNode) node.path("result").path("elements").get(0)).put("component", "wrong"));
    assertReported(
        LspFixtures.checkCase(REPOSITORY, fixture, _ -> isolatedCells()), "bound element metadata");
    restore(fixture, "element-cells");
    mutate(
        fixture,
        "2",
        node ->
            ((tools.jackson.databind.node.ArrayNode) node.path("result").path("elements"))
                .remove(1));
    assertReported(
        LspFixtures.checkCase(REPOSITORY, fixture, _ -> isolatedCells()), "bound element metadata");
  }

  @Test
  void truncatedBoundsAndCellsAndWrongLoweringStatusFail() throws IOException {
    Path fixture = copy("element-cells");
    mutate(
        fixture,
        "2",
        node ->
            ((tools.jackson.databind.node.ArrayNode)
                    node.path("result").path("elements").get(0).path("box").path("max"))
                .set(0, JSON.getNodeFactory().numberNode(5)));
    mutate(
        fixture,
        "3",
        node -> {
          var runs = (tools.jackson.databind.node.ArrayNode) node.path("result").path("runs");
          runs.remove(6);
          runs.remove(5);
        });
    assertReported(
        LspFixtures.checkCase(REPOSITORY, fixture, _ -> isolatedCells()), "lowered cell maximum");
    assertReported(
        LspFixtures.checkCase(REPOSITORY, fixture, _ -> isolatedCells()),
        "roles and blocks differ");
    restore(fixture, "element-cells");
    mutate(
        fixture,
        "2",
        node -> {
          ObjectNode element = (ObjectNode) node.path("result").path("elements").get(0);
          element.put("lowered", false);
          element.remove("box");
        });
    assertReported(
        LspFixtures.checkCase(REPOSITORY, fixture, _ -> isolatedCells()),
        "element lowering status");
  }

  @Test
  void unchangedCellsCannotDisappear() throws IOException {
    Path fixture = copy("unchanged-cells");
    JsonNode oracle =
        JSON.readTree(
            """
            {"findings":[
              {"cause":"nothing_written","code":"AE5007","column":7,"line":1,"message":"unchanged_stone wrote nothing: nothing_written.","name":"unchanged_stone","path":"noop.ae"},
              {"cause":"nothing_written","code":"AE5007","column":7,"line":5,"message":"unchanged_clear wrote nothing: nothing_written.","name":"unchanged_clear","path":"noop.ae"}],
             "lowered":{"_bound":true,
               "unchanged_stone":{"lowered":true,"cells":[{"at":[0,-1,1],"role":"write","block":"minecraft:stone"}]},
               "unchanged_clear":{"lowered":true,"cells":[{"at":[1,0,1],"role":"clear","block":"minecraft:air"}]}}}
            """);
    assertEquals(List.of(), LspFixtures.checkCase(REPOSITORY, fixture, _ -> oracle));
    for (String id : List.of("3", "4")) {
      mutate(
          fixture,
          id,
          node ->
              ((tools.jackson.databind.node.ArrayNode) node.path("result").path("runs")).remove(0));
      assertReported(
          LspFixtures.checkCase(REPOSITORY, fixture, _ -> oracle), "roles and blocks differ");
      restore(fixture, "unchanged-cells");
    }
  }

  @Test
  void mixedAdoptionAndOverlappingCellsAreCheckedPerElement() throws IOException {
    Path fixture = copy("mixed-overlap");
    JsonNode oracle =
        JSON.readTree(
            """
            {"findings":[
              {"cause":"structure","code":"AE3004","column":7,"line":1,"message":"The element first and another element set one cell, and they conflict: structure.","name":"first","path":"mixed.ae"},
              {"cause":"structure","code":"AE3004","column":7,"line":1,"message":"The element second and another element set one cell, and they conflict: structure.","name":"second","path":"second.ae"}],
             "lowered":{"_bound":true,
               "first":{"lowered":true,"cells":[{"at":[0,-1,1],"role":"adopt"},{"at":[0,0,1],"role":"write","block":"minecraft:stone"}]},
               "second":{"lowered":true,"cells":[{"at":[0,0,1],"role":"write","block":"minecraft:stone"}]}}}
            """);
    assertEquals(List.of(), LspFixtures.checkCase(REPOSITORY, fixture, _ -> oracle));
    mutate(
        fixture,
        "3",
        node ->
            ((ObjectNode) node.path("result").path("runs").get(0))
                .put("role", "write")
                .put("block", "minecraft:stone"));
    assertReported(
        LspFixtures.checkCase(REPOSITORY, fixture, _ -> oracle), "roles and blocks differ");
    restore(fixture, "mixed-overlap");
    mutate(
        fixture,
        "4",
        node ->
            ((tools.jackson.databind.node.ArrayNode) node.path("result").path("runs")).remove(0));
    assertReported(
        LspFixtures.checkCase(REPOSITORY, fixture, _ -> oracle), "roles and blocks differ");
  }

  @Test
  void snapshotDependentColumnsAndRemovalRetainTheirLoweredCells() throws IOException {
    Path fixture = copy("snapshot-lowering");
    JsonNode oracle =
        JSON.readTree(
            """
            {"findings":[
              {"cause":"built_in_air","cells":[[2,0,2],[2,1,2],[2,2,2]],"code":"AE4091","column":6,"line":1,"message":"The cells of alpha leave a component of blocks in the air.","name":"alpha","path":"column.ae"}],
             "lowered":{"_bound":true,
               "alpha":{"lowered":true,"cells":[
                 {"at":[2,0,2],"role":"write","block":"minecraft:dirt"},
                 {"at":[2,1,2],"role":"write","block":"minecraft:dirt"},
                 {"at":[2,2,2],"role":"write","block":"minecraft:dirt"}]},
               "beta":{"lowered":true,"cells":[
                 {"at":[2,-2,2],"role":"clear","block":"minecraft:air"},
                 {"at":[3,-2,2],"role":"clear","block":"minecraft:air"},
                 {"at":[2,-1,2],"role":"clear","block":"minecraft:air"},
                 {"at":[3,-1,2],"role":"clear","block":"minecraft:air"}]}}}
            """);
    assertEquals(List.of(), LspFixtures.checkCase(REPOSITORY, fixture, _ -> oracle));

    mutate(
        fixture,
        "3",
        node ->
            ((tools.jackson.databind.node.ArrayNode) node.path("result").path("runs")).remove(0));
    assertReported(
        LspFixtures.checkCase(REPOSITORY, fixture, _ -> oracle), "cell roles and blocks differ");
    restore(fixture, "snapshot-lowering");
    mutate(
        fixture, "4", node -> ((ObjectNode) node.path("result").path("runs").get(0)).put("x", 3));
    assertReported(
        LspFixtures.checkCase(REPOSITORY, fixture, _ -> oracle), "cell roles and blocks differ");
  }

  @Test
  void formattingIsComparedWithTheGrammarCanonicalizer() throws IOException {
    Path fixture = copy("format-canonical");
    assertEquals(List.of(), LspFixtures.checkCase(REPOSITORY, fixture, _ -> clean()));
    mutate(fixture, "2", node -> ((ObjectNode) node.path("result").get(0)).put("newText", ""));
    assertReported(
        LspFixtures.checkCase(REPOSITORY, fixture, _ -> clean()), "canonical formatting");
  }

  @Test
  void rangesFollowWrittenValuesAndKeepOtherFindingsOnTheirToken() throws IOException {
    String text = "items = [{ note = \"]\" # ]\r\n count = 1 }, { count = 2 }] next = 3";
    int start = text.indexOf('[');
    var value = JSON.readTree("{\"code\":\"AE2004\",\"cause\":\"wrong_type\"}");
    assertEquals(text.indexOf(" next"), LspFixtures.tokenEnd(text, start, value));
    var syntax = JSON.readTree("{\"code\":\"AE1001\",\"cause\":\"unexpected_character\"}");
    assertEquals(start + 1, LspFixtures.tokenEnd(text, start, syntax));
    assertEquals(1, LspFixtures.tokenEnd("[{ count = 2 }", 0, value));
    assertEquals(9, LspFixtures.tokenEnd("bay.amber {}", 0, syntax));
    assertEquals(4, LspFixtures.tokenEnd("6.25", 0, syntax));
    assertEquals(3, LspFixtures.tokenEnd("3/4", 0, syntax));
    assertEquals(2, LspFixtures.tokenEnd("\"a\tb\"", 2, syntax));
    assertEquals(2, LspFixtures.tokenEnd("#a\u0001b", 1, syntax));
    assertEquals(4, LspFixtures.tokenEnd("\"😀\"", 0, syntax));
    assertEquals(3, LspFixtures.tokenEnd("\"a\u0080b\"", 2, syntax));
    var roles = JSON.readTree("{\"code\":\"AE2320\",\"cause\":\"no_roles\"}");
    var names = JSON.readTree("{\"code\":\"AE2490\",\"cause\":\"no_names\"}");
    assertEquals(2, LspFixtures.tokenEnd("[]", 0, roles));
    assertEquals(2, LspFixtures.tokenEnd("[]", 0, names));
  }

  /// Gives the oracle's independent per-cell output for the isolated extension and adopted row.
  private static JsonNode isolatedCells() throws IOException {
    ObjectNode result = (ObjectNode) clean();
    var lowered = result.putObject("lowered");
    lowered.put("_bound", true);
    var cells = lowered.putObject("alpha").put("lowered", true).putArray("cells");
    String[] blocks = {
      "minecraft:dirt",
      "minecraft:grass_block",
      "minecraft:grass_block",
      "minecraft:bedrock",
      "minecraft:dirt",
      "minecraft:dirt",
      "minecraft:air",
      "minecraft:air",
      "minecraft:dirt"
    };
    for (int x = 0; x < blocks.length; x++) {
      boolean clear = x == 6 || x == 7;
      ObjectNode cell =
          cells.addObject().put("role", clear ? "clear" : "write").put("block", blocks[x]);
      cell.putArray("at").add(x).add(-1).add(1);
    }
    cells = lowered.putObject("keep").put("lowered", true).putArray("cells");
    for (int x = 0; x < 2; x++) {
      ObjectNode cell = cells.addObject().put("role", "adopt");
      cell.putArray("at").add(x).add(-1).add(3);
    }
    return result;
  }

  private static JsonNode clean() throws IOException {
    return planned("[]");
  }

  private static JsonNode planned(String findings) throws IOException {
    ObjectNode result = JSON.createObjectNode();
    result.set("findings", JSON.readTree(findings));
    result.putArray("cells");
    return result;
  }

  private Path copy(String name) {
    Path fixture = temp.resolve(name);
    new FixtureFiles(REPOSITORY, temp).copy(LspFixtures.FIXTURES + "/" + name, name);
    return fixture;
  }

  private void restore(Path fixture, String name) throws IOException {
    Files.copy(
        FixtureRoots.resolve(REPOSITORY, LspFixtures.FIXTURES)
            .resolve(name)
            .resolve("server.jsonl"),
        fixture.resolve("server.jsonl"),
        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
  }

  /// Mutates only the expected server stream so the independent source and oracle stay fixed.
  private void mutate(Path fixture, String selector, Consumer<JsonNode> mutation)
      throws IOException {
    var lines = new ArrayList<String>();
    for (String line :
        Files.readAllLines(fixture.resolve("server.jsonl"), StandardCharsets.UTF_8)) {
      JsonNode message = JSON.readTree(line);
      if (message.path("method").asString().equals(selector)
          || message.path("id").asString().equals(selector)) {
        mutation.accept(message);
      }
      try {
        lines.add(
            new String(
                org.assemblyengine.build.reference.ReferenceJson.write(
                    org.assemblyengine.build.reference.ReferenceJson.parse(
                        JSON.writeValueAsBytes(message))),
                StandardCharsets.UTF_8));
      } catch (org.assemblyengine.build.reference.ReferenceJson.Refused refused) {
        throw new IOException("test mutation is not a JSON value", refused);
      }
    }
    Files.writeString(
        fixture.resolve("server.jsonl"), String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
  }

  private static void assertReported(List<Finding> findings, String text) {
    assertTrue(findings.stream().anyMatch(f -> f.message().contains(text)), findings.toString());
  }
}
