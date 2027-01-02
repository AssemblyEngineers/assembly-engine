package org.assemblyengine.engine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.engine.apply.SharedWriter;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.SharedPublication;
import org.assemblyengine.engine.plan.cells.ClaimDesign;
import org.assemblyengine.engine.plan.cells.HistoryInventory;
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
    } catch (IndexFiles.Refusal invalid) {
      return refused(invalid.path(), invalid.reason());
    } catch (ClaimDesign.Refusal invalid) {
      if (invalid.path().isPresent()) {
        return refused(invalid.path().orElseThrow(), invalid.reason());
      }
      return refused(IndexReader.directory(world), invalid.reason());
    } catch (WorldView.Invalid invalid) {
      return refused(invalid.path(), Objects.requireNonNull(invalid.getMessage()));
    } catch (EngineIoException failure) {
      throw failure;
    } catch (IOException failure) {
      throw new EngineIoException(
          IndexReader.directory(world), "recovering shared history", failure);
    }
  }

  /// Keep evidence failures distinct from failures to read or write the store.
  private static Outcome<Result> refused(String path, String reason) {
    return new Outcome.Refused<>(
        List.of(
            HistoryInventory.finding(
                path, reason + " After correcting the problem, run ae world settle.")));
  }
}
