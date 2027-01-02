package org.assemblyengine.engine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.List;
import org.assemblyengine.engine.apply.SharedWriter;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.plan.SharedPublication;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.receipt.StoredReceipt;

/// Route settlement to the owner of the recorded decision.
final class SharedSettlement {
  private SharedSettlement() {}

  /// A publication has no receipts. History recovery returns all IDs in sequence order.
  record Result(boolean changed, List<String> receipts) {}

  /// Recover just the selected operation, preserving the result of its proof checks.
  static Outcome<Result> settle(OpenedWorld world, String servers) throws EngineIoException {
    OpenedWorld.requireSharedPublication(world);
    // The marker only selects a reader. Both readers check competing work under the lock.
    // Never fall through to a second recovery after a publication or refusal.
    var marker = world.root().resolve(PlanPaths.SHARED_PENDING);
    if (!Files.notExists(marker, LinkOption.NOFOLLOW_LINKS)) {
      return SharedPublication.settle(world).map(changed -> new Result(changed, List.of()));
    }
    try {
      return SharedWriter.recoverWithStatus(world, servers)
          .map(recovery ->
              new Result(
                  recovery.changed(),
                  recovery.receipts().stream().map(StoredReceipt::id).toList()));
    } catch (EngineIoException failure) {
      throw failure;
    } catch (IOException failure) {
      throw new EngineIoException(IndexReader.pending(world), "recovering shared history", failure);
    }
  }
}
