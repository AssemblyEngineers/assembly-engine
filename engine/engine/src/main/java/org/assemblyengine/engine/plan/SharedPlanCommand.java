package org.assemblyengine.engine.plan;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.FindingText;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.SharedPlanReport;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.SharedPlanning.Proposal;
import org.assemblyengine.engine.plan.SharedPlanning.Review;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Result;
import org.assemblyengine.engine.plan.cells.ClaimPlan;
import org.assemblyengine.engine.plan.compose.ConfirmCell;
import org.assemblyengine.engine.plan.compose.ConflictCell;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.schema.Contents;
import org.assemblyengine.engine.schema.PositionJson;
import org.assemblyengine.engine.store.SnapshotCache;

/// Render only the comparison that supplied the prospective or published plan.
public final class SharedPlanCommand {
  private SharedPlanCommand() {}

  /// Require a real, opted-in assembly even for a preview.
  public static SharedPlanReport run(
      WorldView selected,
      DigestPrefix snapshot,
      DigestPrefix registry,
      OptionalInt stage,
      boolean preview,
      Runnable beforeWrite)
      throws EngineIoException {
    if (!(selected instanceof OpenedWorld opened)
        || !opened.features().contains(WorldFormat.SHARED_CLAIMS)) {
      throw new IllegalArgumentException("Expected an assembly in a shared world.");
    }
    var planner =
        new Planner(opened, EngineBuild.current(), new ComponentRegistry.Session(), new SnapshotCache());
    try {
      var response =
          preview
              ? SharedPlanning.preview(planner, snapshot, registry, stage)
              : SharedPlanning.publish(planner, snapshot, registry, stage, beforeWrite);
      return switch (response) {
        case SharedPlanning.Preview(var id, var findings, var review) ->
            report(id, Optional.empty(), findings, review);
        case SharedPlanning.Published(var plan, var review) ->
            report(plan.planId(), Optional.of(plan.path()), plan.findings(), review);
        case SharedPlanning.Refused refused -> refusal(refused);
        case SharedPlanning.Checked _ -> throw new IllegalStateException("Expected a new plan.");
      };
    } catch (EngineIoException failure) {
      throw failure;
    } catch (IOException failure) {
      throw new EngineIoException(".ae-world", "planning the assembly", failure);
    }
  }

  /// A refusal has no prospective ID, path to a new plan or permission to apply.
  private static SharedPlanReport refusal(SharedPlanning.Refused refusal) {
    var fields = new LinkedHashMap<String, JsonValue>();
    fields.put("message", new JsonString(refusal.message()));
    var path = refusal.path();
    if (path.isEmpty() && !refusal.findings().isEmpty()) {
      path = switch (refusal.findings().getFirst().place()) {
        case Place.Position position -> Optional.of(position.path());
        case Place.WholeFile file -> Optional.of(file.path());
        case Place.None _ -> Optional.empty();
      };
    }
    path.ifPresent(value -> fields.put("path", new JsonString(value)));
    return new SharedPlanReport(
        true, refusal.findings(), new JsonObject(fields), FindingText.printable(refusal.message()) + "\n");
  }

  private static SharedPlanReport report(
      String id, Optional<String> path, List<Finding> findings, Review review) {
    var fields = new LinkedHashMap<String, JsonValue>();
    fields.put("plan_id", new JsonString(id));
    fields.put("review", data(review));
    fields.put("next", new JsonString(review.next()));
    path.ifPresentOrElse(
        value -> fields.put("path", new JsonString(value)),
        () -> fields.put("preview", JsonBoolean.TRUE));
    return new SharedPlanReport(false, findings, new JsonObject(fields), text(id, path, review));
  }

  private static JsonObject data(Review review) {
    var takeOuts = new LinkedHashMap<String, JsonValue>();
    review.takeOuts().forEach((name, count) -> takeOuts.put(name, new JsonInteger(count)));
    return new JsonObject(
        Map.of(
            "dimension", new JsonString(review.dimension()),
            "blocking", flag(review.blocking()),
            "findings", new JsonArray(review.findings().stream().map(SharedPlanCommand::finding).toList()),
            "unplanned_assemblies", names(review.unplannedAssemblies()),
            "take_outs", new JsonObject(takeOuts),
            "cells", new JsonArray(review.cells().stream().map(SharedPlanCommand::cell).toList()),
            "proposals", new JsonArray(review.proposals().stream().map(SharedPlanCommand::proposal).toList())));
  }

