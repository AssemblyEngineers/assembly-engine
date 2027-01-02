package org.assemblyengine.cli;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.FindingContext;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.ComponentsAdded;
import org.assemblyengine.engine.command.ComponentsRemoved;
import org.assemblyengine.engine.command.DiffOutcome;
import org.assemblyengine.engine.command.DriftAccepted;
import org.assemblyengine.engine.command.Pruned;
import org.assemblyengine.engine.command.Queried;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.command.ScenePruned;
import org.assemblyengine.engine.command.ServerInfo;
import org.assemblyengine.engine.command.Verification;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.layout.WorldView;
import org.jspecify.annotations.Nullable;

/// Writes a command's events in the rendering the command line chose. With `--json`, standard
/// output carries only canonical JSON event lines. Otherwise findings print as finding lines on
/// standard output and a failure as a fault line on standard error. Every line ends with a line
/// feed, whatever the platform's line separator is.
final class EventSink {
  /// What a person reads when neither the folder nor one above it holds a world.
  static final String NO_WORLD =
      "There is no world in this folder or above it. Go to the folder of your world, or start"
          + " one with `ae world create`.\n";

  private final Rendering rendering;
  private final EventForm form;
  private final PrintStream out;
  private final PrintStream err;
  private final InputStream in;
  private final OutputStream protocol;
  private @Nullable TerminalFindings explanations;
  private @Nullable Path world;

  /// The folder of the world a command runs in, which what it prints about setting up a server
  /// names.
  void inWorld(Path root) {
    world = root;
  }

  /// Has the findings of this command explained, all with one context for its operation.
  void explainFindings() {
    explanations = new TerminalFindings(form);
  }

  void capture(EditorResult result) {
    if (explanations != null) explanations.capture(result);
  }

  void stops(JsonObject reply, JsonObject result) {
    if (explanations != null) explanations.stops(reply, result);
  }

  /// Holds the streams and rendering selected for a command invocation, a protocol session writing
  /// to `out` itself.
  EventSink(Rendering rendering, InputStream in, PrintStream out, PrintStream err) {
    this(rendering, EventForm.FIRST, in, out, err, out);
  }

  /// Holds the streams, the rendering and the form of the JSON events selected for a command
  /// invocation, and the stream a protocol session that writes on a thread of its own writes to.
  EventSink(
      Rendering rendering,
      EventForm form,
      InputStream in,
      PrintStream out,
      PrintStream err,
      OutputStream protocol) {
    this.rendering = rendering;
    this.form = form;
    this.in = in;
    this.out = out;
    this.err = err;
    this.protocol = protocol;
  }

  /// A command-local JSON flag applies to failures as well as results.
  EventSink asJson() {
    return rendering == Rendering.JSON
        ? this
        : new EventSink(Rendering.JSON, form, in, out, err, protocol);
  }

  Rendering rendering() {
    return rendering;
  }

  InputStream input() {
    return in;
  }

  PrintStream output() {
    return out;
  }

  /// Standard output as a stream no other code locks, for a session whose writer may be blocked on
  /// a client that reads nothing when the session ends.
  OutputStream protocol() {
    return protocol;
  }

  PrintStream error() {
    return err;
  }

  /// Keep the original failure event. Only the human diagnostic uses the header finding's prose.
  void worldFailure(WorldView.Invalid invalid) {
    if (rendering == Rendering.JSON) {
      CommandLog.refused(invalid);
      worldFailure(invalid.path(), invalid.getMessage());
      return;
    }
    protocolWorldFailure(invalid);
  }

  /// Protocol stdout is reserved for framed messages even when the caller supplied --json.
  void protocolWorldFailure(WorldView.Invalid invalid) {
    CommandLog.refused(invalid);
    if (invalid.finding().isPresent()) {
      var header = new TerminalFindings();
      invalid
          .source()
          .ifPresent(
              bytes -> header.capture(FindingContext.sources(Map.of(invalid.path(), bytes))));
      var form = rendering == Rendering.SHORT ? Rendering.SHORT : Rendering.TEXT;
      err.print(header.text(invalid.finding().orElseThrow(), form));
      return;
    }
    if (invalid instanceof WorldView.NoWorld) {
      err.print(NO_WORLD);
      return;
    }
    String detail = Objects.requireNonNullElse(invalid.getMessage(), "Could not open the world.");
    err.print(Lines.printable(invalid.path()) + " " + Lines.printable(detail) + "\n");
  }

