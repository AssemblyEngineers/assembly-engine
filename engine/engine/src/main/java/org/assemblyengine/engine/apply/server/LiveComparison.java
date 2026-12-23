package org.assemblyengine.engine.apply.server;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.sync.Servers;
import org.assemblyengine.sync.protocol.Info;

/// Step 2 of the apply pipeline for a sandbox target: reads the sandbox's info and compares its
/// protocol version and settings with those of each live server before anything is written to it. A
/// live server whose mod speaks another version is sent another request than the sandbox was, so a
/// plan that finishes on the sandbox can fail part way there. A live server is a
/// server not marked as a sandbox that serves a site the sandbox serves, and a sandbox has none,
/// one or several. A difference, or a live server whose info cannot be read, is a warning and does
/// not refuse the apply. The only refusals are the sandbox being a live server under another name,
/// decided before any request, and a sandbox info that is answered but cannot be read. A sandbox
/// info request that gets no answer is a fault, which leaves `run` as an exception with no
/// comparison and no warning.
///
/// A live server's info is read within a short time so that a server that never answers cannot hold
/// the apply up. The sandbox's own info is read with the time any other read of it has.
///
/// The live servers are asked for their info first, in the order of their names, and the sandbox
/// last, so the sandbox's tick is the last info answer before reconciliation, which the expiry of
/// the request is taken from.
public final class LiveComparison {
  private static final Duration LIVE_INFO_TIMEOUT = Duration.ofSeconds(5);

  private LiveComparison() {}

  /// What the comparison gave: the sandbox's info, which the rest of the apply goes on from, or the
  /// refusal when it cannot be read, and the warnings so far, in the order of the live servers and,
  /// for each, of the protocol and then the settings. A sandbox info that cannot be read leaves the
  /// warnings of the live servers whose info could not be read, since there is nothing to compare
  /// the others with.
  public record Compared(Outcome<Info> sandbox, List<Finding> warnings) {
    /// Copies the warnings.
    public Compared {
      warnings = List.copyOf(warnings);
    }
  }

  /// What one live server gave: its info, or nothing when it gave none that can be read.
  private record Reading(String name, Optional<Info> info) {}

  /// Compares the sandbox named `sandboxName` with its live servers, all from `servers`.
  public static Compared run(
      String sandboxName, Servers.Server sandbox, Map<String, Servers.Server> servers)
      throws EngineIoException {
    if (ServerRules.sharesPortWithLiveServer(sandbox, servers)) {
      return new Compared(
          new Outcome.Refused<>(List.of(ServerRules.serverFinding(sandboxName, Cause.SAME_SERVER))),
          List.of());
    }

    var readings = new ArrayList<Reading>();
    for (var live : servers.entrySet()) {
      if (live.getValue().sandbox() || !live.getValue().sharesSiteWith(sandbox)) {
        continue;
      }

      readings.add(new Reading(live.getKey(), infoOf(live.getValue())));
    }

    Outcome<Info> read = Answers.info(sandbox);

    return switch (read) {
      case Outcome.Refused<Info> _ -> new Compared(read, unreadable(readings));
      case Outcome.Done<Info> done -> new Compared(read, warnings(readings, done.value()));
    };
  }

  /// A live server's info, or nothing when it cannot be read: the request got no answer in time, or
  /// the answer is a refusal, another status or not an info.
  private static Optional<Info> infoOf(Servers.Server live) {
    try {
      return switch (Answers.info(live, LIVE_INFO_TIMEOUT)) {
        case Outcome.Refused<Info> _ -> Optional.empty();
        case Outcome.Done<Info> read -> Optional.of(read.value());
      };
    } catch (EngineIoException _) {
      return Optional.empty();
    }
  }

  /// The warnings of the readings in order: a live server whose info cannot be read is one warning,
  /// and one that gave its info is a warning for each difference from the sandbox.
  private static List<Finding> warnings(List<Reading> readings, Info sandbox) {
    var warnings = new ArrayList<Finding>();
    for (Reading reading : readings) {
      if (reading.info().isEmpty()) {
        warnings.add(unreadableWarning(reading));
        continue;
      }

      warnings.addAll(differences(reading.name(), reading.info().get(), sandbox));
    }

    return warnings;
  }

  /// The warnings of the live servers whose info cannot be read, in order, which is all there is to
  /// say when the sandbox's own info cannot be read either.
  private static List<Finding> unreadable(List<Reading> readings) {
    return readings.stream()
        .filter(reading -> reading.info().isEmpty())
        .map(LiveComparison::unreadableWarning)
        .toList();
  }

  private static Finding unreadableWarning(Reading reading) {
    return new Finding.Named(Code.APPLY_LIVE, Cause.UNREADABLE, Place.NONE, reading.name());
  }

  /// A warning for a protocol version of the sandbox that is not the live server `name`'s, then one
  /// for each setting that differs, in the order of the settings in the sync protocol's info.
  /// `saving` is not compared, since it is a moment's state during a backup.
  private static List<Finding> differences(String name, Info liveInfo, Info sandboxInfo) {
    var differing = new ArrayList<Cause>();
    if (!liveInfo.protocol().equals(sandboxInfo.protocol())) {
      differing.add(Cause.PROTOCOL);
    }

    Info.Settings live = liveInfo.settings();
    Info.Settings sandbox = sandboxInfo.settings();
    if (live.randomTickSpeed() != sandbox.randomTickSpeed()) {
      differing.add(Cause.RANDOM_TICK_SPEED);
    }
    if (!live.backupSchedule().equals(sandbox.backupSchedule())) {
      differing.add(Cause.BACKUP_SCHEDULE);
    }
    if (!live.forceloaded().equals(sandbox.forceloaded())) {
      differing.add(Cause.FORCELOADED);
    }
    if (live.tileDrops() != sandbox.tileDrops()) {
      differing.add(Cause.TILE_DROPS);
    }
    if (live.transactionItemDrops() != sandbox.transactionItemDrops()) {
      differing.add(Cause.TRANSACTION_ITEM_DROPS);
    }

    return differing.stream()
        .<Finding>map(cause -> new Finding.Named(Code.APPLY_SETTING, cause, Place.NONE, name))
        .toList();
  }
}
