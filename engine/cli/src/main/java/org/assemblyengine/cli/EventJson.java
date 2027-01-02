package org.assemblyengine.cli;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.BoxQuery;
import org.assemblyengine.engine.command.ComponentsAdded;
import org.assemblyengine.engine.command.ComponentsRemoved;
import org.assemblyengine.engine.command.DiffOutcome;
import org.assemblyengine.engine.command.PruneRequest;
import org.assemblyengine.engine.command.Pruned;
import org.assemblyengine.engine.command.Queried;
import org.assemblyengine.engine.command.Region;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.command.ScenePruned;
import org.assemblyengine.engine.command.ServerInfo;
import org.assemblyengine.engine.command.Verification;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;

/// The JSON form of a command event. Its `event` member is `started`, `progress`, `warned`, `job`,
/// `stage_finished`, `finished`, `approved`, `refused` or `failed`. The JSON stream writes one
/// object per line. `JsonObject` sorts members by key in code point order. Arrays preserve the
/// order supplied by each event.
///
/// The exhaustive dispatch follows [Event]. Payloads that have their own shape are written by the
/// command's encoder. Shared shapes such as finding-only events use the same encoder.
final class EventJson {
  private EventJson() {}

  /// The event as a JSON value in this form. Finished plans and checks have additional details.
  static JsonValue of(Event event, EventForm form) {
    if (form == EventForm.SECOND && event instanceof Event.Checked checked) {
      return checkedSecond(checked);
    }
    var first = of(event);
    if (form == EventForm.FIRST) return first;
    int unchanged;
    if (event instanceof Event.Planned planned) {
      unchanged = planned.unchanged().size();
    } else if (event instanceof Event.SharedPlan shared && !shared.report().refused()) {
      unchanged = shared.report().unchanged().size();
    } else {
      return first;
    }
    var members = new LinkedHashMap<>(((JsonObject) first).members());
    members.put("unchanged", number(unchanged));
    return new JsonObject(members);
  }

  /// The event as a JSON value in the first form.
  static JsonValue of(Event event) {
    return switch (event) {
      case Event.Started started ->
          started("fmt", "mode", text(started.mode().name().toLowerCase(Locale.ROOT)));
      case Event.Progress progress -> progress(progress.done(), number(progress.total()));
      case Event.Finished finished -> formatted(finished);
      case Event.FixStarted _ -> started("fix");
      case Event.SettleStarted _ -> started("world settle");
      case Event.WorldConversion conversion -> conversion.result();
      case Event.Settled settled -> settled(settled);
      case Event.FixFinished finished -> fixed(finished);
      case Event.FetchStarted started ->
          started("fetch " + started.kind(), "server", text(started.server()));
      case Event.FetchProgress progress -> tileStored(progress);
      case Event.Stored stored -> stored(stored);
      case Event.PruneStarted started -> pruningSnapshots(started.request());
      case Event.SnapshotsPruned pruned -> snapshotsPruned(pruned.pruned());
      case Event.ScenePruneStarted _ -> started("prune scene");
      case Event.SceneFilesPruned pruned -> scenePruned(pruned.pruned());
      case Event.PlanStarted started -> planning(started);
      case Event.SharedPlan shared -> sharedPlan(shared);
      case Event.Planned planned -> planned(planned);
      case Event.ApplyStarted started -> applying(started);
      case Event.Warned warned -> findingEvent("warned", warned.findings());
      case Event.Applied applied -> applied(applied);
      case Event.StageApplied applied -> stageApplied(applied);
      case Event.StagesApplied applied -> applySummary(applied.planId(), applied.cells());
      case Event.Rehearsed rehearsed -> applySummary(rehearsed.planId(), rehearsed.cells());
      case Event.RollbackStarted started -> rollingBack(started);
      case Event.RolledBack rolledBack -> rolledBack(rolledBack);
      case Event.StageRolledBack rolledBack -> stageRolledBack(rolledBack);
      case Event.StagesRolledBack rolledBack -> stagesRolledBack(rolledBack);
      case Event.CheckStarted started -> checking(started);
      case Event.Checked checked -> checked(checked);
      case Event.VerifyStarted _ -> started("index verify");
      case Event.Verified verified -> verified(verified);
      case Event.DiffStarted started ->
          started("index diff", "snapshot", text(started.snapshot().digits()));
      case Event.Diffed diffed -> diffed(diffed.verdict());
      case Event.AcceptStarted started -> acceptStarted(started);
      case Event.DriftChoice choice -> driftChoice(choice);
      case Event.Accepted accepted -> accepted(accepted);
      case Event.RenderStarted started -> rendering(started);
      case Event.Rendered rendered -> rendered(rendered);
      case Event.AssetsStarted started -> buildingAssets(started);
      case Event.Built built -> assetsBuilt(built);
      case Event.InfoStarted started -> started("info", "server", text(started.server()));
      case Event.Informed informed -> informed(informed.info());
      case Event.QueryStarted started -> querying(started);
      case Event.QueryAnswered answered -> queried(answered.answer());
      case Event.HeightsStarted started -> started("kit heights", "path", text(started.path()));
      case Event.HeightsAnswered answered -> finished(answered.result().json());
      case Event.NoteStarted started -> started("receipt note", "plan_id", text(started.planId()));
      case Event.Noted noted -> noted(noted);
      case Event.ExplainStarted started -> started("explain", "code", text(started.code()));
      case Event.Explained explained -> explained(explained.entry());
      case Event.ComponentStarted started -> started("component add", "id", text(started.id()));
      case Event.ComponentFilesStarted started ->
          started("component add", "files", strings(started.files()));
      case Event.ComponentsMet met -> componentsMet(met.done());
      case Event.ComponentRemovalStarted started -> removing(started);
      case Event.ComponentsGone gone -> componentsGone(gone.done());
      case Event.SolveStarted started -> solving(started);
      case Event.SolveProgress progress -> solveProgress(progress);
      case Event.SolveFinished finished -> finished(finished.result());
      case Event.SolveRefused refused -> solveRefused(refused);
      case Event.SolveApproved approved -> approved(approved);
      case Event.SolveCheckRefused refused -> reviewRefused(refused);
      case Event.StaleSolveStarted _ -> started("solve", "stale", JsonBoolean.TRUE);
      case Event.StaleSolveJob job -> staleSolveJob(job);
      case Event.StaleSolveFinished finished -> staleSolveFinished(finished);
      case Event.StaleSolveRefused refused -> staleSolveRefused(refused);
      case Event.ViewFailed failed -> findingEvent("finished", List.of(failed.finding()));
      case Event.Refused refused -> findingEvent("refused", refused.findings());
      case Event.RollbackBlocked blocked -> rollbackBlocked(blocked.declined());
      case Event.SharedRollbackBlocked blocked -> sharedRollbackBlocked(blocked.blocked());
      case Event.WaitingForSolve waiting -> waitingForSolve(waiting.findings());
      case Event.Failed failed -> failed(failed);
    };
  }

