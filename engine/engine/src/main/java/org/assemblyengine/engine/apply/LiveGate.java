package org.assemblyengine.engine.apply;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;

/// The live gates: before an apply or a rollback sends anything of its own to a server that
/// `servers.json` does not mark as a sandbox, the plan must have the inspection record of that
/// operation, and every render the record names must still have the bytes the person looked at. The
/// gate takes no lock, reads no receipt and writes nothing.
final class LiveGate {
  private LiveGate() {}

  /// What differs between the gate of an apply and the gate of a rollback.
  ///
  /// @param code the code of a refusal
  /// @param planId the plan a refusal names
  /// @param path the record's path relative to the site
  /// @param reader reads the bytes of the record
  private record Gate(
      Code code, String planId, String path, Function<byte[], Reading<InspectionRecord>> reader) {}

  /// Runs the gate of an apply for the accepted plan, and gives the bytes of the inspection record
  /// the receipt keeps as `review.json`.
  static Outcome<byte[]> run(Path site, PlanReading.Accepted plan) throws EngineIoException {
    String planId = plan.planId();
    return run(
        site,
        new Gate(
            Code.APPLY_GATE,
            planId,
            InspectionRecord.path(planId),
            bytes -> InspectionRecord.read(bytes, planId, plan.origin().snapshot())));
  }

  /// Runs the gate of a rollback on a live server of a receipt of the plan, and gives the bytes of
  /// the record the rollback receipt keeps as `review.json`. It reads no file of the plan but the
  /// renders the record names, since a rollback reads no plan.
  static Outcome<byte[]> rollback(Path site, String planId) throws EngineIoException {
    return run(
        site,
        new Gate(
            Code.ROLLBACK_GATE,
            planId,
            InspectionRecord.rollbackPath(planId),
            bytes -> InspectionRecord.readRollback(bytes, planId)));
  }

  /// Each file is read once, and the bytes that were hashed are the bytes returned, so a file that
  /// changes during the run cannot pass as one set of bytes and be kept as another.
  private static Outcome<byte[]> run(Path site, Gate gate) throws EngineIoException {
    String path = gate.path();
    if (!Files.isRegularFile(site.resolve(path))) {
      return refuse(gate, Cause.NO_RECORD, path);
    }
    byte[] bytes = SiteDirectory.read(site, path);
    if (!(gate.reader().apply(bytes) instanceof Reading.Accepted<InspectionRecord> accepted)) {
      return refuse(gate, Cause.INVALID_RECORD, path);
    }
    InspectionRecord record = accepted.value();

    var changed = new ArrayList<Finding>();
    for (InspectionRecord.Render render : record.renders()) {
      if (!unchanged(site, render)) {
        changed.add(finding(gate, Cause.RENDER_CHANGED, render.file()));
      }
    }

    return changed.isEmpty() ? new Outcome.Done<>(bytes) : new Outcome.Refused<>(changed);
  }

  /// Whether the render is a regular file whose bytes have the fingerprint the record gives.
  private static boolean unchanged(Path site, InspectionRecord.Render render)
      throws EngineIoException {
    return Files.isRegularFile(site.resolve(render.file()))
        && Fingerprint.of(SiteDirectory.read(site, render.file())).text().equals(render.hash());
  }

  private static Outcome.Refused<byte[]> refuse(Gate gate, Cause cause, String path) {
    return new Outcome.Refused<>(List.of(finding(gate, cause, path)));
  }

  private static Finding finding(Gate gate, Cause cause, String path) {
    return new Finding.Named(gate.code(), cause, new Place.WholeFile(path), gate.planId());
  }
}