  /// Opening failures have no compiled findings. Retain the path and explanation in the machine
  /// terminal event, and keep the human diagnostic on the error stream.
  void worldFailure(String path, @org.jspecify.annotations.Nullable String message) {
    String detail = Objects.requireNonNullElse(message, "Could not open the world.");
    if (rendering == Rendering.JSON) {
      emit(new Event.Failed(new Event.Fault.Io(path, detail)));
    } else {
      err.print(Lines.printable(path) + " " + Lines.printable(detail) + "\n");
    }
  }

  /// Refuses the name of an assembly the world does not have. Only a person is told the name it
  /// does have, since a program reads the event.
  void unknownAssembly(WorldLayout world, String typed) {
    CommandLog.refused("the world has no assembly of the name that was given");
    if (rendering == Rendering.JSON) {
      worldFailure("world.ae", "The world has no assembly named " + typed + ".");
      return;
    }
    err.print(
        "The world "
            + UsageText.code(world.world())
            + " has no assembly "
            + UsageText.code(UsageText.typed(typed))
            + ". Its assembly is "
            + UsageText.code(world.assembly())
            + ".\n");
  }

  /// Reports a protocol stream failure without writing an event to protocol output.
  void protocolFailure(IOException failure) {
    CommandLog.failed(failure);
    var wrapped =
        new org.assemblyengine.engine.core.EngineIoException(
            "stdio", "serve language server", failure);
    err.print(Lines.fault(Faults.of(wrapped)) + "\n");
  }

  /// Writes one event.
  void emit(Event event) {
    CommandLog.event(event);
    switch (rendering) {
      case JSON -> json(event);
      case TEXT, SHORT -> text(event);
    }
  }

  /// Writes an event as the bytes of its canonical JSON and a line feed.
  private void json(Event event) {
    Event shown = form == EventForm.SECOND ? counted(event) : event;
    var encoded = EventJson.of(shown, form);
    if (explanations != null) encoded = explanations.addTo(shown, encoded);
    out.writeBytes(CanonicalJson.write(encoded));
    out.print("\n");
  }

  /// Filter the same recorded findings for the event and its attached explanations.
  private static Event counted(Event event) {
    if (event instanceof Event.Planned planned) return planned.counted();
    if (event instanceof Event.SharedPlan shared) {
      return new Event.SharedPlan(shared.report().counted());
    }
    return event;
  }

  private void settled(Event.Settled settled) {
    out.print(settled.changed() ? "World settled.\n" : "Nothing to do.\n");
  }

