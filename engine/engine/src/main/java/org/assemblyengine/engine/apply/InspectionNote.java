package org.assemblyengine.engine.apply;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.Noted;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.jspecify.annotations.Nullable;

/// Writes the inspection record of a plan for `ae receipt note`: who looked at which renders, with
/// the fingerprint of the bytes of each. It reads the plan and the renders it is given and nothing
/// else, and sends no request. The record is what the live gate of the apply pipeline reads.
public final class InspectionNote {
  private static final String SCRATCH = ".ae";

  private final Path site;
  private final @Nullable WorldView layout;

  /// A note of the site directory.
  public InspectionNote(Path site) {
    this.site = site;
    layout = null;
  }

  /// Records reviews only in the selected world's shared store.
  public InspectionNote(WorldView layout) {
    this.site = layout.root();
    this.layout = layout;
  }

  /// Whether a name may be the `--by` of a note.
  public static boolean isName(String text) {
    return InspectionRecord.NAME.matcher(text).matches();
  }

  /// Whether a path may be a `--render` of a note of the plan.
  public static boolean isRender(String planId, String file) {
    return InspectionRecord.renderOf(planId, file);
  }

  /// Whether a path may be a `--render` of a note of the rollback of the plan.
  public static boolean isRollbackRender(String planId, String file) {
    return InspectionRecord.rollbackRenderOf(planId, file);
  }

  /// Checks the exact world-relative render path for the supplied plan.
  public static boolean isRender(WorldView layout, String planId, String file) {
    return InspectionRecord.renderOf(layout, planId, file);
  }

  /// Checks the exact world-relative before image path for the supplied plan.
  public static boolean isRollbackRender(WorldView layout, String planId, String file) {
    return InspectionRecord.rollbackRenderOf(layout, planId, file);
  }

  /// Notes that `by` looked at the renders of the plan `planId`, each a path the command line has
  /// checked with `isRender`, none twice.
  public Outcome<Noted> note(String planId, String by, List<String> renders)
      throws EngineIoException {
    return note(
        planId,
        by,
        renders,
        layout == null
            ? InspectionRecord.path(planId)
            : InspectionRecord.path(layout, planId, ".json"));
  }

  /// Notes that `by` looked at the renders of the plan `planId` for its rollback, each a path the
  /// command line has checked with `isRollbackRender`, none twice. Any record of the plan for an
  /// apply stays as it is.
  public Outcome<Noted> noteRollback(String planId, String by, List<String> renders)
      throws EngineIoException {
    return note(
        planId,
        by,
        renders,
        layout == null
            ? InspectionRecord.rollbackPath(planId)
            : InspectionRecord.path(layout, planId, ".rollback.json"));
  }

  /// Reads the plan and writes the record at `path`, or refuses a plan the reader refuses.
  private Outcome<Noted> note(String planId, String by, List<String> renders, String path)
      throws EngineIoException {
    return switch (layout == null
        ? PlanReader.read(site, planId)
        : PlanReader.read(layout, planId)) {
      case Reading.Refused(var refused) ->
          new Outcome.Refused<>(
              List.of(
                  layout == null
                      ? PlanReader.unreadable(planId, refused.cause())
                      : PlanReader.unreadable(layout, planId, refused.cause())));
      case Reading.Accepted(var plan) -> renders(plan, by, renders, path);
    };
  }

  /// Hashes the renders of an accepted plan and writes the record, or refuses each render that is
  /// not a regular file.
  private Outcome<Noted> renders(
      PlanReading.Accepted plan, String by, List<String> renders, String path)
      throws EngineIoException {
    String planId = plan.planId();
    List<String> sorted = renders.stream().sorted(CodePointOrder.INSTANCE).toList();
    if (layout != null
        && (sorted.isEmpty()
            || sorted.stream().distinct().count() != sorted.size()
            || !isName(by))) {
      return new Outcome.Refused<>(List.of(missing(planId, path)));
    }
    var missing = new ArrayList<Finding>();
    for (String render : sorted) {
      if (layout != null
          && !(path.endsWith(".rollback.json")
              ? isRollbackRender(layout, planId, render)
              : isRender(layout, planId, render))) {
        missing.add(missing(planId, path));
      } else if (!Files.isRegularFile(site.resolve(render), LinkOption.NOFOLLOW_LINKS)) {
        missing.add(missing(planId, render));
      }
    }

    if (!missing.isEmpty()) {
      return new Outcome.Refused<>(missing);
    }

    var looked = new ArrayList<InspectionRecord.Render>();
    for (String render : sorted) {
      WorldView.checkPublication(
          site, java.util.Objects.requireNonNull(site.resolve(render).getParent()));
      byte[] bytes = SiteDirectory.read(site, render);
      looked.add(new InspectionRecord.Render(render, Fingerprint.of(bytes).text()));
    }

    var record = new InspectionRecord(by, planId, plan.origin().snapshot(), looked);
    write(path, record.toBytes());
    return new Outcome.Done<>(new Noted(path, planId));
  }

  /// Writes the record under another name in `.ae/` and moves it into place with one atomic move,
  /// so a reader finds the earlier record or the new one, whole.
  private void write(String path, byte[] bytes) throws EngineIoException {
    Path scratch = layout == null ? site.resolve(SCRATCH) : layout.store();
    WorldView.checkPublication(site, scratch.resolve("reviews"));
    Path temporary;
    try {
      Files.createDirectories(scratch);
      temporary = SiteDirectory.createScratchFile(scratch, "review");
    } catch (IOException e) {
      throw new EngineIoException(path, "writing the record", e);
    }
    try {
      Files.write(temporary, bytes);
      WorldView.checkManagedParent(site, scratch.resolve("reviews"));
      Files.createDirectories(scratch.resolve("reviews"));
      Files.move(temporary, site.resolve(path), StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      try {
        Files.deleteIfExists(temporary);
      } catch (IOException cleanup) {
        e.addSuppressed(cleanup);
      }
      throw new EngineIoException(path, "writing the record", e);
    }
  }

  private static Finding missing(String planId, String path) {
    return new Finding.Named(
        Code.INSPECTION_NOTE, Cause.MISSING, new Place.WholeFile(path), planId);
  }
}
