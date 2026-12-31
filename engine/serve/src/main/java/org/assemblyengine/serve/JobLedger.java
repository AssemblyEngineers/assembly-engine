package org.assemblyengine.serve;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.Set;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.world.JobOwnership;

/// The job directories owned by one serve session, including across worker replacements.
public final class JobLedger implements AutoCloseable {
  private final JobOwnership ownership;
  private final Set<String> registered = new LinkedHashSet<>();
  private boolean retained;

  /// Holds the session's new file and lock until cleanup.
  private JobLedger(JobOwnership ownership) {
    this.ownership = ownership;
  }

  /// Creates a fresh ledger without taking over an abandoned session's file.
  public static JobLedger open(Path site) throws IOException {
    return new JobLedger(JobOwnership.reserve(site));
  }

  /// Keep the ledger separate from incidental job files left by an older client.
  public static JobLedger openWorld(WorldLayout layout) throws IOException {
    return new JobLedger(JobOwnership.reserve(layout));
  }

  /// The number reserved for this ownership file.
  public long number() {
    return ownership.number();
  }

  /// Records the id before the worker is permitted to create its directory.
  public synchronized void register(String id) throws IOException {
    if (!id.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("invalid job id");
    if (registered.contains(id)) return;
    ByteBuffer bytes = StandardCharsets.UTF_8.encode(id + "\n");
    ownership.append(bytes);
    registered.add(id);
  }

  /// Removes a registered job directory without changing the recovery ledger.
  public synchronized void remove(String id) throws IOException {
    if (!registered.contains(id)) throw new IllegalArgumentException("unknown job id");
    Path directory = ownership.jobs().resolve(id);
    if (!Files.exists(directory)) return;
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(path);
      }
    }
  }

  /// Retains completed jobs and their ownership file when this owner closes.
  public synchronized void retain() {
    retained = true;
  }

  @Override
  public synchronized void close() throws IOException {
    try {
      if (!retained) {
        for (String id : registered) remove(id);
        ownership.remove();
      }
    } finally {
      ownership.close();
    }
  }
}
