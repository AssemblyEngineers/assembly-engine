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
import org.assemblyengine.engine.core.BoxQuery;
import org.assemblyengine.engine.core.ComponentsAdded;
import org.assemblyengine.engine.core.DiffOutcome;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.Pruned;
import org.assemblyengine.engine.core.Queried;
import org.assemblyengine.engine.core.Region;
import org.assemblyengine.engine.core.RollbackOutcome;
import org.assemblyengine.engine.core.ServerInfo;
import org.assemblyengine.engine.core.Verification;

/// The JSON form of an event, which `--json` writes one per line and the text rendering is drawn
/// from. Every event has an `event` member naming its kind: `started`, `progress`, `finished`,
/// `stage_finished`, `refused` or `failed`. A `JsonObject` keeps its members in code point order of
/// their keys, so the order they are listed in here carries no meaning.
///
/// The writers are grouped by the command whose event they write, in the order of [Event]. `of`
/// writes each event that a few members make. The finished events of `ae check` and `ae index diff`
/// vary by verdict and each have a method of their own below it.
final class EventJson {
  private EventJson() {}

  /// The event as a JSON value.
  static JsonValue of(Event event) {
    return switch (event) {
      // ae fmt
      case Event.Started started ->
          object(
              Map.of(
                  "command", text("fmt"),
                  "event", text("started"),
                  "mode", text(started.mode().name().toLowerCase(Locale.ROOT))));
      case Event.Progress progress ->
          object(
              Map.of(
                  "done", number(progress.done()),
                  "event", text("progress"),
                  "total", number(progress.total())));
      case Event.Finished finished ->
          object(
              Map.of(
                  "event", text("finished"),
                  "files", number(finished.files()),
                  "rewritten",
                      new JsonArray(finished.rewritten().stream().map(EventJson::text).toList())));
      // ae fix
      case Event.FixStarted _ -> object(Map.of("command", text("fix"), "event", text("started")));
      case Event.FixFinished finished ->
          object(
              Map.of(
                  "event", text("finished"),
                  "files", number(finished.files()),
                  "fixed", number(finished.fixed()),
                  "rewritten",
                      new JsonArray(finished.rewritten().stream().map(EventJson::text).toList())));
      // ae fetch
      case Event.FetchStarted started ->
          object(
              Map.of(
                  "command", text("fetch " + started.kind()),
                  "event", text("started"),
                  "server", text(started.server())));
      case Event.FetchProgress progress ->
          object(
              Map.of(
                  "box", box(progress.tile()),
                  "done", number(progress.done()),
                  "event", text("progress"),
                  "path", text(progress.path()),
                  "reused", progress.reused() ? JsonBoolean.TRUE : JsonBoolean.FALSE,
                  "total", number(progress.total())));
      case Event.Stored stored ->
          object(Map.of("event", text("finished"), "path", text(stored.path())));
      // ae prune snapshots
      case Event.PruneStarted started ->
          object(
              Map.of(
                  "abandon_fetches",
                  started.request().abandonFetches() ? JsonBoolean.TRUE : JsonBoolean.FALSE,
                  "command",
                  text("prune snapshots"),
                  "dry_run",
                  started.request().dryRun() ? JsonBoolean.TRUE : JsonBoolean.FALSE,
                  "event",
                  text("started"),
                  "keep",
                  new JsonArray(
                      started.request().keep().stream()
                          .map(keep -> text(keep.digits()))
                          .toList())));
      case Event.SnapshotsPruned pruned ->
          object(
              Map.of(
                  "dry_run",
                  pruned.pruned().dryRun() ? JsonBoolean.TRUE : JsonBoolean.FALSE,
                  "event",
                  text("finished"),
                  "files",
                  new JsonArray(pruned.pruned().files().stream().map(EventJson::file).toList())));
      // ae prune scene
      case Event.ScenePruneStarted _ ->
          object(Map.of("command", text("prune scene"), "event", text("started")));
      case Event.SceneFilesPruned pruned ->
          object(
              Map.of(
                  "dry_run",
                  pruned.pruned().dryRun() ? JsonBoolean.TRUE : JsonBoolean.FALSE,
                  "event",
                  text("finished"),
                  "paths",
                  new JsonArray(pruned.pruned().paths().stream().map(EventJson::text).toList())));
      // ae plan
      case Event.PlanStarted started ->
          object(
              Map.of(
                  "command", text("plan"),
                  "event", text("started"),
                  "registry", text(started.registry().digits()),
                  "snapshot", text(started.snapshot().digits())));
      case Event.Planned planned ->
          object(
              Map.of(
                  "event", text("finished"),
                  "findings", findings(planned.findings()),
                  "path", text(planned.path()),
                  "plan_id", text(planned.planId())));
      // ae apply
      case Event.ApplyStarted started ->
          object(
              Map.of(
                  "command", text("apply"),
                  "event", text("started"),
                  "plan_id", text(started.planId()),
                  "server", text(started.server())));
      case Event.Warned warned ->
          object(Map.of("event", text("warned"), "findings", findings(warned.findings())));
      case Event.Applied applied ->
          object(
              Map.of(
                  "cells", number(applied.cells()),
                  "event", text("finished"),
                  "path", text(applied.path()),
                  "plan_id", text(applied.planId()),
                  "receipt_id", text(applied.receiptId())));
      case Event.StageApplied applied ->
          object(
              Map.of(
                  "cells", number(applied.cells()),
                  "event", text("stage_finished"),
                  "path", text(applied.path()),
                  "plan_id", text(applied.planId()),
                  "receipt_id", text(applied.receiptId()),
                  "stage", number(applied.stage())));
      case Event.StagesApplied applied ->
          object(
              Map.of(
                  "cells", number(applied.cells()),
                  "event", text("finished"),
                  "plan_id", text(applied.planId())));
      case Event.Rehearsed rehearsed ->
          object(
              Map.of(
                  "cells", number(rehearsed.cells()),
                  "event", text("finished"),
                  "plan_id", text(rehearsed.planId())));
      // ae rollback
      case Event.RollbackStarted started ->
          object(
              Map.of(
                  "command", text("rollback"),
                  "event", text("started"),
                  "receipt_id", text(started.receiptId()),
                  "server", text(started.server())));
      case Event.RolledBack rolledBack ->
          withLeft(
              rolledBack.left(),
              Map.of(
                  "cells", number(rolledBack.cells()),
                  "event", text("finished"),
                  "path", text(rolledBack.path()),
                  "receipt_id", text(rolledBack.receiptId()),
                  "rolls_back", text(rolledBack.rollsBack())));
      case Event.StageRolledBack rolledBack ->
          withLeft(
              rolledBack.left(),
              Map.of(
                  "cells", number(rolledBack.cells()),
                  "event", text("stage_finished"),
                  "path", text(rolledBack.path()),
                  "receipt_id", text(rolledBack.receiptId()),
                  "rolls_back", text(rolledBack.rollsBack()),
                  "stage", number(rolledBack.stage())));
      case Event.StagesRolledBack rolledBack ->
          object(
              Map.of(
                  "cells", number(rolledBack.cells()),
                  "event", text("finished"),
                  "rolls_back", text(rolledBack.rollsBack())));
      // ae check
      case Event.CheckStarted started ->
          object(
              Map.of(
                  "command", text("check"),
                  "event", text("started"),
                  "receipt_id", text(started.receiptId()),
                  "snapshot", text(started.snapshot().digits())));
      case Event.Checked checked -> checked(checked);
      // ae index
      case Event.VerifyStarted _ ->
          object(Map.of("command", text("index verify"), "event", text("started")));
      case Event.Verified verified ->
          object(
              Map.of(
                  "event",
                  text("finished"),
                  "files",
                  number(verified.files()),
                  "receipt",
                  verified.receipt().<JsonValue>map(EventJson::text).orElse(JsonNull.NULL),
                  "records",
                  number(verified.records())));
      case Event.DiffStarted started ->
          object(
              Map.of(
                  "command", text("index diff"),
                  "event", text("started"),
                  "snapshot", text(started.snapshot().digits())));
      case Event.Diffed diffed -> diffed(diffed.verdict());
      case Event.AcceptStarted started ->
          object(
              Map.of(
                  "command", text("index accept-drift"),
                  "event", text("started"),
                  "snapshot", text(started.snapshot().digits())));
      case Event.Accepted accepted ->
          object(
              Map.of(
                  "accepted",
                  number(accepted.accepted()),
                  "acceptance",
                  accepted.acceptance().<JsonValue>map(EventJson::text).orElse(JsonNull.NULL),
                  "event",
                  text("finished")));
      // ae render
      case Event.RenderStarted started ->
          object(
              Map.of(
                  "command", text("render"),
                  "event", text("started"),
                  "image", text(started.image().text()),
                  "plan_id", text(started.planId()),
                  "view", text(started.view())));
      case Event.Rendered rendered ->
          object(
              Map.of(
                  "event", text("finished"),
                  "findings", findings(List.of()),
                  "path", text(rendered.path())));
      // ae assets build
      case Event.AssetsStarted started ->
          object(
              Map.of(
                  "command", text("assets build"),
                  "event", text("started"),
                  "game", text(started.game()),
                  "out", text(started.out())));
      case Event.Built built ->
          object(
              Map.of(
                  "entries", number(built.entries()),
                  "event", text("finished"),
                  "path", text(built.path()),
                  "sha256", text(built.sha256())));
      // ae info
      case Event.InfoStarted started ->
          object(
              Map.of(
                  "command", text("info"),
                  "event", text("started"),
                  "server", text(started.server())));
      case Event.Informed informed -> informed(informed.info());
      // ae query
      case Event.QueryStarted started ->
          object(
              Map.of(
                  "command", text("query"),
                  "event", text("started"),
                  "max", corner(started.max()),
                  "min", corner(started.min()),
                  "snapshot", text(started.snapshot().text())));
      case Event.QueryAnswered answered -> queried(answered.answer());
      // ae receipt note
      case Event.NoteStarted started ->
          object(
              Map.of(
                  "command", text("receipt note"),
                  "event", text("started"),
                  "plan_id", text(started.planId())));
      case Event.Noted noted ->
          object(
              Map.of(
                  "event", text("finished"),
                  "path", text(noted.path()),
                  "plan_id", text(noted.planId())));
      // ae explain
      case Event.ExplainStarted started ->
          object(
              Map.of(
                  "code", text(started.code()),
                  "command", text("explain"),
                  "event", text("started")));
      case Event.Explained explained -> explained(explained.entry());
      // ae component add
      case Event.ComponentStarted started ->
          object(
              Map.of(
                  "command", text("component add"),
                  "event", text("started"),
                  "id", text(started.id())));
      case Event.ComponentFilesStarted started ->
          object(
              Map.of(
                  "command",
                  text("component add"),
                  "event",
                  text("started"),
                  "files",
                  new JsonArray(started.files().stream().map(EventJson::text).toList())));
      case Event.ComponentsMet met -> componentsMet(met.met());
      case Event.SolveStarted started ->
          object(
              Map.of(
                  "event", text("started"),
                  "command", text("solve"),
                  "element", text(started.element()),
                  "component", text(started.component()),
                  "solver", text(started.solver())));
      case Event.SolveProgress progress ->
          object(
              Map.of(
                  "event", text("progress"),
                  "done", number(progress.done()),
                  "total",
                      progress.total().isPresent()
                          ? number(progress.total().getAsLong())
                          : JsonNull.NULL));
      case Event.SolveFinished finished ->
          object(Map.of("event", text("finished"), "result", finished.result()));
      case Event.SolveRefused refused ->
          object(
              Map.of(
                  "event", text("refused"),
                  "findings", findings(refused.findings()),
                  "result", refused.result().<JsonValue>map(value -> value).orElse(JsonNull.NULL)));
      case Event.StaleSolveStarted _ ->
          object(
              Map.of(
                  "event", text("started"), "command", text("solve"), "stale", JsonBoolean.TRUE));
      case Event.StaleSolveJob job ->
          object(
              Map.of(
                  "event", text("job"),
                  "job", text(job.job()),
                  "element", text(job.element()),
                  "component", text(job.component()),
                  "solver", text(job.solver())));
      case Event.StaleSolveFinished finished ->
          object(
              Map.of(
                  "event",
                  text("finished"),
                  "review",
                  new JsonArray(
                      finished.review().stream()
                          .<JsonValue>map(Event.StaleSolveFinished.Reviewed::result)
                          .toList())));
      case Event.StaleSolveRefused refused ->
          object(
              Map.of(
                  "event", text("refused"),
                  "findings", findings(refused.findings()),
                  "result", refused.result().<JsonValue>map(value -> value).orElse(JsonNull.NULL)));
      // A view without an image, a refusal and a failure
      case Event.ViewFailed failed ->
          object(
              Map.of("event", text("finished"), "findings", findings(List.of(failed.finding()))));
      case Event.Refused refused ->
          object(Map.of("event", text("refused"), "findings", findings(refused.findings())));
      case Event.WaitingForSolve waiting ->
          object(
              Map.of(
                  "event", text("refused"),
                  "reason", text("needs_solve"),
                  "findings", standingFindings(waiting.findings())));
      case Event.Failed failed ->
          object(Map.of("event", text("failed"), "fault", fault(failed.fault())));
    };
  }