  private static JsonValue finding(ClaimPlan.Finding finding) {
    return new JsonObject(
        Map.of(
            "code", new JsonString(finding.code()),
            "at", PositionJson.write(finding.at()),
            "element", new JsonString(finding.element()),
            "message", new JsonString(finding.message()),
            "blocking", flag(finding.blocking())));
  }

  private static JsonValue cell(PlanCell cell) {
    var fields = new LinkedHashMap<String, JsonValue>();
    fields.put("at", PositionJson.write(cell.at()));
    cell.owned().ifPresent(owner -> fields.put("element", new JsonString(owner.element())));
    switch (cell) {
      case WriteCell write -> {
        fields.put("action", new JsonString("write"));
        fields.put("from", Contents.write(write.from()));
        fields.put("to", Contents.write(write.to()));
        fields.put("co_owners", names(write.coOwners()));
      }
      case ConfirmCell confirm -> {
        fields.put("action", new JsonString("confirm"));
        fields.put("from", Contents.write(confirm.from()));
      }
      case ConflictCell conflict -> {
        fields.put("action", new JsonString("conflict"));
        fields.put("elements", names(conflict.elements()));
      }
    }
    return new JsonObject(fields);
  }

  private static JsonValue proposal(Proposal proposal) {
    return new JsonObject(
        Map.of(
            "at", PositionJson.write(proposal.at()),
            "intended", result(proposal.intended()),
            "built", result(proposal.built())));
  }

  private static JsonValue result(Optional<Result> result) {
    if (result.isEmpty()) return JsonNull.NULL;
    var value = result.orElseThrow();
    var fields = new LinkedHashMap<String, JsonValue>();
    fields.put("content", Contents.write(value.content()));
    fields.put("co_owners", names(value.coOwners()));
    value.owner().ifPresent(owner -> fields.put("element", new JsonString(owner.element())));
    return new JsonObject(fields);
  }

  private static JsonArray names(List<String> names) {
    return new JsonArray(names.stream().<JsonValue>map(JsonString::new).toList());
  }

  private static JsonBoolean flag(boolean value) {
    return value ? JsonBoolean.TRUE : JsonBoolean.FALSE;
  }

  /// Show the differences between the intended design and the blocks this plan can place.
  private static String text(String id, Optional<String> path, Review review) {
    var out = new StringBuilder();
    out.append("Dimension ").append(review.dimension()).append('\n');
    for (var finding : review.findings()) {
      out.append(finding.blocking() ? "error[" : "warning[")
          .append(finding.code()).append("] ").append(finding.element())
          .append(" at ").append(finding.at()).append(" ")
          .append(FindingText.printable(finding.message())).append('\n');
    }
    for (var name : review.unplannedAssemblies()) {
      out.append("Assembly ").append(name).append(" has no published plan.\n");
    }
    review.takeOuts().forEach((name, count) ->
        out.append("Take out ").append(count).append(" cells of ").append(name).append('\n'));
    long writes = review.cells().stream().filter(WriteCell.class::isInstance).count();
    long confirms = review.cells().stream().filter(ConfirmCell.class::isInstance).count();
    out.append("Write ").append(writes).append(" cells, confirm ").append(confirms).append(" cells.\n");
    for (var proposal : review.proposals()) {
      if (proposal.intended().equals(proposal.built())) continue;
      out.append(proposal.at()).append(" Design ").append(describe(proposal.intended()))
          .append(", proposed ").append(describe(proposal.built())).append('\n');
    }
    if (review.blocking()) out.append("This plan blocks apply.\n");
    out.append(path.map(value -> "planned: " + value).orElse("preview: " + id)).append('\n');
    return out.append("Run ").append(review.next()).append('\n').toString();
  }

  private static String describe(Optional<Result> result) {
    if (result.isEmpty()) return "none";
    var value = result.orElseThrow();
    return value.owner().map(owner -> owner.element() + " ").orElse("") + value.content().block();
  }
}
