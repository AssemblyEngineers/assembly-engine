package org.assemblyengine.engine.plan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.engine.language.Headers;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Stop a real confirmation after a specified prefix of its publication order.
public final class ActivationFixture {
  private ActivationFixture() {}

  public static int interrupt(Path root, int installed) throws IOException {
    var existing = OpenedWorld.open(root);
    var added =
        new Headers.Assembly(
            "loft",
            existing.dimension(),
            new Box(new Position(0, 16, 0), new Position(15, 31, 15)));
    var preview = new ActivationPublication(root, FileDurability.SYSTEM).preview(existing, added);
    var order = preview.decision().order();
    var remaining = order.size() - installed;
    var marker = root.resolve(OpenedWorld.ACTIVATION);
    var stage = root.resolve(".ae-world/.activation-next");
    var interrupted = new IOException("Stopped after " + installed + " targets.");
    var publication =
        new ActivationPublication(
            root,
            (path, channel) -> {
              if (Files.exists(marker) && Files.exists(stage)) {
                try (var sources = Files.list(stage)) {
                  // A scope removal consumes no source in the staging directory.
                  long count = sources.count();
                  if (order.contains(ActivationDecision.SCOPE)
                      && Files.exists(root.resolve(ActivationDecision.SCOPE))) count++;
                  if (count == remaining) throw interrupted;
                }
              }
              FileDurability.SYSTEM.force(path, channel);
            });
    try {
      publication.confirm(existing, preview);
    } catch (IOException failure) {
      if (failure.equals(interrupted)) return order.size();
      throw failure;
    }
    throw new IllegalStateException("Activation did not stop at the requested boundary.");
  }
}