  private static JsonValue stored(Event.Stored stored) {
    return object(Map.of("event", text("finished"), "path", text(stored.path())));
  }

  /// Keep the existing finished event when work was completed.
  private static JsonValue settled(Event.Settled result) {
    return result.changed() ? object(Map.of("event", text("finished"))) : finished(text("idle"));
  }

  private static JsonValue failed(Event.Failed failed) {
    return object(Map.of("event", text("failed"), "fault", fault(failed.fault())));
  }

  private static JsonValue finished(JsonValue result) {
    return object(Map.of("event", text("finished"), "result", result));
  }

  /// The verdict binds the command's approval to the exact offered review.
  private static JsonValue approved(Event.SolveApproved approved) {
    return object(
        Map.of("event", text("approved"), "fingerprint", text(approved.fingerprint().text())));
  }

  /// A failed review has no approval or changes.
  private static JsonValue reviewRefused(Event.SolveCheckRefused refused) {
    return object(Map.of("event", text("refused"), "reason", text(refused.reason())));
  }

  private static JsonValue started(String command) {
    return object(Map.of("command", text(command), "event", text("started")));
  }

  private static JsonValue started(String command, String member, JsonValue value) {
    return object(Map.of("command", text(command), "event", text("started"), member, value));
  }

  private static JsonValue progress(long done, JsonValue total) {
    return object(Map.of("done", number(done), "event", text("progress"), "total", total));
  }

  /// Formatting reports the files it rewrote, in the order it processed them.
  private static JsonValue formatted(Event.Finished finished) {
    return object(
        Map.of(
            "event", text("finished"),
            "files", number(finished.files()),
            "rewritten", strings(finished.rewritten())));
  }

  /// Fixing also reports the number of fixes, which can exceed the number of rewritten files.
  private static JsonValue fixed(Event.FixFinished finished) {
    return object(
        Map.of(
            "event", text("finished"),
            "files", number(finished.files()),
            "fixed", number(finished.fixed()),
            "rewritten", strings(finished.rewritten())));
  }

  /// A reused tile still counts toward the progress of the current fetch.
  private static JsonValue tileStored(Event.FetchProgress progress) {
    return object(
        Map.of(
            "box", box(progress.tile()),
            "done", number(progress.done()),
            "event", text("progress"),
            "path", text(progress.path()),
            "reused", progress.reused() ? JsonBoolean.TRUE : JsonBoolean.FALSE,
            "total", number(progress.total())));
  }

  /// The start reports the prune request's selectors, before it resolves any of them to files.
  private static JsonValue pruningSnapshots(PruneRequest request) {
    return object(
        Map.of(
            "abandon_fetches",
            request.abandonFetches() ? JsonBoolean.TRUE : JsonBoolean.FALSE,
            "command",
            text("prune snapshots"),
            "dry_run",
            request.dryRun() ? JsonBoolean.TRUE : JsonBoolean.FALSE,
            "event",
            text("started"),
            "keep",
            new JsonArray(request.keep().stream().map(keep -> text(keep.digits())).toList())));
  }

