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

  static Outcome<List<String>> settle(OpenedWorld world, String servers)
      throws EngineIoException {
    OpenedWorld.requireSharedPublication(world);
    // The marker only selects a reader. Both readers check competing work under the lock.
    // Never fall through to a second recovery after a publication or refusal.
    var marker = world.root().resolve(PlanPaths.SHARED_PENDING);
    if (!Files.notExists(marker, LinkOption.NOFOLLOW_LINKS)) {
      return SharedPublication.settle(world).map(_ -> List.of());
    }
    try {
      return SharedWriter.recover(world, servers)
          .map(receipts -> receipts.stream().map(StoredReceipt::id).toList());
    } catch (EngineIoException failure) {
      throw failure;
    } catch (IOException failure) {
      throw new EngineIoException(IndexReader.pending(world), "recovering shared history", failure);
    }
  }
}
