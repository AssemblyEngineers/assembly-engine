package org.assemblyengine.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.WorldLayout;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Refusing a client precedes recovery, worker startup and job ownership.
class ClientHandshakeTest {
  private static final String UNSUPPORTED =
      "This world uses world format 2, and the app that opened it doesn't support that. "
          + "Update the app. Your files are unchanged.";
  private static final String MISMATCH =
      "The selected world or assembly differs from the inspection. Your files are unchanged.";
  private static final String MATCH = "{\"worldFormat\":2,\"world\":\"hall\",\"assembly\":\"bay\"}";
  @TempDir Path root;

  @BeforeEach
  void world() throws IOException {
    Files.createDirectories(root.resolve("bay"));
    Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(root.resolve("world.ae"), "world hall { language = 1 format = 2 }");
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");
    Files.writeString(
        root.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
  }

  @Test
  void requiresTheSupportedFormatAndBothIdentifiers() throws IOException {
    var handshake = new ClientHandshake(WorldLayout.open(root));
    assertEquals(Optional.of(UNSUPPORTED), handshake.refusal(Params.NONE));
    assertEquals(Optional.empty(), handshake.refusal(params(MATCH)));
    for (String wrong : List.of(MATCH.replace("2", "1"), MATCH.replace("2", "\"2\""))) {
      assertEquals(Optional.of(UNSUPPORTED), handshake.refusal(params(wrong)));
    }
    for (String wrong : List.of(MATCH.replace("hall", "other"), MATCH.replace("bay", "other"))) {
      assertEquals(Optional.of(MISMATCH), handshake.refusal(params(wrong)));
    }
  }

  @Test
  void rejectsFeatureRequestsOnAnOrdinaryWorldBeforeRecovery() throws IOException {
    Path format = root.resolve(".ae-world/format.json");
    String before = Files.readString(format);
    for (String feature : List.of("shared_claims", "published_values")) {
      String request = MATCH.replace("{", "{\"features\":[\"" + feature + "\"],");
      assertRefused(request, "This world needs a newer client. Your files are unchanged.");
      assertEquals(before, Files.readString(format));
      assertFalse(Files.exists(root.resolve(".ae-world/jobs")));
    }
  }

  @Test
  void requiresFeatureEchoBeforeRecoveryAndRechecksTheDeclaration() throws IOException {
    Path format = root.resolve(".ae-world/format.json");
    String legacy = Files.readString(format);
    Files.writeString(format, legacy.replace("[]", "[\"published_values\"]"));
    var handshake = new ClientHandshake(WorldLayout.open(root));
    String refusal = "This world needs a newer client. Your files are unchanged.";
    assertRefused(MATCH, refusal);
    assertRefused(MATCH.replace("{", "{\"features\":[],"), refusal);
    String echo = MATCH.replace("{", "{\"features\":[\"published_values\"],");
    assertEquals(Optional.empty(), handshake.refusal(params(echo)));
    Files.writeString(format, legacy);
    assertThrows(IOException.class, handshake::open);
    assertFalse(Files.exists(root.resolve(".ae-world/jobs")));
  }

  @Test
  void matchingClientRecoversAndClaimsOnlyWorldFiles() throws IOException {
    Path scene = Files.createDirectories(root.resolve(".ae-world/scene"));
    Path scratch = Files.writeString(scene.resolve("scratch-0-0-0.tmp"), "partial");
    Path legacy = Files.createDirectories(root.resolve(".ae/scene"));
    Path old = Files.writeString(legacy.resolve(scratch.getFileName()), "retained");
    var handshake = new ClientHandshake(WorldLayout.open(root));
    Path ledger = root.resolve(".ae-world/jobs/serve-1");
    try (var jobs = handshake.open()) {
      assertEquals(1, jobs.number());
      assertTrue(Files.exists(ledger));
      assertFalse(Files.exists(scratch));
      assertEquals("retained", Files.readString(old));
      assertFalse(Files.exists(root.resolve(".ae/jobs")));
    }
    assertFalse(Files.exists(ledger));
  }

  @Test
  void refusesToRecreateAWorldStoreRemovedAfterInspection() throws IOException {
    var selected = WorldLayout.open(root);
    Path store = selected.store();
    Files.move(store, root.resolve("moved-store"));
    assertThrows(IOException.class, () -> JobLedger.openWorld(selected));
    assertFalse(Files.exists(store));
  }

  @Test
  void refusesAWorldFencedAfterInspectionBeforeRecovery() throws IOException {
    var handshake = new ClientHandshake(WorldLayout.open(root));
    Path scene = Files.createDirectories(root.resolve(".ae-world/scene"));
    Path scratch = Files.writeString(scene.resolve("scratch-0-0-0.tmp"), "partial");
    Files.createFile(root.resolve(".ae-conversion"));
    assertThrows(IOException.class, handshake::open);
    assertEquals("partial", Files.readString(scratch));
    assertFalse(Files.exists(root.resolve(".ae-world/jobs")));
  }

  @Test
  void refusesOnTheWireWithoutLaunchingAChildOrTouchingRecoveryFiles() throws IOException {
    var scene = Files.createDirectories(root.resolve(".ae-world/scene"));
    Path scratch = Files.writeString(scene.resolve("scratch-0-0-0.tmp"), "partial");
    assertRefused("", UNSUPPORTED);
    assertRefused(MATCH.replace("2", "1"), UNSUPPORTED);
    assertRefused(MATCH.replace("hall", "other"), MISMATCH);
    assertRefused(MATCH.replace("bay", "other"), MISMATCH);
    assertEquals("partial", Files.readString(scratch));
    assertFalse(Files.exists(root.resolve(".ae/jobs")));
    assertFalse(Files.exists(root.resolve(".ae-world/jobs")));
  }

  /// Use the actual client protocol and fail if the router attempts to launch a child.
  private void assertRefused(String ae, String expected) throws IOException {
    var protocol = new TestProtocol();
    var input = new ByteArrayOutputStream();
    var output = new ByteArrayOutputStream();
    var selected = WorldLayout.open(root);
    String options = ae.isEmpty() ? "" : ",\"initializationOptions\":{\"ae\":" + ae + "}";
    protocol.write(
        input,
        ("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
                + "\"params\":{\"rootUri\":\""
                + root.toUri()
                + "\""
                + options
                + "}}")
            .getBytes(StandardCharsets.UTF_8));
    protocol.write(
        input, "{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}".getBytes(StandardCharsets.UTF_8));
    var streams =
        new ServeServer.Streams(
            new ByteArrayInputStream(input.toByteArray()),
            output,
            new PrintStream(OutputStream.nullOutputStream()));
    ServeServer.runWorld(
        streams,
        protocol,
        role -> {
          throw new AssertionError("Started " + role);
        },
        selected);
    var replies = new ByteArrayInputStream(output.toByteArray());
    var response = (ReadResult.Accepted) CanonicalJson.read(protocol.read(replies).orElseThrow());
    var error = (JsonObject) ((JsonObject) response.value()).members().get("error");
    assertEquals(new JsonString(expected), error.members().get("message"));
    assertTrue(protocol.read(replies).isEmpty());
  }

  private static Params params(String ae) {
    String text = "{\"initializationOptions\":{\"ae\":" + ae + "}}";
    var result =
        (ReadResult.Accepted) CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8));
    return new Params(Optional.of(result.value()));
  }
}