  /// Draws the human-readable outcome. Starts, progress and staged transaction totals are
  /// machine-readable events. The text stream reports the individual stage receipts.
  private void text(Event event) {
    switch (event) {
      case Event.Started _,
          Event.SettleStarted _,
          Event.Progress _,
          Event.FixStarted _,
          Event.FetchStarted _,
          Event.PruneStarted _,
          Event.FetchProgress _,
          Event.ScenePruneStarted _,
          Event.PlanStarted _,
          Event.ApplyStarted _,
          Event.RollbackStarted _,
          Event.CheckStarted _,
          Event.VerifyStarted _,
          Event.DiffStarted _,
          Event.AcceptStarted _,
          Event.RenderStarted _,
          Event.AssetsStarted _,
          Event.InfoStarted _,
          Event.QueryStarted _,
          Event.HeightsStarted _,
          Event.NoteStarted _,
          Event.ExplainStarted _,
          Event.ComponentStarted _,
          Event.ComponentFilesStarted _,
          Event.ComponentRemovalStarted _,
          Event.SolveStarted _,
          Event.StaleSolveStarted _,
          Event.StaleSolveJob _,
          Event.SolveProgress _,
          Event.StagesApplied _,
          Event.StagesRolledBack _ -> {}
      case Event.ComponentsMet met -> componentsMet(met.done());
      case Event.ComponentsGone gone -> componentsGone(gone.done());
      case Event.Finished finished -> formatted(finished);
      case Event.FixFinished finished -> fixed(finished);
      case Event.Stored stored -> stored(stored);
      case Event.SnapshotsPruned pruned -> pruned(pruned.pruned());
      case Event.SceneFilesPruned pruned -> scenePruned(pruned.pruned());
      case Event.Planned planned -> planned(planned.counted());
      case Event.SharedPlan shared -> sharedPlan(shared);
      case Event.Settled settled -> settled(settled);
      case Event.WorldConversion conversion -> ConversionText.write(out, conversion);
      case Event.Warned warned -> findings(warned.findings());
      case Event.Applied applied -> out.print("applied: " + applied.path() + "\n");
      case Event.StageApplied applied -> out.print("applied: " + applied.path() + "\n");
      case Event.Rehearsed rehearsed -> out.print("dry run passed: " + rehearsed.planId() + "\n");
      case Event.RolledBack rolledBack ->
          rolledBack(rolledBack.path(), rolledBack.left(), rolledBack.soil());
      case Event.StageRolledBack rolledBack ->
          rolledBack(rolledBack.path(), rolledBack.left(), rolledBack.soil());
      case Event.Checked checked -> checked(checked);
      case Event.Verified verified -> verified(verified);
      case Event.Diffed diffed -> diffed(diffed.verdict());
      case Event.DriftChoice choice -> driftChoice(choice);
      case Event.Accepted accepted -> accepted(accepted.result());
      case Event.Rendered rendered -> out.print("rendered: " + rendered.path() + "\n");
      case Event.Built built -> out.print("built: " + built.path() + "\n");
      case Event.Informed informed -> informed(informed.info());
      case Event.QueryAnswered answered -> queried(answered.answer());
      case Event.HeightsAnswered answered -> out.print(answered.result().text());
      case Event.Noted noted -> out.print("noted: " + noted.path() + "\n");
      case Event.Explained explained -> explained(explained.entry());
      case Event.ViewFailed failed -> finding(failed.finding());
      case Event.SolveFinished finished -> result(finished.result());
      case Event.SolveRefused refused -> solveRefused(refused);
      case Event.SolveApproved approved ->
          out.print("approved " + approved.fingerprint().text() + "\n");
      case Event.SolveCheckRefused refused -> out.print("refused " + refused.reason() + "\n");
      case Event.StaleSolveFinished finished -> reviewed(finished);
      case Event.StaleSolveRefused refused -> staleSolveRefused(refused);
      case Event.Refused refused -> findings(refused.findings());
      case Event.RollbackBlocked blocked -> rollbackBlocked(blocked.declined());
      case Event.SharedRollbackBlocked blocked ->
          err.print(Lines.printable(blocked.blocked().message()) + "\n");
      case Event.WaitingForSolve waiting -> waitingForSolve(waiting);
      case Event.Failed failed -> failed(failed.fault());
    }
  }

  private void formatted(Event.Finished finished) {
    out.print("files: " + finished.files() + ", rewritten: " + finished.rewritten().size() + "\n");
  }

  private void verified(Event.Verified verified) {
    out.print("verified: " + verified.records() + " records in " + verified.files() + " files\n");
  }

  /// Preserve the ordinary finding explanations before showing the checked comparison.
  private void sharedPlan(Event.SharedPlan shared) {
    findings(shared.report().counted().findings());
    out.print(shared.report().text());
  }

  /// A failure is its line, and below it what the person has to set up first, if that is why.
  private void failed(Event.Fault fault) {
    err.print(Lines.fault(fault) + "\n");
    if (world != null && fault instanceof Event.Fault.Io io) {
      Path root = world;
      io.missing().ifPresent(missing -> err.print(ServerSetup.after(missing, root)));
    }
  }

  /// A file may contain several fixes, so the two counts are reported separately.
  private void fixed(Event.FixFinished finished) {
    out.print(
        "files: "
            + finished.files()
            + ", rewritten: "
            + finished.rewritten().size()
            + ", fixed: "
            + finished.fixed()
            + "\n");
  }

  /// The plan's findings precede the path that announces the completed plan, and the finished
  /// elements are one line between them.
  private void planned(Event.Planned planned) {
    findings(planned.findings());
    int unchanged = planned.unchanged().size();
    if (unchanged > 0) {
      out.print("unchanged: " + unchanged + (unchanged == 1 ? " element\n" : " elements\n"));
    }
    planned
        .retainedSnapshot()
        .ifPresent(snapshot ->
            out.print(
                "Reused an existing plan. Rendering and review still use its original snapshot "
                    + snapshot
                    + ".\n"));
    out.print("planned: " + planned.path() + "\n");
  }

