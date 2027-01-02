package org.assemblyengine.engine.plan;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Inputs;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.registry.LockedJars;
import org.assemblyengine.engine.registry.LockedLibraries;
import org.assemblyengine.engine.schema.Forms;
import org.assemblyengine.engine.store.SnapshotStore;
import org.assemblyengine.engine.store.StorePaths;
import org.assemblyengine.engine.store.StoredKind;

/// Reproduce the planning capture from disk without binding a design or loading a component.
public final class ClaimInputs {
  private ClaimInputs() {}

  /// Use the locked headers already read for selection. Proof paths can only test for absence in
  /// the complete captured inventory. They never determine which files to open.
  public static Inputs read(
      OpenedWorld view, Fingerprint snapshot, Fingerprint registry, List<String> absentData)
      throws Refusal {
    try {
      var libraries =
          LockedLibraries.paths(view)
              .orElseThrow(
                  () -> new Refusal("AE4407 " + view.assembly() + " world.lock is invalid."));
      var designs = SiteDirectory.captureDesigns(view, libraries);
      var table = SolutionBindings.path(view);
      var path = view.root().resolve(table);
      WorldView.checkManagedParent(view.root(), path);
      if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)
          && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
        throw new Refusal("AE4407 " + view.assembly() + " " + table + " expected a regular file.");
      }
      var files = SolutionBindings.capture(view, SiteDirectory.captureData(view, libraries));
      var data = EditorProjection.visibleData(view, files.bytes());
      var missing = new TreeSet<String>(CodePointOrder.INSTANCE);
      for (var absent : absentData) {
        if (!absent.equals(table) && !dataPath(view, libraries, absent)) {
          throw new Refusal(
              "AE4407 " + view.assembly() + " invalid absent data path " + absent + ".");
        }
        missing.add(absent);
      }
      missing.add(table);
      missing.removeAll(data.keySet());
      var locked = EditorProjection.registryInputs(LockedJars.read(view), "world.lock");
      var selected = stored(view, snapshot, registry);
      return new Inputs(
          EditorProjection.inputs(
              designs, locked, EditorProjection.stored(selected), data, missing),
          files.solved());
    } catch (WorldView.Invalid invalid) {
      throw new Refusal(
          "AE4407 " + view.assembly() + " " + invalid.path() + " " + invalid.getMessage());
    } catch (EngineIoException failure) {
      var path = failure.path().equals(".") ? view.assembly() + "/" : failure.path();
      throw new Refusal("AE4407 " + view.assembly() + " " + path + " " + failure.getMessage());
    }
  }

  /// A missing selector has no file location in its finding. Retain which lookup failed so the
  /// diagnostic can name the possible files without guessing from the message or rereading disk.
  private static StoredInputs.Loaded stored(
      OpenedWorld view, Fingerprint snapshot, Fingerprint registry)
      throws EngineIoException, Refusal {
    var selectors =
        new EditorInputs(
            Optional.of(new DigestPrefix(snapshot.digits())),
            Optional.of(new DigestPrefix(registry.digits())));
    var selection = StoredInputs.select(new SnapshotStore(view), selectors);
    if (selection.snapshot().orElseThrow().outcome() instanceof Outcome.Refused<?> refused) {
      var paths = StorePaths.world(view);
      var name = StoredKind.SNAPSHOT.fileName(snapshot.digits());
      throw storedFailure(
          view, refused, paths.snapshots() + "/" + name + " or " + paths.manifests() + "/" + name);
    }
    if (selection.registry().orElseThrow().outcome() instanceof Outcome.Refused<?> refused) {
      var kind = StoredKind.REGISTRY;
      throw storedFailure(
          view, refused, kind.directory(view) + "/" + kind.fileName(registry.digits()));
    }
    return selection.loaded().orElseThrow();
  }

  /// Keep the precise location for a malformed file, including a tile named by a manifest.
  private static Refusal storedFailure(
      OpenedWorld view, Outcome.Refused<?> refused, String fallback) {
    var finding = refused.findings().getFirst();
    var path =
        switch (finding.place()) {
          case Place.WholeFile file -> file.path();
          case Place.Position position -> position.path();
          case Place.None _ -> fallback;
        };
    return new Refusal("AE4407 " + view.assembly() + " " + path + " " + finding.message());
  }

  /// Only a local or locked library data key can be an observed member absence.
  private static boolean dataPath(OpenedWorld view, List<String> libraries, String path) {
    int start = path.indexOf("/data/");
    if (start < 0) return false;
    var owner = path.substring(0, start);
    return (view.assembly().equals(owner) || libraries.contains(owner))
        && Forms.DATA_PATH.matcher(path.substring(start + "/data/".length())).matches();
  }
}
