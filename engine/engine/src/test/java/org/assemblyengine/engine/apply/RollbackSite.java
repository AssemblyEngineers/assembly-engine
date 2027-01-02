package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.RollbackReceipts.PLAN;
import static org.assemblyengine.engine.apply.RollbackReplies.info;
import static org.assemblyengine.engine.apply.RollbackReplies.keyOf;
import static org.assemblyengine.engine.apply.RollbackReplies.reply;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionState;

/// Writes a temporary site's inputs and invokes rollback against its scripted server.
record RollbackSite(Path site) {
  /// Whether the server configuration marks this target as a sandbox.
  enum Sandbox {
    YES,
    NO
  }

  // A sandbox that ends the rollback receipt with the id `done`, a request of the three cells of
  // the wall.
  ScriptedMod doneSandbox(String rollbackId) throws IOException {
    return doneSandbox(rollbackId, 3);
  }

  // A sandbox that ends the rollback receipt with the id `done`, a request of the cells given.
  ScriptedMod doneSandbox(String rollbackId, int cells) throws IOException {
    return doneSandbox(rollbackId, cells, Info.PROTOCOL_WITHOUT_PREDICTED);
  }

  // The same sandbox with a mod of the protocol given.
  ScriptedMod doneSandbox(String rollbackId, int cells, String protocol) throws IOException {
    var sandbox = new ScriptedMod();
    servers(sandbox, Sandbox.YES);

    var request = new TransactionState.Request.Recorded(ScriptedMod.LAST_POSTED);
    var done = new TransactionState(keyOf(rollbackId), request, cells, cells, new Progress.Done(2));
    sandbox.on("GET /v1/info", info(1, protocol)).on("POST /v1/transactions", reply(202, done));

    return sandbox;
  }

  void servers(ScriptedMod sandbox, Sandbox sandboxFlag) throws IOException {
    servers("servers.json", sandbox, sandboxFlag);
  }

  void servers(String path, ScriptedMod sandbox, Sandbox sandboxFlag) throws IOException {
    write(
        path,
        """
        {
          "sandbox": {"key": "sandbox-key", "port": %d, "sandbox": %b, "sites": ["{site}"]}
        }
        """
            .formatted(sandbox.port(), sandboxFlag == Sandbox.YES));
  }

  // A live server whose info answers tick 1728000, named `sandbox` in the servers file and not
  // marked as a sandbox.
  ScriptedMod liveMod() throws IOException {
    return liveMod(Info.PROTOCOL_WITHOUT_PREDICTED);
  }

  // The same live server with a mod of the protocol given.
  ScriptedMod liveMod(String protocol) throws IOException {
    var live = new ScriptedMod();
    servers(live, Sandbox.NO);
    live.on("GET /v1/info", info(1728000, protocol));

    return live;
  }

  // Writes a before image and the record of the rollback of the plan that names it.
  void liveRecord() throws IOException {
    String render = ".ae/plans/" + PLAN + "/renders/top.before.png";
    String image = "the world before the apply\n";
    write(render, image);
    write(
        ".ae/reviews/" + PLAN + ".rollback.json",
        "{\"by\":\"maintainer\",\"plan_id\":\""
            + PLAN
            + "\",\"renders\":[{\"file\":\""
            + render
            + "\",\"hash\":\""
            + Fingerprint.of(image.getBytes(StandardCharsets.UTF_8)).text()
            + "\"}],\"snapshot\":\"sha256:"
            + "0".repeat(64)
            + "\"}");
  }

  // The block pack fixture whose site locks a wall family with the post `up` and a torch family
  // with none.
  private static final Path WALLS =
      Path.of(System.getProperty("assembly.fixtureRoot"), "block-packs", "post");
  private static final String WALLS_JAR =
      ".ae/components/45ec32902a6d22b317120bef4b574aa17f16b0450a0a5a24232542f9d3d43f31.jar";

  // Lays the lock and the jar of the walls fixture over the site.
  void lockWalls() throws IOException {
    write("ae.lock", Files.readString(WALLS.resolve("ae.lock"), StandardCharsets.UTF_8));

    Path jar = site.resolve(WALLS_JAR);
    Files.createDirectories(jar.getParent());
    Files.write(jar, Files.readAllBytes(WALLS.resolve(WALLS_JAR)));
  }

  // The checked-in vanilla pack, whose stairs have a corner and whose walls a post.
  private static final Path VANILLA =
      Path.of("..", "packs", "vanilla-1.20.1", "vanilla-1.20.1.jar");

  // Locks the vanilla pack as the site's one component.
  void lockVanilla() throws IOException {
    byte[] jar = Files.readAllBytes(VANILLA);
    Fingerprint fingerprint = Fingerprint.of(jar);

    Path held = site.resolve(".ae/components/" + fingerprint.digits() + ".jar");
    Files.createDirectories(held.getParent());
    Files.write(held, jar);
    write(
        "ae.lock",
        "{\"components\":{\"vanilla_1_20_1\":\"" + fingerprint.text() + "\"},\"libraries\":{}}");
  }

  void write(String path, String content) throws IOException {
    Path file = site.resolve(path);
    String folder = JsonPaths.inString(site.toString());
    Files.createDirectories(file.getParent());

    Files.writeString(file, content.replace("{site}", folder), StandardCharsets.UTF_8);
  }

  RollbackOutcome rollBack(String id) throws IOException {
    return new Rollbacker(site).rollBack(id, "servers.json", "sandbox");
  }
}
