package org.assemblyengine.engine.world;

import java.nio.file.Path;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.command.Progress;
import org.assemblyengine.engine.conversion.Conversion;
import org.assemblyengine.engine.core.EngineIoException;

/// Explicit, file-only operations on a single original site or its converted world.
public final class WorldConversion {
  private WorldConversion() {}

  /// The canonical result and display totals from the same inventory. The list of created paths
  /// alone cannot distinguish a restored empty directory from a file.
  public record Preview(JsonObject result, int createdFiles, long stagingBytes) {}

  /// Inspect the conversion with file and staging totals outside the fingerprint.
  public static Preview review(Path root, String assembly) throws EngineIoException {
    return Conversion.review(root, assembly);
  }

  /// Inspect the restoration with totals from the checked archive.
  public static Preview undoReview(Path root) throws EngineIoException {
    return Conversion.undoReview(root);
  }

  /// Inspect the proposed conversion without creating any files.
  public static JsonObject preview(Path root, String assembly) throws EngineIoException {
    return Conversion.preview(root, assembly);
  }

  /// Recheck the exact confirmation under the operation lock before publishing a converted world.
  public static JsonObject convert(Path root, String assembly, String confirmation)
      throws EngineIoException {
    return Conversion.convert(root, assembly, confirmation);
  }

  /// Report each input entry once, including directories, after the confirmation is accepted.
  public static JsonObject convert(
      Path root, String assembly, String confirmation, Progress progress) throws EngineIoException {
    return Conversion.convertWithProgress(root, assembly, confirmation, progress);
  }

  /// Check whether the original site can be restored without discarding any later changes.
  public static JsonObject undoPreview(Path root) throws EngineIoException {
    return Conversion.undoPreview(root);
  }

  /// Restore the checked original files, without changing server policy or blocks.
  public static JsonObject undo(Path root, String confirmation) throws EngineIoException {
    return Conversion.undo(root, confirmation);
  }

  /// Report progress against the converted inputs in the undo preview.
  public static JsonObject undo(Path root, String confirmation, Progress progress)
      throws EngineIoException {
    return Conversion.undo(root, confirmation, progress);
  }

  /// Recover an interrupted operation using its durable decision.
  public static JsonObject recover(Path root) throws EngineIoException {
    return Conversion.recover(root);
  }

  /// Report progress against the original sealed inventory while the journal exists.
  public static JsonObject recover(Path root, Progress progress) throws EngineIoException {
    return Conversion.recover(root, progress);
  }
}