  private void driftChoice(Event.DriftChoice choice) {
    out.print(choice.reason() + "\n");
    choice.commands().forEach(command -> out.print(command + "\n"));
  }

  /// A drift acceptance with no records has no file to report.
  private void accepted(DriftAccepted accepted) {
    accepted.blocked().forEach(message -> out.print(message + "\n"));
    out.print(
        "accepted: "
            + accepted.accepted()
            + " records"
            + accepted.acceptance().map(id -> " in " + id).orElse("")
            + "\n");
  }

  /// A standalone result can be examined even when the command ends with a refusal.
  private void solveRefused(Event.SolveRefused refused) {
    refused.result().ifPresent(this::result);
    findings(refused.findings());
    refused.result().ifPresent(result -> out.print(JobLines.ended(refused.findings(), result)));
  }

  /// A choice of solver the run cannot make is followed by the commands that make each.
  private void staleSolveRefused(Event.StaleSolveRefused refused) {
    findings(refused.findings());
    refused.result().ifPresent(result -> out.print(JobLines.ended(refused.findings(), result)));
    refused.alone().forEach(step -> out.print("step: " + step.command() + "\n"));
  }

  private void waitingForSolve(Event.WaitingForSolve waiting) {
    findings(waiting.findings());
    out.print("Planning is waiting for a solve.\n");
  }

  private void findings(List<Finding> findings) {
    for (int index = 0; index < findings.size(); index++) finding(findings.get(index), index);
  }

  private void finding(Finding finding) {
    finding(finding, 0);
  }

  /// Draws a finding as its line, and after it the cells the user has to act on or what they have
  /// to change in `servers.json`.
  private void finding(Finding finding, int index) {
    if (explanations != null) {
      out.print(explanations.text(finding, rendering, index));
    } else {
      out.print(Lines.finding(finding) + "\n");
    }
    if (finding.code() == Code.APPLY_NOT_PUT_BACK) {
      notPutBack(finding);
    }
    if (world != null) {
      out.print(ServerSetup.after(finding, world));
    }
  }

  /// Text output leaves a finding's cells out, but these are the ones the user has to go and set
  /// right, so they are listed as the cells a rollback left are.
  private void notPutBack(Finding finding) {
    for (FindingCells.Cell at : finding.cells().listed()) {
      left(at.x(), at.y(), at.z(), finding.cause().text());
    }
    if (finding.cells().omitted() > 0) {
      out.print("cells omitted: " + finding.cells().omitted() + "\n");
    }
  }

  private void left(long x, long y, long z, String cause) {
    out.print("left: " + x + " " + y + " " + z + " " + cause + "\n");
  }

  /// Draws the review set of a run that solves every pending element: a line for each job in solve
  /// order, then the line that says the proposals stand or fall together, or that nothing was
  /// pending, and a line for the elements that accepting the set leaves to solve. A run that could
  /// not tell what waits says so, so that nobody takes it for a site with nothing to solve.
  private void reviewed(Event.StaleSolveFinished finished) {
    var review = finished.review();
    if (review.isEmpty()) {
      if (finished.unchecked().isEmpty()) {
        out.print("nothing to solve\n");
      } else {
        out.print(
            "cannot tell what waits for a solve without --snapshot <digest> and --registry"
                + " <digest>\nnot checked: "
                + String.join(", ", finished.unchecked())
                + "\n");
      }
      return;
    }
    for (var job : review) {
      String id = ((JsonString) Objects.requireNonNull(job.result().members().get("job"))).value();
      out.print("solved: " + job.element() + ", proposal in " + JobLines.path(id) + "\n");
      out.print(JobLines.summary(job.result()));
    }
    out.print("review set: accept or refuse these proposals together, in a client\n");
    for (var waiting : finished.deferred()) {
      out.print("deferred: " + waiting.element() + " waits for " + waiting.blockedBy() + "\n");
    }
    if (finished.repeated()) {
      out.print(
          "The world does not settle. The pending list is still "
              + String.join(", ", finished.pending())
              + ".\n");
    } else if (!finished.pending().isEmpty()) {
      out.print(
          "pending: "
              + String.join(", ", finished.pending())
              + "; run `ae solve --stale` again once the set is accepted\n");
    }
  }