  /// Dry runs report the same file identities and removal order as a prune that writes.
  private static JsonValue snapshotsPruned(Pruned pruned) {
    return object(
        Map.of(
            "dry_run",
            pruned.dryRun() ? JsonBoolean.TRUE : JsonBoolean.FALSE,
            "event",
            text("finished"),
            "files",
            new JsonArray(pruned.files().stream().map(EventJson::file).toList())));
  }

  /// Scene prune identifies removed results by their paths.
  private static JsonValue scenePruned(ScenePruned pruned) {
    return object(
        Map.of(
            "dry_run", pruned.dryRun() ? JsonBoolean.TRUE : JsonBoolean.FALSE,
            "event", text("finished"),
            "paths", strings(pruned.paths())));
  }

  /// The start identifies the requested registry and snapshot by their supplied prefixes.
  private static JsonValue planning(Event.PlanStarted started) {
    return object(
        Map.of(
            "command", text("plan"),
            "event", text("started"),
            "registry", text(started.registry().digits()),
            "snapshot", text(started.snapshot().digits())));
  }

  /// Ordinary findings retain the same encoding and explanation pass as a single-assembly plan.
  private static JsonValue sharedPlan(Event.SharedPlan shared) {
    var report = shared.report();
    var members = new LinkedHashMap<>(report.details().members());
    members.put("event", text(report.refused() ? "refused" : "finished"));
    members.put("findings", findings(report.findings()));
    return object(members);
  }

  /// A finished plan includes its findings even when the compile produced no blocking finding.
  private static JsonValue planned(Event.Planned planned) {
    return object(
        Map.of(
            "event", text("finished"),
            "findings", findings(planned.findings()),
            "path", text(planned.path()),
            "plan_id", text(planned.planId())));
  }

  /// Before apply, the stream names the requested plan and server.
  private static JsonValue applying(Event.ApplyStarted started) {
    return object(
        Map.of(
            "command", text("apply"),
            "event", text("started"),
            "plan_id", text(started.planId()),
            "server", text(started.server())));
  }

  /// A completed apply has a receipt whose id and path clients can use independently.
  private static JsonValue applied(Event.Applied applied) {
    return object(
        Map.of(
            "cells", number(applied.cells()),
            "event", text("finished"),
            "path", text(applied.path()),
            "plan_id", text(applied.planId()),
            "receipt_id", text(applied.receiptId())));
  }

  /// One committed stage has its own receipt and a stage number within the plan.
  private static JsonValue stageApplied(Event.StageApplied applied) {
    return object(
        Map.of(
            "cells", number(applied.cells()),
            "event", text("stage_finished"),
            "path", text(applied.path()),
            "plan_id", text(applied.planId()),
            "receipt_id", text(applied.receiptId()),
            "stage", number(applied.stage())));
  }

  /// A dry run and the completion of a staged apply report a count without a receipt.
  private static JsonValue applySummary(String planId, long cells) {
    return object(
        Map.of("cells", number(cells), "event", text("finished"), "plan_id", text(planId)));
  }

  /// Before rollback, the receipt is the existing apply receipt.
  private static JsonValue rollingBack(Event.RollbackStarted started) {
    return object(
        Map.of(
            "command", text("rollback"),
            "event", text("started"),
            "receipt_id", text(started.receiptId()),
            "server", text(started.server())));
  }

  /// The rollback receipt is distinct from the apply receipt it undoes.
  private static JsonValue rolledBack(Event.RolledBack rolledBack) {
    return withLeft(
        rolledBack.left(),
        Map.of(
            "cells", number(rolledBack.cells()),
            "event", text("finished"),
            "path", text(rolledBack.path()),
            "receipt_id", text(rolledBack.receiptId()),
            "rolls_back", text(rolledBack.rollsBack())));
  }

  /// A stage rollback identifies both receipts and preserves the order of the cells left behind.
  private static JsonValue stageRolledBack(Event.StageRolledBack rolledBack) {
    return withLeft(
        rolledBack.left(),
        Map.of(
            "cells", number(rolledBack.cells()),
            "event", text("stage_finished"),
            "path", text(rolledBack.path()),
            "receipt_id", text(rolledBack.receiptId()),
            "rolls_back", text(rolledBack.rollsBack()),
            "stage", number(rolledBack.stage())));
  }

  /// The final staged rollback count follows the receipt events and has no receipt of its own.
  private static JsonValue stagesRolledBack(Event.StagesRolledBack rolledBack) {
    return object(
        Map.of(
            "cells", number(rolledBack.cells()),
            "event", text("finished"),
            "rolls_back", text(rolledBack.rollsBack())));
  }

  /// Checking compares a published receipt with the selected stored snapshot.
  private static JsonValue checking(Event.CheckStarted started) {
    return object(
        Map.of(
            "command", text("check"),
            "event", text("started"),
            "receipt_id", text(started.receiptId()),
            "snapshot", text(started.snapshot().digits())));
  }

  /// Verification reports a null receipt for a site with no index.
  private static JsonValue verified(Event.Verified verified) {
    return object(
        Map.of(
            "event", text("finished"),
            "files", number(verified.files()),
            "receipt", verified.receipt().<JsonValue>map(EventJson::text).orElse(JsonNull.NULL),
            "records", number(verified.records())));
  }