  /// The finished event of `ae component add`: the components added, as their id and fingerprint,
  /// and the ids of those that were in the lock already, each in the order the run met them.
  private static JsonValue componentsMet(List<ComponentsAdded.Met> met) {
    var added = new ArrayList<JsonValue>();
    var unchanged = new ArrayList<JsonValue>();
    for (ComponentsAdded.Met component : met) {
      switch (component) {
        case ComponentsAdded.Met.Added(var id, var fingerprint) ->
            added.add(object(Map.of("fingerprint", text(fingerprint), "id", text(id))));
        case ComponentsAdded.Met.Unchanged(var id) -> unchanged.add(text(id));
      }
    }
    return object(
        Map.of(
            "added", new JsonArray(added),
            "event", text("finished"),
            "unchanged", new JsonArray(unchanged)));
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
      var members = new LinkedHashMap<String, JsonValue>();
      members.put("block", text(content.block()));
      var properties = new LinkedHashMap<String, JsonValue>();
      content.properties().forEach((name, value) -> properties.put(name, text(value)));
      members.put("properties", object(properties));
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
            Map.entry(
                "causes", new JsonArray(entry.causes().stream().map(EventJson::text).toList())),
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
  private static JsonValue checked(Event.Checked checked) {
    JsonValue receipt = text(checked.receiptId());
    return switch (checked.verdict()) {
      case Verification.Landed landed -> {
        var members =
            new LinkedHashMap<String, JsonValue>(
                Map.of(
                    "event", text("finished"),
                    "not_checked",
                        new JsonArray(landed.notChecked().stream().map(EventJson::text).toList()),
                    "plan_id", text(landed.planId()),
                    "receipt_id", receipt,
                    "verdict", text("landed")));
        landed
            .claims()
            .ifPresent(claims -> {
              members.put("cells_claimed", number(claims.claimed()));
              members.put("cells_judged", number(claims.judged()));
            });
        yield object(members);
      }
      case Verification.Differs differs ->
          object(
              Map.of(
                  "cells_differing", number(differs.cellsDiffering()),
                  "event", text("finished"),
                  "plan_id", text(differs.planId()),
                  "receipt_id", receipt,
                  "verdict", text("differs")));
      case Verification.Floating floating ->
          object(
              Map.of(
                  "event", text("finished"),
                  "physical_findings", number(floating.physicalFindings()),
                  "plan_id", text(floating.planId()),
                  "receipt_id", receipt,
                  "verdict", text("differs")));
      case Verification.NotChecked notChecked ->
          object(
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
      case DiffOutcome.Drifted drifted ->
          object(
              Map.of(
                  "drifted", number(drifted.drifted()),
                  "event", text("finished"),
                  "read", number(drifted.read()),
                  "receipts",
                      new JsonArray(drifted.receipts().stream().map(EventJson::text).toList()),
                  "unread", number(drifted.unread()),
                  "verdict", text("drifted")));
      case DiffOutcome.NotChecked notChecked ->
          object(
              Map.of(
                  "event", text("finished"),
                  "findings", findings(List.of(notChecked.finding())),
                  "verdict", text("not_checked")));
    };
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
  private static JsonValue finding(Finding finding) {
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

  private static JsonValue number(long value) {
    return new JsonInteger(value);
  }
}