  /// Draws the stored path, and for a snapshot with chunks that hold no blocks how many of how many
  /// and why, since nothing is known about their cells.
  private void stored(Event.Stored stored) {
    out.print("stored: " + stored.path() + "\n");
    if (stored.gaps().isEmpty()) return;

    var gaps = stored.gaps().orElseThrow();
    var reasons = new ArrayList<String>();
    if (gaps.ungenerated() > 0) {
      reasons.add(gaps.ungenerated() + " ungenerated (never generated)");
    }
    if (gaps.unreadable() > 0) {
      reasons.add(gaps.unreadable() + " unreadable (the saved record does not decode)");
    }
    if (gaps.unsafe() > 0) {
      reasons.add(gaps.unsafe() + " unsafe (not fully generated, or next to a chunk that is not)");
    }
    out.print(
        gaps.missing()
            + " of "
            + gaps.chunks()
            + " chunks came back without blocks: "
            + String.join(", ", reasons)
            + "\n");
  }

  /// Keep the complete result in the human report, escaping any controls inside its strings.
  private void result(JsonObject result) {
    out.print("result: ");
    String json = new String(CanonicalJson.write(result), StandardCharsets.UTF_8);
    out.print(Lines.printable(json));
    out.print("\n");
  }

  /// Draws the info of a server: the game, the mod and the protocol, then the dimensions, each
  /// after two spaces with its lowest y and height.
  private void informed(ServerInfo info) {
    out.print("game: " + info.game() + "\n");
    out.print("mod: " + info.mod() + "\n");
    out.print("protocol: " + info.protocol() + "\n");
    out.print("dimensions:\n");
    for (ServerInfo.Dimension dimension : info.dimensions()) {
      out.print(
          "  " + dimension.id() + " min_y=" + dimension.minY() + " height=" + dimension.height());
      out.print("\n");
    }
  }

  /// Draws the answer of a query: the snapshot, the dimension, the tick and the counts, then one
  /// line for each run, which is its row of x, y and z and its content or `unknown`.
  private void queried(Queried answer) {
    out.print("snapshot: " + answer.snapshot() + "\n");
    out.print("dimension: " + answer.dimension() + "\n");
    out.print("tick: " + answer.tick() + "\n");
    out.print("cells: " + answer.cells() + ", unknown: " + answer.unknown() + "\n");
    for (Queried.Run run : answer.runs()) {
      String content =
          run.content().isPresent()
              ? content(answer.palette().get(run.content().getAsInt()))
              : "unknown";
      out.print(
          "x="
              + run.fromX()
              + ".."
              + run.toX()
              + " y="
              + run.y()
              + " z="
              + run.z()
              + ": "
              + content
              + "\n");
    }
  }

  /// A content as its block, its properties in the order of their names inside brackets when it has
  /// any, and its payload after a space when it has one.
  private static String content(Queried.Content content) {
    var text = new StringBuilder(state(content.block(), content.properties()));
    content.payload().ifPresent(payload -> text.append(" payload=").append(payload));
    return text.toString();
  }

  /// The block ID followed by any properties in key order.
  private static String state(String block, Map<String, String> properties) {
    if (properties.isEmpty()) return block;
    var named = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    named.putAll(properties);
    return block
        + named.entrySet().stream()
            .map(property -> property.getKey() + "=" + property.getValue())
            .collect(Collectors.joining(",", "[", "]"));
  }

  /// Draws what prune removed as one line for each file, in the order it removes them, or one line
  /// saying there was nothing to remove. A dry run says what it would remove.
  private void pruned(Pruned pruned) {
    if (pruned.files().isEmpty()) {
      out.print("nothing to remove\n");
    }
    String verb = pruned.dryRun() ? "would remove " : "remove ";
    for (Pruned.File file : pruned.files()) {
      out.print(verb + file.kind().name().toLowerCase(Locale.ROOT) + " " + file.digest() + "\n");
    }
  }

  /// An empty scene prune has no path lines. Snapshot prune reports its empty result explicitly.
  private void scenePruned(ScenePruned pruned) {
    String verb = pruned.dryRun() ? "would-remove " : "remove ";
    pruned.paths().forEach(path -> out.print(verb + path + "\n"));
  }

  private void componentsMet(ComponentsAdded done) {
    done.met().forEach(component -> out.print(componentLine(component) + "\n"));
    done.libraries().forEach(library -> out.print(libraryLine(library) + "\n"));
  }