  /// A missing assembly offers the complete commands for each available assembly.
  private static JsonValue driftChoice(Event.DriftChoice choice) {
    return object(
        Map.of(
            "event", text("refused"),
            "reason", text(choice.reason()),
            "commands", strings(choice.commands())));
  }

  /// Include the assembly only when the command line selected one.
  private static JsonValue acceptStarted(Event.AcceptStarted started) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("command", text("index accept-drift"));
    members.put("event", text("started"));
    members.put("snapshot", text(started.snapshot().digits()));
    started.assembly().ifPresent(name -> members.put("assembly", text(name)));
    return object(members);
  }

  /// Zero retired records have no acceptance file, which the stream represents with null.
  private static JsonValue accepted(Event.Accepted accepted) {
    var result = accepted.result();
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("accepted", number(result.accepted()));
    members.put(
        "acceptance", result.acceptance().<JsonValue>map(EventJson::text).orElse(JsonNull.NULL));
    members.put("event", text(result.blocked().isEmpty() ? "finished" : "refused"));
    if (!result.blocked().isEmpty()) members.put("blocked", strings(result.blocked()));
    return object(members);
  }

  /// The start reports the selected view and image kind even if rendering later fails.
  private static JsonValue rendering(Event.RenderStarted started) {
    return object(
        Map.of(
            "command", text("render"),
            "event", text("started"),
            "image", text(started.image().text()),
            "plan_id", text(started.planId()),
            "view", text(started.view())));
  }

  /// The empty findings list distinguishes an image from a view that ended with a finding.
  private static JsonValue rendered(Event.Rendered rendered) {
    return object(
        Map.of(
            "event",
            text("finished"),
            "findings",
            findings(List.of()),
            "path",
            text(rendered.path())));
  }

  /// The output path is the one requested by the command, before building the archive.
  private static JsonValue buildingAssets(Event.AssetsStarted started) {
    return object(
        Map.of(
            "command", text("assets build"),
            "event", text("started"),
            "game", text(started.game()),
            "out", text(started.out())));
  }

  /// The archive digest lets a reader identify the exact bytes emitted by the build.
  private static JsonValue assetsBuilt(Event.Built built) {
    return object(
        Map.of(
            "entries", number(built.entries()),
            "event", text("finished"),
            "path", text(built.path()),
            "sha256", text(built.sha256())));
  }

  /// An inspection record belongs to the plan named in the request.
  private static JsonValue noted(Event.Noted noted) {
    return object(
        Map.of(
            "event",
            text("finished"),
            "path",
            text(noted.path()),
            "plan_id",
            text(noted.planId())));
  }

  /// A query start echoes the selector as written and the inclusive corners.
  private static JsonValue querying(Event.QueryStarted started) {
    return object(
        Map.of(
            "command", text("query"),
            "event", text("started"),
            "max", corner(started.max()),
            "min", corner(started.min()),
            "snapshot", text(started.snapshot().text())));
  }

  /// A standalone solve identifies the concrete element and solver before reporting progress.
  private static JsonValue solving(Event.SolveStarted started) {
    return object(
        Map.of(
            "event", text("started"),
            "command", text("solve"),
            "element", text(started.element()),
            "component", text(started.component()),
            "solver", text(started.solver())));
  }

  /// A solver may report completed work before it knows its total.
  private static JsonValue solveProgress(Event.SolveProgress progress) {
    return progress(
        progress.done(),
        progress.total().isPresent() ? number(progress.total().getAsLong()) : JsonNull.NULL);
  }

  /// Each stale solve job identifies its element and solver before the review set is complete.
  private static JsonValue staleSolveJob(Event.StaleSolveJob job) {
    return object(
        Map.of(
            "event", text("job"),
            "job", text(job.job()),
            "element", text(job.element()),
            "component", text(job.component()),
            "solver", text(job.solver())));
  }

  /// The review set retains the order in which its jobs ran. The pending elements are given only
  /// when there are some.
  private static JsonValue staleSolveFinished(Event.StaleSolveFinished finished) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("event", text("finished"));
    members.put(
        "review",
        new JsonArray(
            finished.review().stream()
                .<JsonValue>map(Event.StaleSolveFinished.Reviewed::result)
                .toList()));
    if (!finished.pending().isEmpty()) {
      var names = finished.pending().stream().map(EventJson::text).toList();
      members.put("pending", new JsonArray(names));
    }
    if (!finished.deferred().isEmpty()) {
      var waiting =
          finished.deferred().stream()
              .map(job ->
                  object(
                      Map.of("element", text(job.element()), "blockedBy", text(job.blockedBy()))))
              .toList();
      members.put("deferred", new JsonArray(waiting));
    }
    return object(members);
  }

  /// Both solve modes expose a retained result on refusal, or null when no result was saved.
  private static JsonValue staleSolveRefused(Event.StaleSolveRefused refused) {
    return solveRefused(
        staleFindings(refused.findings(), refused.alone()),
        refused.result().<JsonValue>map(value -> value).orElse(JsonNull.NULL));
  }

  private static JsonValue solveRefused(Event.SolveRefused refused) {
    return solveRefused(
        findings(refused.findings()),
        refused.result().<JsonValue>map(value -> value).orElse(JsonNull.NULL));
  }

  /// Use the same refusal shape for a single solve and a pending set.
  private static JsonValue solveRefused(JsonValue findings, JsonValue result) {
    return object(Map.of("event", text("refused"), "findings", findings, "result", result));
  }

  /// Standing travels with each pending finding because other findings can accompany it.
  private static JsonValue waitingForSolve(List<Finding> refusals) {
    return object(
        Map.of(
            "event", text("refused"),
            "reason", text("needs_solve"),
            "findings", standingFindings(refusals)));
  }

  /// The finished event of `ae component add`: the components added or replaced, as their id and
  /// new fingerprint, and the ids of those that were in the lock already, each in the order the run
  /// met them. The libraries replaced or removed are a member only when there are any, so that a
  /// run that leaves them alone writes the same bytes.
  private static JsonValue componentsMet(ComponentsAdded done) {
    var added = new ArrayList<JsonValue>();
    var unchanged = new ArrayList<JsonValue>();
    for (ComponentsAdded.Met component : done.met()) {
      switch (component) {
        case ComponentsAdded.Met.Added(var id, var fingerprint) ->
            added.add(component(id, fingerprint));
        case ComponentsAdded.Met.Replaced(var id, _, var to) ->
            added.add(component(id, to.fingerprint()));
        case ComponentsAdded.Met.Unchanged(var id) -> unchanged.add(text(id));
      }
    }
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("added", new JsonArray(added));
    members.put("event", text("finished"));
    members.put("unchanged", new JsonArray(unchanged));
    if (!done.libraries().isEmpty()) {
      members.put(
          "libraries", new JsonArray(done.libraries().stream().map(EventJson::library).toList()));
    }
    return object(members);
  }

  private static JsonValue removing(Event.ComponentRemovalStarted started) {
    return started("component remove", "ids", strings(started.ids()));
  }

  /// The finished event of `ae component remove`:the components that left the lock, as their id and
  /// fingerprint, and the paths that stay. The libraries and the elements that left with them are
  /// members only when there are any.
  private static JsonValue componentsGone(ComponentsRemoved done) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("event", text("finished"));
    members.put("left", strings(done.left()));
    members.put(
        "removed",
        new JsonArray(
            done.removed().stream()
                .map(removed -> component(removed.id(), removed.jar().fingerprint()))
                .toList()));
    if (!done.libraries().isEmpty()) {
      members.put(
          "libraries", new JsonArray(done.libraries().stream().map(EventJson::library).toList()));
    }
    if (!done.withdrawn().isEmpty()) members.put("withdrawn", strings(done.withdrawn()));
    return object(members);
  }

  private static JsonValue component(String id, String fingerprint) {
    return object(Map.of("fingerprint", text(fingerprint), "id", text(id)));
  }

  /// A library that followed its component, without `to` when the lock names none.
  private static JsonValue library(ComponentsAdded.LibraryChange change) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("from", text(change.from()));
    members.put("id", text(change.id()));
    change.to().ifPresent(to -> members.put("to", text(to)));
    return object(members);
  }

  /// The finished event of `ae info`: the game, mod and protocol, and each dimension with its id,
  /// lowest y and height.
  private static JsonValue informed(ServerInfo info) {
    var dimensions = new ArrayList<JsonValue>();
    for (ServerInfo.Dimension dimension : info.dimensions()) {
      dimensions.add(
          object(
              Map.of(
                  "height", number(dimension.height()),
                  "id", text(dimension.id()),
                  "min_y", number(dimension.minY()))));
    }

    return object(
        Map.of(
            "dimensions", new JsonArray(dimensions),
            "event", text("finished"),
            "game", text(info.game()),
            "mod", text(info.mod()),
            "protocol", text(info.protocol())));
  }

  /// The finished event of `ae query`: the palette of contents and the runs that point into it.
  private static JsonValue queried(Queried answer) {
    var palette = new ArrayList<JsonValue>();
    for (Queried.Content content : answer.palette()) {
      var members = state(content.block(), content.properties());
      content.payload().ifPresent(payload -> members.put("payload", text(payload)));
      palette.add(object(members));
    }

    var runs = new ArrayList<JsonValue>();
    for (Queried.Run run : answer.runs()) {
      runs.add(
          object(
              Map.of(
                  "content",
                  run.content().isPresent() ? number(run.content().getAsInt()) : JsonNull.NULL,
                  "from",
                  cell(run.fromX(), run.y(), run.z()),
                  "to",
                  cell(run.toX(), run.y(), run.z()))));
    }

    return object(
        Map.of(
            "cells", number(answer.cells()),
            "dimension", text(answer.dimension()),
            "event", text("finished"),
            "palette", new JsonArray(palette),
            "runs", new JsonArray(runs),
            "snapshot", text(answer.snapshot()),
            "tick", number(answer.tick()),
            "unknown", number(answer.unknown())));
  }

  /// A corner of a box as `[x, y, z]`.
  private static JsonValue corner(BoxQuery.Corner corner) {
    return cell(corner.x(), corner.y(), corner.z());
  }

  private static JsonValue cell(long x, long y, long z) {
    return new JsonArray(List.of(number(x), number(y), number(z)));
  }

  /// The finished event of `ae explain`: the members of the catalog entry and its code.
  private static JsonValue explained(Catalog.Entry entry) {
    return object(
        Map.ofEntries(
            Map.entry("causes", strings(entry.causes())),
            Map.entry("code", text(entry.code())),
            Map.entry("downgradable", entry.downgradable() ? JsonBoolean.TRUE : JsonBoolean.FALSE),
            Map.entry("event", text("finished")),
            Map.entry("example", text(entry.example())),
            Map.entry("explanation", text(entry.explanation())),
            Map.entry("message", text(entry.message())),
            Map.entry("name", text(entry.name())),
            Map.entry("owner", text(entry.owner())),
            Map.entry("remedy", text(entry.remedy())),
            Map.entry("severity", text(entry.severity()))));
  }

  /// The finished event of `ae check`, whose members are those of its verdict.
  private static JsonObject checked(Event.Checked checked) {
    var verdict = checkVerdict(checked);
    if (checked.result().shared().isEmpty()) return verdict;
    var shared = checked.result().shared().orElseThrow();
    var members = new LinkedHashMap<>(verdict.members());
    members.put("assembly", text(shared.assembly()));
    if (shared.stage().isPresent()) members.put("stage", number(shared.stage().getAsInt()));
    members.put(
        "foreign_cells",
        new JsonArray(
            shared.foreignCells().stream()
                .<JsonValue>map(cell -> {
                  var at = cell.at();
                  return object(
                      Map.of(
                          "at",
                          new JsonArray(List.of(number(at.x()), number(at.y()), number(at.z()))),
                          "assemblies",
                          strings(cell.assemblies())));
                })
                .toList()));
    return new JsonObject(members);
  }

  /// The second event form always carries the complete report shape, even for an unchecked build.
  static JsonObject checkedSecond(Event.Checked checked) {
    var members = new LinkedHashMap<>(checked(checked).members());
    var groups = new ArrayList<JsonValue>();
    var cells = new ArrayList<JsonValue>();
    long groupsOmitted = 0;
    long cellsOmitted = 0;
    var changes = Verification.GameChanges.NONE;
    switch (checked.verdict()) {
      case Verification.Differs differs -> {
        for (var group : differs.groups()) {
          var fields = difference(group.difference());
          var first = group.first();
          fields.put("first", cell(first.x(), first.y(), first.z()));
          fields.put("count", number(group.count()));
          groups.add(object(fields));
        }
        for (var sample : differs.cells()) {
          var fields = difference(sample.difference());
          var at = sample.at();
          fields.put("at", cell(at.x(), at.y(), at.z()));
          cells.add(object(fields));
        }
        groupsOmitted = differs.groupsOmitted();
        cellsOmitted = differs.cellsOmitted();
        changes = differs.gameChanges();
      }
      case Verification.Landed landed -> changes = landed.gameChanges();
      case Verification.Floating floating -> changes = floating.gameChanges();
      case Verification.NotChecked _ -> {}
    }
    members.put("groups", new JsonArray(groups));
    members.put("cells", new JsonArray(cells));
    members.put("groups_omitted", number(groupsOmitted));
    members.put("cells_omitted", number(cellsOmitted));
    members.put(
        "game_changes",
        object(Map.of("leaves", number(changes.leaves()), "soil", number(changes.soil()))));
    return new JsonObject(members);
  }

  /// The members shared by each reported group and cell.
  private static Map<String, JsonValue> difference(Verification.Difference difference) {
    var members = new LinkedHashMap<String, JsonValue>();
    var expected = difference.expected();
    var found = difference.found();
    members.put("expected", object(state(expected.block(), expected.properties())));
    members.put("found", object(state(found.block(), found.properties())));
    if (difference.dataDiffers()) members.put("data_differs", JsonBoolean.TRUE);
    return members;
  }

  /// The block and its properties, without block entity data.
  private static Map<String, JsonValue> state(String block, Map<String, String> values) {
    var properties = new LinkedHashMap<String, JsonValue>();
    values.forEach((name, value) -> properties.put(name, text(value)));
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("block", text(block));
    members.put("properties", object(properties));
    return members;
  }

  /// Keep the verdict fields common to ordinary and shared checks.
  private static JsonObject checkVerdict(Event.Checked checked) {
    JsonValue receipt = text(checked.receiptId());
    return switch (checked.verdict()) {
      case Verification.Landed landed -> {
        var members =
            new LinkedHashMap<String, JsonValue>(
                Map.of(
                    "event", text("finished"),
                    "not_checked", strings(landed.notChecked()),
                    "plan_id", text(landed.planId()),
                    "receipt_id", receipt,
                    "verdict", text("landed")));
        landed
            .claims()
            .ifPresent(claims -> {
              members.put("cells_claimed", number(claims.claimed()));
              members.put("cells_judged", number(claims.judged()));
            });
        yield new JsonObject(members);
      }
      case Verification.Differs differs ->
          new JsonObject(
              Map.of(
                  "cells_differing", number(differs.cellsDiffering()),
                  "event", text("finished"),
                  "plan_id", text(differs.planId()),
                  "receipt_id", receipt,
                  "verdict", text("differs")));
      case Verification.Floating floating ->
          new JsonObject(
              Map.of(
                  "event", text("finished"),
                  "physical_findings", number(floating.physicalFindings()),
                  "plan_id", text(floating.planId()),
                  "receipt_id", receipt,
                  "verdict", text("differs")));
      case Verification.NotChecked notChecked ->
          new JsonObject(
              Map.of(
                  "event", text("finished"),
                  "findings", findings(notChecked.findings()),
                  "receipt_id", receipt,
                  "verdict", text("not_checked")));
    };
  }

  /// The finished event of `ae index diff`, whose members are those of its verdict.
  private static JsonValue diffed(DiffOutcome verdict) {
    return switch (verdict) {
      case DiffOutcome.Agrees agrees ->
          object(
              Map.of(
                  "event", text("finished"),
                  "read", number(agrees.read()),
                  "verdict", text("agrees")));
      case DiffOutcome.Drifted drifted -> drifted(drifted);
      case DiffOutcome.NotChecked notChecked ->
          object(
              Map.of(
                  "event", text("finished"),
                  "findings", findings(List.of(notChecked.finding())),
                  "verdict", text("not_checked")));
    };
  }

  /// Preserve the aggregate verdict and add the individual records for shared worlds.
  private static JsonValue drifted(DiffOutcome.Drifted drifted) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("drifted", number(drifted.drifted()));
    members.put("event", text("finished"));
    members.put("read", number(drifted.read()));
    members.put("receipts", strings(drifted.receipts()));
    members.put("unread", number(drifted.unread()));
    members.put("verdict", text("drifted"));
    if (!drifted.records().isEmpty()) {
      members.put(
          "records", new JsonArray(drifted.records().stream().map(EventJson::cell).toList()));
    }
    return object(members);
  }

  /// A position alone cannot identify a cell in a world with several dimensions.
  private static JsonValue cell(DiffOutcome.Cell cell) {
    return object(
        Map.of(
            "assembly", text(cell.assembly()),
            "contributors", strings(cell.contributors()),
            "dimension", text(cell.dimension()),
            "x", number(cell.x()),
            "y", number(cell.y()),
            "z", number(cell.z())));
  }

  /// A file prune removed, by the kind of file and its digest.
  private static JsonValue file(Pruned.File file) {
    return object(
        Map.of(
            "digest",
            text(file.digest()),
            "kind",
            text(file.kind().name().toLowerCase(Locale.ROOT))));
  }

  private static JsonValue findings(List<Finding> findings) {
    return new JsonArray(findings.stream().map(EventJson::finding).toList());
  }

  /// The findings a run of every pending solve refuses with, the commands of a choice it cannot
  /// make as the steps of the finding that says so. `ae/job/pending` gives the same.
  static JsonValue staleFindings(List<Finding> findings, List<StaleSchedule.Alone> alone) {
    var written = new ArrayList<JsonValue>();
    for (Finding finding : findings) {
      var members = members(finding);
      if (finding.cause() == Cause.AMBIGUOUS_SOLVER && !alone.isEmpty()) {
        var steps =
            alone.stream()
                .<JsonValue>map(step ->
                    object(Map.of("example", text(step.command()), "text", text(step.text()))))
                .toList();
        members.put("steps", new JsonArray(steps));
      }
      written.add(object(members));
    }
    return new JsonArray(written);
  }

  private static JsonValue findingEvent(String kind, List<Finding> findings) {
    return object(Map.of("event", text(kind), "findings", findings(findings)));
  }

  /// The shared reader supplies the exact causes and the latest reversible change.
  private static JsonValue sharedRollbackBlocked(RollbackOutcome.SharedBlocked blocked) {
    var blockers = new ArrayList<JsonValue>();
    for (var blocker : blocked.blockers()) {
      var at =
          new JsonArray(List.of(number(blocker.x()), number(blocker.y()), number(blocker.z())));
      blockers.add(
          object(
              Map.of(
                  "receipt_id", text(blocker.receiptId()),
                  "assembly", text(blocker.assembly()),
                  "dimension", text(blocker.dimension()),
                  "at", at,
                  "cause", text(blocker.cause()),
                  "owners", strings(List.of()),
                  "retained", blocker.retained() ? JsonBoolean.TRUE : JsonBoolean.FALSE)));
    }
    var finding =
        object(
            Map.of(
                "code", text("AE4408"),
                "cause", text("blocked_undo"),
                "message", text(blocked.message())));
    return object(
        Map.of(
            "event",
            text("refused"),
            "findings",
            new JsonArray(List.of(finding)),
            "blockers",
            new JsonArray(blockers),
            "undo_first",
            blocked.undoFirst().map(EventJson::text).orElse(JsonNull.NULL)));
  }

  /// One refusal event carries all dependencies and the latest receipt that must be undone first.
  private static JsonValue rollbackBlocked(RollbackOutcome.Declined declined) {
    var blockers = new ArrayList<JsonValue>();
    for (var blocker : declined.blockers()) {
      var at =
          new JsonArray(List.of(number(blocker.x()), number(blocker.y()), number(blocker.z())));
      blockers.add(
          object(
              Map.of(
                  "receipt_id", text(blocker.receiptId()),
                  "assembly", text(blocker.assembly()),
                  "dimension", text(blocker.dimension()),
                  "at", at,
                  "cause", text(blocker.reason().name().toLowerCase(Locale.ROOT)),
                  "owners", strings(blocker.owners()),
                  "retained", blocker.retained() ? JsonBoolean.TRUE : JsonBoolean.FALSE)));
    }
    return object(
        Map.of(
            "event", text("refused"),
            "findings", findings(declined.findings()),
            "blockers", new JsonArray(blockers),
            "undo_first", declined.undoFirst().map(EventJson::text).orElse(JsonNull.NULL)));
  }

  /// The findings as [#findings] writes them, each that waits for a solve also with its standing.
  private static JsonValue standingFindings(List<Finding> findings) {
    var written = new ArrayList<JsonValue>();
    for (Finding finding : findings) {
      Map<String, JsonValue> members = members(finding);
      if (finding.pending()) {
        members.put("standing", text(Finding.Standing.PENDING.text()));
      }
      written.add(object(members));
    }
    return new JsonArray(written);
  }

  /// A finding with its code, cause, message and place, the name its message holds, if any, and its
  /// cells, with the count of those it leaves out, if it has any.
  static JsonValue finding(Finding finding) {
    return object(members(finding));
  }

  /// The members [#finding] writes, in a map the caller may add to.
  private static Map<String, JsonValue> members(Finding finding) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("cause", text(finding.cause().text()));
    members.put("code", text(finding.code().text()));
    members.put("message", text(finding.message()));

    putPlace(members, finding.place());
    if (finding instanceof Finding.Named named) {
      members.put("name", text(named.name()));
    }

    putCells(members, finding.cells());
    return members;
  }

  /// The members that say where the finding is: a whole file's path, or a position's column, line
  /// and path.
  private static void putPlace(Map<String, JsonValue> members, Place place) {
    switch (place) {
      case Place.None _ -> {}
      case Place.WholeFile file -> members.put("path", text(file.path()));
      case Place.Position at -> {
        members.put("column", number(at.column()));
        members.put("line", number(at.line()));
        members.put("path", text(at.path()));
      }
    }
  }

  /// The listed cells as `[x, y, z]` triples in the order the finding holds them, and the count
  /// left out, each only when there is something to say.
  private static void putCells(Map<String, JsonValue> members, FindingCells cells) {
    if (cells.any()) {
      var listed = cells.listed().stream().map(EventJson::cell).toList();
      members.put("cells", new JsonArray(listed));
    }
    if (cells.omitted() > 0) {
      members.put("cells_omitted", number(cells.omitted()));
    }
  }

  private static JsonValue cell(FindingCells.Cell at) {
    return new JsonArray(List.of(number(at.x()), number(at.y()), number(at.z())));
  }

  /// A fault with its kind and the parts the fault line also prints.
  private static JsonValue fault(Event.Fault fault) {
    return switch (fault) {
      case Event.Fault.Engine engine ->
          object(
              Map.of(
                  "invariant", text(engine.invariant()),
                  "kind", text("engine"),
                  "message", text(engine.message())));
      case Event.Fault.Io io ->
          object(
              Map.of(
                  "kind", text("io"),
                  "message", text(io.message()),
                  "path", text(io.path())));
    };
  }

  private static JsonValue object(Map<String, JsonValue> members) {
    return new JsonObject(members);
  }

  /// A box of chunks as the sync protocol writes it.
  private static JsonValue box(Region region) {
    return object(
        Map.of(
            "count_x", number(region.countX()),
            "count_z", number(region.countZ()),
            "cx", number(region.cx()),
            "cz", number(region.cz())));
  }

  /// The members of a rollback event, with `left` when the rollback left a cell.
  private static JsonValue withLeft(
      List<RollbackOutcome.LeftCell> left, Map<String, JsonValue> members) {
    if (left.isEmpty()) {
      return object(members);
    }

    var cells = new ArrayList<JsonValue>(left.size());
    for (RollbackOutcome.LeftCell cell : left) {
      var at = new JsonArray(List.of(number(cell.x()), number(cell.y()), number(cell.z())));
      cells.add(object(Map.of("at", at, "cause", text(cell.cause().text()))));
    }

    var all = new LinkedHashMap<>(members);
    all.put("left", new JsonArray(cells));
    return object(all);
  }

  private static JsonValue text(String value) {
    return new JsonString(value);
  }

  private static JsonValue strings(List<String> values) {
    return new JsonArray(values.stream().map(EventJson::text).toList());
  }

  private static JsonValue number(long value) {
    return new JsonInteger(value);
  }
}
