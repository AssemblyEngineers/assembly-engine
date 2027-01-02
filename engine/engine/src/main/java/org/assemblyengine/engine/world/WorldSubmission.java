package org.assemblyengine.engine.world;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.apply.Applier;
import org.assemblyengine.engine.apply.Rollbacker;
import org.assemblyengine.engine.apply.SharedWriter;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.store.FileDurability;

/// Open a world for submission. The plan or receipt supplies the acting assembly.
public final class WorldSubmission {
  private final WorldView world;

  private WorldSubmission(WorldView world) {
    this.world = world;
  }

  /// Any present assembly can open shared history, even after the target has been removed.
  public static WorldSubmission discover(Path directory) throws IOException {
    var first = OpenedWorld.discoverAll(directory).getFirst();
    return new WorldSubmission(
        first.features().contains(WorldFormat.SHARED_CLAIMS) ? first : WorldLayout.checked(first));
  }

  /// The server file and the returned paths are relative to this root.
  public Path root() {
    return world.root();
  }

  /// Resolve the prefix across the world. The shared writer repeats selection under the lock.
  public ApplyOutcome apply(
      DigestPrefix prefix,
      String servers,
      String server,
      ApplyMode mode,
      Consumer<List<Finding>> warned,
      BiConsumer<String, ApplyOutcome.Sent> finished)
      throws EngineIoException, WorldView.Invalid {
    if (world instanceof WorldLayout ordinary) {
      return new Engine(ordinary).apply(prefix, servers, server, mode, warned, finished);
    }
    var selected = new Applier(world).selectPlan(prefix);
    if (selected instanceof Outcome.Refused<String> refused) {
      return new ApplyOutcome.Refused(refused.findings());
    }
    var id = ((Outcome.Done<String>) selected).value();
    if (PlanPaths.imported(world, id)) {
      return new ApplyOutcome.Refused(List.of(PlanReader.unreadable(world, id, Cause.UNKNOWN)));
    }
    var path = PlanPaths.directory(world, id);
    try {
      var acting = actingAssembly(id);
      var selection = new SharedWriter.Selection(prefix, Optional.of(id));
      return SharedWriter.apply(acting, selection, servers, server, mode, warned, finished);
    } catch (Refusal refused) {
      if (!refused.findings().isEmpty()) return new ApplyOutcome.Refused(refused.findings());
      throw invalid(path, refused);
    } catch (EngineIoException | WorldView.Invalid failure) {
      throw failure;
    } catch (IOException failure) {
      throw new EngineIoException(path, "applying the shared plan", failure);
    }
  }

  /// The manifest is a hint until the writer verifies its identity against the selected assembly.
  private OpenedWorld actingAssembly(String id) throws IOException {
    String assembly;
    try {
      assembly = PlanReader.sharedAssembly((OpenedWorld) world, id);
    } catch (IOException failure) {
      throw new Refusal(
          PlanPaths.directory(world, id), Objects.requireNonNull(failure.getMessage()));
    }
    var acting = WorldLayout.discoverAssembly(root(), assembly);
    if (!(acting instanceof OpenedWorld opened) || !opened.world().equals(world.world())) {
      throw new WorldView.Invalid("world.ae", "The world changed. Reopen the world.");
    }
    return opened;
  }

  /// A single inverse uses the assembly and dimension recorded in the apply.
  public RollbackOutcome rollBack(
      String receipt, String servers, String server, Consumer<List<Finding>> warned)
      throws EngineIoException, WorldView.Invalid {
    if (world instanceof WorldLayout ordinary) {
      return new Engine(ordinary).rollBack(receipt, servers, server, warned);
    }
    return reverse(
        receipt,
        () ->
            new Rollbacker(world, warned)
                .sharedRollback(receipt, servers, server, FileDurability.SYSTEM));
  }

  /// The stage form selects the surviving stages of the recorded plan and server.
  public RollbackOutcome rollBackStages(
      String receipt,
      String servers,
      String server,
      Consumer<List<Finding>> warned,
      Consumer<RollbackOutcome.StageRolledBack> finished)
      throws EngineIoException, WorldView.Invalid {
    if (world instanceof WorldLayout ordinary) {
      return new Engine(ordinary).rollBackStages(receipt, servers, server, warned, finished);
    }
    return reverse(
        receipt,
        () -> new Rollbacker(world, warned).sharedStages(receipt, servers, server, finished));
  }

  /// Execute either form of the shared inverse with the same refusal boundary.
  @FunctionalInterface
  private interface Inverse {
    /// Roll back the checked target under the world lock.
    RollbackOutcome run() throws IOException;
  }

  /// A reader refusal is a command refusal, while a storage failure still ends the run as I/O.
  private RollbackOutcome reverse(String receipt, Inverse inverse)
      throws EngineIoException, WorldView.Invalid {
    try {
      return inverse.run();
    } catch (Refusal refused) {
      if (!refused.findings().isEmpty()) return new RollbackOutcome.Refused(refused.findings());
      throw invalid(receipt, refused);
    } catch (EngineIoException | WorldView.Invalid failure) {
      throw failure;
    } catch (IOException failure) {
      throw new EngineIoException(receipt, "rolling back the shared receipt", failure);
    }
  }

  /// Keep the reader's own code and next command when it has no structured finding.
  private static WorldView.Invalid invalid(String path, Refusal refused) {
    return new WorldView.Invalid(
        refused.path().orElse(path), Objects.requireNonNull(refused.getMessage()));
  }
}