  /// Draws a component `ae component add` met as one line: its id and fingerprint when it was
  /// added, its id and both jars when it was replaced, and its id alone when it was in the lock
  /// already.
  private static String componentLine(ComponentsAdded.Met component) {
    return switch (component) {
      case ComponentsAdded.Met.Added added -> "added: " + added.id() + " " + added.fingerprint();
      case ComponentsAdded.Met.Replaced(var id, var from, var to) ->
          "replaced: " + id + " " + lockedJar(from) + " -> " + lockedJar(to);
      case ComponentsAdded.Met.Unchanged unchanged -> "unchanged: " + unchanged.id();
    };
  }

  /// A jar as its release, when that is known, and its fingerprint.
  private static String lockedJar(ComponentsAdded.LockedJar jar) {
    return jar.release().map(release -> release + " ").orElse("") + jar.fingerprint();
  }

  /// Draws a library that followed its component as one line: its id and old fingerprint, and the
  /// new one unless the lock names none.
  private static String libraryLine(ComponentsAdded.LibraryChange library) {
    return library
        .to()
        .map(to -> "library replaced: " + library.id() + " " + library.from() + " -> " + to)
        .orElseGet(() -> "library removed: " + library.id() + " " + library.from());
  }

  /// Draws each component and library that left the lock, then the elements that left the design
  /// and whose blocks still stand, then each path that stays for the person to delete.
  private void componentsGone(ComponentsRemoved done) {
    done.removed()
        .forEach(component ->
            out.print("removed: " + component.id() + " " + lockedJar(component.jar()) + "\n"));
    done.libraries().forEach(library -> out.print(libraryLine(library) + "\n"));
    if (!done.withdrawn().isEmpty()) {
      out.print("blocks stay in the world: " + String.join(", ", done.withdrawn()) + "\n");
      out.print(
          "to take them out, roll back the apply that built them before you apply another plan\n");
    }
    done.left().forEach(path -> out.print("left in place: " + path + "\n"));
  }

  /// Keep the refusal's precedence and list the individual dependencies in receipt order.
  private void rollbackBlocked(RollbackOutcome.Declined declined) {
    findings(declined.findings());
    for (var blocker : declined.blockers()) {
      out.print(
          blocker.receiptId()
              + " "
              + blocker.assembly()
              + " "
              + blocker.dimension()
              + " ["
              + blocker.x()
              + ","
              + blocker.y()
              + ","
              + blocker.z()
              + "] "
              + blocker.reason().name().toLowerCase(Locale.ROOT)
              + (blocker.owners().isEmpty() ? "" : " " + String.join(", ", blocker.owners()))
              + (blocker.retained() ? " (retained after rollback)" : "")
              + "\n");
    }
    declined.undoFirst().ifPresent(id -> out.print("Undo " + id + " first.\n"));
  }

  /// Give the soil reminder after the receipt and any cells left behind.
  private void rolledBack(
      String path, List<RollbackOutcome.LeftCell> left, RollbackOutcome.Soil soil) {
    out.print("rolled back: " + path + "\n");
    for (RollbackOutcome.LeftCell cell : left) {
      left(cell.x(), cell.y(), cell.z(), cell.cause().text());
    }
    if (soil == RollbackOutcome.Soil.PRESENT) {
      out.print(
          "Soil beside the build may keep turning between dirt, grass and mycelium for a while.\n");
    }
  }

