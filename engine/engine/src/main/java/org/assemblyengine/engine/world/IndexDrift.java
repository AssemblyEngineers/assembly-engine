package org.assemblyengine.engine.world;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.apply.DriftJudge;
import org.assemblyengine.engine.command.DiffOutcome;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.DriftAccepted;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.HistoryInventory;
import org.assemblyengine.engine.store.FileDurability;

/// Drift commands operate on validated layouts. A shared index has one comparison for the whole
/// world and a separate acceptance decision for each assembly.
public final class IndexDrift {
  private IndexDrift() {}

  /// List the assemblies of the opened world in command order.
  public static List<String> assemblies(WorldView world) {
    return world instanceof OpenedWorld shared ? shared.assemblyNames() : List.of(world.assembly());
  }

  /// Inspect the whole index without acquiring a lock.
  public static DiffOutcome diff(WorldView world, DigestPrefix snapshot) throws EngineIoException {
    if (world instanceof WorldLayout ordinary) return new DriftJudge(ordinary).diff(snapshot);
    return DriftJudge.diffShared(shared(world), snapshot);
  }

  /// Only a selected assembly can authorize an acceptance. Recheck the selection after waiting for
  /// the world lock, before reading or changing any history.
  public static Outcome<DriftAccepted> accept(WorldView world, DigestPrefix snapshot)
      throws EngineIoException {
    if (world instanceof WorldLayout ordinary) return new DriftJudge(ordinary).accept(snapshot);
    var opened = shared(world);
    try (var lock = IndexFiles.sharedLock(opened, FileDurability.SYSTEM)) {
      var current = OpenedWorld.readAssembly(opened.root(), opened.assembly());
      if (!current.headerInputs().equals(opened.headerInputs())
          || !current.assemblyNames().equals(opened.assemblyNames())) {
        throw new Refusal("world.ae", "The world changed. Reopen it before accepting drift.");
      }
      return DriftJudge.acceptShared(lock, snapshot)
          .map(decision ->
              new DriftAccepted(
                  decision.accepted().accepted(),
                  decision.accepted().acceptance(),
                  decision.findings()));
    } catch (WorldView.Invalid invalid) {
      return new Outcome.Refused<>(
          List.of(
              HistoryInventory.finding(
                  invalid.path(), Objects.requireNonNull(invalid.getMessage()))));
    } catch (Refusal refused) {
      return new Outcome.Refused<>(
          List.of(HistoryInventory.finding(refused.path().orElseThrow(), refused.reason())));
    } catch (EngineIoException failure) {
      throw failure;
    } catch (IOException failure) {
      throw new EngineIoException(IndexReader.directory(world), "accepting shared drift", failure);
    }
  }

  private static OpenedWorld shared(WorldView world) {
    if (world instanceof OpenedWorld opened) return opened;
    throw new IllegalArgumentException("Expected a validated world.");
  }
}