  /// Give the verdict before the groups of differing writes.
  private void checked(Event.Checked checked) {
    String receipt = checked.receiptId();
    checked
        .result()
        .shared()
        .ifPresent(shared -> {
          String stage = shared.stage().isPresent() ? ", stage " + shared.stage().getAsInt() : "";
          out.print("assembly: " + shared.assembly() + stage + "\n");
          for (var cell : shared.foreignCells()) {
            var at = cell.at();
            out.print(
                "cell ["
                    + at.x()
                    + ", "
                    + at.y()
                    + ", "
                    + at.z()
                    + "] owned by "
                    + String.join(", ", cell.assemblies())
                    + "\n");
          }
        });
    switch (checked.verdict()) {
      case Verification.Landed landed -> {
        String skipped =
            landed.notChecked().isEmpty()
                ? ""
                : ", not checked: " + String.join(", ", landed.notChecked());
        String claimed =
            landed
                .claims()
                .map(claims ->
                    ", cells claimed: " + claims.claimed() + ", cells judged: " + claims.judged())
                .orElse("");
        out.print(
            "landed: "
                + receipt
                + ", plan "
                + landed.planId()
                + claimed
                + skipped
                + gameChanges(landed.gameChanges())
                + "\n");
      }
      case Verification.Differs differs -> differences(receipt, differs);
      case Verification.Floating floating ->
          out.print(
              "differs: "
                  + receipt
                  + ", plan "
                  + floating.planId()
                  + ", physical findings: "
                  + floating.physicalFindings()
                  + gameChanges(floating.gameChanges())
                  + "\n");
      case Verification.NotChecked notChecked -> {
        findings(notChecked.findings());
        out.print("not checked: " + receipt + "\n");
      }
    }
  }

  /// Show admitted game changes separately from actual mismatches.
  private static String gameChanges(Verification.GameChanges changes) {
    if (changes.total() == 0) return "";
    return ", "
        + changes.total()
        + " cells changed by the game itself (leaves "
        + changes.leaves()
        + ", soil "
        + changes.soil()
        + ")";
  }

  /// Give the full count, followed by the groups and any omitted group count.
  private void differences(String receipt, Verification.Differs differs) {
    out.print(
        "differs: "
            + receipt
            + ", plan "
            + differs.planId()
            + ", cells differing: "
            + differs.cellsDiffering()
            + gameChanges(differs.gameChanges())
            + "\n");
    for (var group : differs.groups()) {
      var pair = group.difference();
      var first = group.first();
      String data = pair.dataDiffers() ? " (same block, different contents)" : "";
      out.print(
          group.count()
              + " x "
              + state(pair.expected().block(), pair.expected().properties())
              + " expected, "
              + state(pair.found().block(), pair.found().properties())
              + " found, first at "
              + first.x()
              + ", "
              + first.y()
              + ", "
              + first.z()
              + data
              + "\n");
    }
    if (differs.groupsOmitted() > 0) {
      out.print(differs.groupsOmitted() + " more groups omitted\n");
    }
  }

  /// Draws the verdict of `ae index diff` as one line, after the finding lines of a verdict of not
  /// checked.
  private void diffed(DiffOutcome verdict) {
    switch (verdict) {
      case DiffOutcome.Agrees agrees -> out.print("agrees: " + agrees.read() + " records\n");
      case DiffOutcome.Drifted drifted -> {
        for (var record : drifted.records()) {
          out.print(
              record.dimension()
                  + " ("
                  + record.x()
                  + ", "
                  + record.y()
                  + ", "
                  + record.z()
                  + ")"
                  + " assembly "
                  + record.assembly()
                  + ", contributors "
                  + String.join(", ", record.contributors())
                  + "\n");
        }
        out.print(
            "drifted: "
                + drifted.drifted()
                + " of "
                + drifted.read()
                + " records read, receipts "
                + String.join(", ", drifted.receipts())
                + "\n");
      }
      case DiffOutcome.NotChecked notChecked -> {
        finding(notChecked.finding());
        out.print("not checked\n");
      }
    }
  }

  /// Draws a catalog entry as the code and name, then a line for each member, each on one line
  /// however long, then the example.
  private void explained(Catalog.Entry entry) {
    out.print(entry.code() + " " + entry.name() + "\n");
    out.print("severity: " + entry.severity() + "\n");
    out.print("owner: " + entry.owner() + "\n");
    out.print("downgradable: " + (entry.downgradable() ? "yes" : "no") + "\n");
    out.print("causes: " + String.join(", ", entry.causes()) + "\n");

    out.print("message: " + entry.message() + "\n");
    out.print("remedy: " + entry.remedy() + "\n");
    out.print("explanation: " + entry.explanation() + "\n");

    out.print("example input that causes the finding:\n");
    example(entry.example());
  }

  /// Draws an example one line for each line it holds, after two spaces. A final line feed ends the
  /// last line and starts none, and an empty line stays empty.
  private void example(String example) {
    String lines = example.endsWith("\n") ? example.substring(0, example.length() - 1) : example;
    for (String line : lines.split("\n", -1)) {
      out.print((line.isEmpty() ? "" : "  " + line) + "\n");
    }
  }
}
