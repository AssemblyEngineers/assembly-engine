package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import org.assemblyengine.authoring.Catalog;
import org.assemblyengine.authoring.OfferedTool;
import org.assemblyengine.authoring.Sessions;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.MemberEdit;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.lsp.ToolProjection;
import org.assemblyengine.serve.ChildChannel;
import org.assemblyengine.serve.Delivery;
import org.assemblyengine.serve.ToolBinding;
import org.assemblyengine.serve.Worker;
import org.jspecify.annotations.Nullable;

/// Dispatches tool requests against a retained binding and manages the live session.
final class WorkerTools implements Worker.Tools {
  private final Path site;
  private final Engine engine;
  private final WorkerLists lists;
  private final Consumer<Access> access;
  private Slot slot = new Slot.Vacant();

  /// The worker holds either one session or none.
  private sealed interface Slot {
    /// No session is open.
    record Vacant() implements Slot {}

    /// The one open session.
    record Active(Open session) implements Slot {}
  }

  /// Values pinned for one session, independent of later retained bindings.
  private record Open(
      String id,
      ToolSession session,
      OfferedTool tool,
      ToolBinding binding,
      ToolProjection projection,
      String path,
      ToolPrint.Target target,
      EditorResult.Kind kind,
      EditorResult.Source initial,
      ToolInputs inputs) {}

  /// A failed callback or proposal ends the worker without calling session cleanup.
  private static final class ToolFailure extends RuntimeException {
    private static final long serialVersionUID = 1L;

    ToolFailure() {
      super("tool callback or proposal failed");
    }
  }

  /// The worker's boundaries for reading a binding, capturing a view and reading current text.
  enum Access {
    BINDING,
    CAPTURE,
    TEXT
  }

  WorkerTools(Path site, WorkerLists lists) {
    this(site, lists, ignored -> {});
  }

  /// Allows the direct worker fixture to count attempted accesses, including failed reads.
  WorkerTools(Path site, WorkerLists lists, Consumer<Access> access) {
    this.site = site;
    this.lists = lists;
    this.access = access;
    engine = lists.engine();
  }

  private ToolBinding binding(Delivery.Load load) {
    access.accept(Access.BINDING);
    return ToolBinding.read(load.checkpoint().orElseThrow());
  }

  private Optional<ToolText.Current> readText(String path, Delivery.Load load) throws IOException {
    access.accept(Access.TEXT);
    return ToolText.read(site, path, load.current());
  }

  /// Whether this generation has already failed registration in this worker.
  boolean registrationUnavailable(Delivery.Load load) {
    return lists.knownUnavailable(load);
  }

  /// Dispatches operations and reports refusals and callback failures.
  @Override
  public void handle(ChildChannel channel, JsonObject message, Delivery.Retained retained)
      throws IOException {
    String method = ((JsonString) Objects.requireNonNull(message.members().get("method"))).value();
    if (!List.of(
            "ae/tool/begin",
            "ae/tool/scratch",
            "ae/tool/move",
            "ae/tool/insert",
            "ae/tool/remove",
            "ae/tool/pick",
            "ae/tool/range",
            "ae/tool/gesture",
            "ae/tool/preview-sequence",
            "ae/tool/commit",
            "ae/tool/cancel")
        .contains(method)) {
      error(channel, message, -32601, "Method not found", Map.of());
      return;
    }
    Optional<ToolRequest> parsed =
        Optional.ofNullable(message.members().get("params"))
            .flatMap(params -> ToolRequest.read(method, params));
    if (parsed.isEmpty()) {
      error(channel, message, -32602, "Invalid params", Map.of());
      return;
    }
    ToolRequest request = parsed.orElseThrow();
    if (!message.members().containsKey("id") && !(request instanceof ToolRequest.Move)) {
      return;
    }
    var load = requestLoad(channel, message, retained, request);
    if (load.isEmpty()) return;
    try {
      dispatch(channel, message, load.orElseThrow(), request);
    } catch (ToolFailure failure) {
      channel.toolFailed();
      throw new IOException("tool failed", failure);
    }
  }

  /// An open needs the selected checkpoint. An operation on a live session uses current text.
  private Optional<Delivery.Load> requestLoad(
      ChildChannel channel, JsonObject message, Delivery.Retained retained, ToolRequest request)
      throws IOException {
    return switch (request) {
      case ToolRequest.Begin begin ->
          openingLoad(channel, message, retained, begin.target().snapshot().orElse(null));
      case ToolRequest.Scratch scratch -> {
        if (!name(scratch.kind()) || !name(scratch.name())) {
          error(channel, message, -32602, "Invalid params", Map.of());
          yield Optional.empty();
        }
        yield openingLoad(channel, message, retained, scratch.snapshot().orElse(null));
      }
      case ToolRequest.Move _,
          ToolRequest.Insert _,
          ToolRequest.Remove _,
          ToolRequest.Pick _,
          ToolRequest.Range _,
          ToolRequest.Gesture _,
          ToolRequest.Commit _,
          ToolRequest.Cancel _ ->
          knownSession(channel, message, request)
              ? Optional.of(retained.load().orElseThrow())
              : Optional.empty();
    };
  }

  /// A stopped compile takes precedence over a missing or outdated checkpoint.
  private static Optional<Delivery.Load> openingLoad(
      ChildChannel channel, JsonObject message, Delivery.Retained retained, @Nullable String named)
      throws IOException {
    if (retained.blocked()) {
      error(
          channel,
          message,
          -32803,
          "Compile stopped",
          Map.of("reason", new JsonString("time_limit")));
      return Optional.empty();
    }
    var checkpoint = WorkerCheckpoint.current(retained, named);
    if (checkpoint.isEmpty()) {
      error(channel, message, -32801, "Content modified", Map.of());
    }
    return checkpoint.map(WorkerCheckpoint::load);
  }

  /// Dispatches callbacks only after the request has passed its binding or session checks.
  private void dispatch(
      ChildChannel channel, JsonObject message, Delivery.Load load, ToolRequest request)
      throws IOException {
    switch (request) {
      case ToolRequest.Begin begin -> begin(channel, message, load, begin);
      case ToolRequest.Scratch scratch -> scratch(channel, message, load, scratch);
      case ToolRequest.Move move -> {
        var text =
            pointText(channel, message, load, move.key(), ToolSession.PointOperation.EXISTING);
        if (text.isPresent()) move(channel, text.orElseThrow(), move);
      }
      case ToolRequest.Insert insert -> {
        var text =
            pointText(channel, message, load, insert.key(), ToolSession.PointOperation.INSERT);
        if (text.isPresent()) {
          var key = insert.key();
          var answer =
              current()
                  .orElseThrow()
                  .session()
                  .insert(new Name(key.handle()), (int) key.index(), insert.position());
          changed(channel, message, text.orElseThrow(), answer);
        }
      }
      case ToolRequest.Remove remove -> {
        var text =
            pointText(channel, message, load, remove.key(), ToolSession.PointOperation.EXISTING);
        if (text.isPresent()) {
          var key = remove.key();
          var answer =
              current().orElseThrow().session().remove(new Name(key.handle()), (int) key.index());
          changed(channel, message, text.orElseThrow(), answer);
        }
      }
      case ToolRequest.Pick pick ->
          input(channel, message, load, current().orElseThrow().inputs().pick(pick));
      case ToolRequest.Range range ->
          input(channel, message, load, current().orElseThrow().inputs().range(range));
      case ToolRequest.Gesture gesture ->
          input(channel, message, load, current().orElseThrow().inputs().gesture(gesture));
      case ToolRequest.Commit _ -> commit(channel, message, load);
      case ToolRequest.Cancel _ -> cancel(channel, message);
    }
  }

  /// A point must be valid in the pinned session before checking the current file.
  private Optional<ToolText.Current> pointText(
      ChildChannel channel,
      JsonObject message,
      Delivery.Load load,
      ToolRequest.PointKey point,
      ToolSession.PointOperation operation)
      throws IOException {
    Open open = current().orElseThrow();
    if (!open.session().valid(point.handle(), point.index(), operation)) {
      error(channel, message, -32602, "Invalid params", Map.of());
      return Optional.empty();
    }
    var text = currentText(open, load);
    if (text.isEmpty()) {
      error(channel, message, -32801, "Content modified", Map.of());
    }
    return text;
  }

  /// Opens an existing element from the selected retained binding.
  private void begin(
      ChildChannel channel, JsonObject message, Delivery.Load load, ToolRequest.Begin request)
      throws IOException {
    ToolBinding binding = binding(load);
    Optional<ToolProjection> projected = ToolProjection.from(load.current().initialization());
    if (!complete(binding) || projected.isEmpty()) {
      error(channel, message, -32801, "Content modified", Map.of());
      return;
    }
    if (changed(binding, request.target().path(), load)) {
      error(channel, message, -32801, "Content modified", Map.of());
      return;
    }
    ToolProjection projection = projected.orElseThrow();
    Optional<EditorResult.Element> selected =
        WorkerBinding.target(binding, projection, request.target());
    // Built once, since building it reads the element's kits. The session reads its picks through
    // the same reader, so a file that this element names is held once.
    var reader = WorkerBinding.reader(binding);
    Optional<Element> built = selected.flatMap(reader);
    if (selected.isPresent() && built.isEmpty()) {
      error(channel, message, -32801, "Content modified", Map.of());
      return;
    }
    var catalog = lists.catalog(load);
    Optional<OfferedTool> offered =
        catalog.flatMap(value -> tool(value, load, request.component(), request.tool()));
    if (offered.isEmpty()) {
      error(
          channel, message, -32602, "Unknown tool", Map.of("tool", new JsonString(request.tool())));
      return;
    }
    if (selected.isEmpty()) {
      error(channel, message, -32602, "Unknown element", Map.of());
      return;
    }
    EditorResult.Element element = selected.orElseThrow();
    var source = binding.sources().get(element.start().path());
    if (source == null) {
      error(channel, message, -32801, "Content modified", Map.of());
      return;
    }
    var refused = Engine.refusedMember(source, element.start());
    if (refused.isPresent()) {
      error(channel, message, -32803, refused.orElseThrow().reason(), Map.of());
      return;
    }
    OfferedTool tool = offered.orElseThrow();
    if (!accepts(tool, element.kind())) {
      error(channel, message, -32602, "Wrong kind", Map.of("kind", new JsonString(element.kind())));
      return;
    }
    if (locked(channel, message, binding, element.start().path()) || busy(channel, message)) {
      return;
    }
    EditorResult.Kind kind = kind(binding, element.component(), element.kind());
    access.accept(Access.CAPTURE);
    var view = WorkerToolPeers.capture(binding, tool.component(), kind, element);
    ToolSession session = new ToolSession(catalog.orElseThrow(), tool, view);
    Sessions.Answer answer = session.begin(built.orElseThrow());
    opened(
        channel,
        message,
        load,
        binding,
        projection,
        tool,
        session,
        element.start().path(),
        new ToolPrint.Target.Existing(element.start()),
        kind,
        new ToolInputs(
            tool.declaration(),
            binding.facts().elements(),
            reader,
            load.uses(),
            binding.metadata().orElseThrow().registeredAspects()),
        answer);
  }

  /// Opens a new element in the selected file.
  private void scratch(
      ChildChannel channel, JsonObject message, Delivery.Load load, ToolRequest.Scratch request)
      throws IOException {
    ToolBinding binding = binding(load);
    Optional<ToolProjection> projected = ToolProjection.from(load.current().initialization());
    if (!complete(binding) || projected.isEmpty()) {
      error(channel, message, -32801, "Content modified", Map.of());
      return;
    }
    if (changed(binding, request.path(), load)) {
      error(channel, message, -32801, "Content modified", Map.of());
      return;
    }
    var catalog = lists.catalog(load);
    Optional<OfferedTool> offered =
        catalog.flatMap(value -> tool(value, load, request.component(), request.tool()));
    if (offered.isEmpty()) {
      error(
          channel, message, -32602, "Unknown tool", Map.of("tool", new JsonString(request.tool())));
      return;
    }
    if (!binding.sources().containsKey(request.path()) || !engine.editableDesign(request.path())) {
      error(
          channel, message, -32602, "Unknown file", Map.of("path", new JsonString(request.path())));
      return;
    }
    OfferedTool tool = offered.orElseThrow();
    Optional<EditorResult.Kind> selected =
        binding.metadata().orElseThrow().kinds().stream()
            .filter(value ->
                value.name().equals(request.kind()) && load.uses().contains(value.component()))
            .findFirst();
    if (selected.isEmpty() || !accepts(tool, request.kind())) {
      error(channel, message, -32602, "Wrong kind", Map.of("kind", new JsonString(request.kind())));
      return;
    }
    var refused =
        engine.refusedName(
            binding.sources(),
            binding.metadata().orElseThrow(),
            binding.facts().elements(),
            request.name());
    if (refused.isPresent()) {
      error(channel, message, -32803, refused.orElseThrow().reason(), Map.of());
      return;
    }
    if (binding.facts().elements().stream()
        .anyMatch(value -> WorkerBinding.local(value.name()).equals(request.name()))) {
      error(channel, message, -32602, "Name taken", Map.of("name", new JsonString(request.name())));
      return;
    }
    if (locked(channel, message, binding, request.path()) || busy(channel, message)) {
      return;
    }
    ToolProjection projection = projected.orElseThrow();
    EditorResult.Kind kind = selected.orElseThrow();
    access.accept(Access.CAPTURE);
    var view = WorkerToolPeers.capture(binding, tool.component(), kind, null);
    ToolSession session = new ToolSession(catalog.orElseThrow(), tool, view);
    Sessions.Answer answer = session.scratch(new Name(request.kind()), new Name(request.name()));
    opened(
        channel,
        message,
        load,
        binding,
        projection,
        tool,
        session,
        request.path(),
        new ToolPrint.Target.Scratch(request.kind(), request.name()),
        kind,
        new ToolInputs(
            tool.declaration(),
            binding.facts().elements(),
            WorkerBinding.reader(binding),
            load.uses(),
            binding.metadata().orElseThrow().registeredAspects()),
        answer);
  }

  /// Validates the initial proposal before reporting the session to the front.
  private void opened(
      ChildChannel channel,
      JsonObject message,
      Delivery.Load load,
      ToolBinding binding,
      ToolProjection projection,
      OfferedTool tool,
      ToolSession session,
      String path,
      ToolPrint.Target target,
      EditorResult.Kind kind,
      ToolInputs inputs,
      Sessions.Answer answer)
      throws IOException {
    if (answer instanceof Sessions.Answer.Refused) {
      error(channel, message, -32602, "Invalid params", Map.of());
      return;
    }
    State state = stated(answer);
    ToolText.Current text = readText(path, load).orElseThrow();
    String id = Long.toString(Math.addExact(load.sessions(), 1));
    Open next =
        new Open(id, session, tool, binding, projection, path, target, kind, text.source(), inputs);
    edit(next, state.proposal(), text);
    slot = new Slot.Active(next);
    channel.toolOpened(id);
    result(
        channel,
        message,
        stateMessage(
            next,
            state,
            Map.of(
                "session",
                new JsonString(id),
                "overlay",
                ToolState.overlay(state),
                "picks",
                next.inputs().picks(),
                "ranges",
                next.inputs().ranges(),
                "handles",
                ToolState.handles(tool.declaration().handles(), state))));
    session.gave(state);
  }

  /// Applies a valid move and publishes its canonical preview.
  private void move(ChildChannel channel, ToolText.Current text, ToolRequest.Move move)
      throws IOException {
    Open current = current().orElseThrow();
    Optional<Sessions.Answer> answer =
        current
            .session()
            .move(new Name(move.key().handle()), (int) move.key().index(), move.position());
    if (answer.isEmpty() || answer.orElseThrow() instanceof Sessions.Answer.Refused) {
      return;
    }
    State state = stated(answer.orElseThrow());
    JsonObject params = preview(current, state, text);
    channel.send(
        new JsonObject(
            Map.of(
                "jsonrpc",
                new JsonString("2.0"),
                "method",
                new JsonString("ae/tool/preview"),
                "params",
                params)));
    current.session().gave(state);
  }

  /// Uses the canonical preview for either a move notification or a completed gesture response.
  private JsonObject preview(Open current, State state, ToolText.Current text) {
    return stateMessage(
        current,
        state,
        Map.of(
            "session", new JsonString(current.id()),
            "handles", ToolState.handles(current.tool().declaration().handles(), state),
            "overlay", ToolState.overlay(state),
            "edit", edit(current, state.proposal(), text)));
  }

  /// What a message says of a state: these members, and `lines` when the client does not have the
  /// state's.
  private static JsonObject stateMessage(
      Open current, State state, Map<String, JsonValue> members) {
    var message = new LinkedHashMap<>(members);
    current
        .session()
        .changedLines(state)
        .ifPresent(lines -> message.put("lines", ToolState.lines(lines)));
    return new JsonObject(message);
  }

  /// Returns a valid point change's state after checking its proposal.
  private void changed(
      ChildChannel channel, JsonObject message, ToolText.Current text, Sessions.Answer answer)
      throws IOException {
    if (answer instanceof Sessions.Answer.Refused) {
      error(channel, message, -32602, "Invalid params", Map.of());
      return;
    }
    Open current = current().orElseThrow();
    State state = stated(answer);
    edit(current, state.proposal(), text);
    result(
        channel,
        message,
        stateMessage(
            current,
            state,
            Map.of(
                "handles",
                ToolState.handles(current.tool().declaration().handles(), state),
                "overlay",
                ToolState.overlay(state))));
    current.session().gave(state);
  }

  /// Checks the captured input before file freshness, then publishes only a valid state and edit.
  private void input(
      ChildChannel channel, JsonObject message, Delivery.Load load, ToolInputs.Checked input)
      throws IOException {
    if (input instanceof ToolInputs.Checked.Refused refused) {
      error(channel, message, -32602, refused.message(), refused.data());
      return;
    }
    Open current = current().orElseThrow();
    if (input instanceof ToolInputs.Checked.Placement placement && placement.request().preview()) {
      previewSequence(channel, message, current, placement);
      return;
    }
    Optional<ToolText.Current> text = currentText(current, load);
    if (text.isEmpty()) {
      error(channel, message, -32801, "Content modified", Map.of());
      return;
    }

    Sessions.Answer answer = current.session().input(input);
    if (answer instanceof Sessions.Answer.InputRefused refused) {
      error(channel, message, -32602, "Input refused", refusal(input, refused));
      return;
    }

    State state = stated(answer);
    if (input instanceof ToolInputs.Checked.Placement) {
      result(channel, message, preview(current, state, text.orElseThrow()));
      current.session().gave(state);
      return;
    }
    edit(current, state.proposal(), text.orElseThrow());
    current.inputs().accept(input);
    result(
        channel,
        message,
        stateMessage(
            current,
            state,
            Map.of(
                "handles", ToolState.handles(current.tool().declaration().handles(), state),
                "overlay", ToolState.overlay(state),
                "picks", current.inputs().picks(),
                "ranges", current.inputs().ranges())));
    current.session().gave(state);
  }

  /// Drafts use only the opening capture. Even a freshness read would make a hover depend on
  /// current files and would cost a disk read for every pointer movement.
  private static void previewSequence(
      ChildChannel channel,
      JsonObject message,
      Open current,
      ToolInputs.Checked.Placement placement)
      throws IOException {
    var answer = current.session().preview(placement.request());
    if (answer instanceof Sessions.Answer.InputRefused refused) {
      error(channel, message, -32602, "Input refused", refusal(placement, refused));
      return;
    }
    if (!(answer instanceof Sessions.Answer.Previewed(var preview))) {
      throw new ToolFailure();
    }
    var fields = new LinkedHashMap<String, JsonValue>();
    fields.put("session", new JsonString(current.id()));
    fields.put("overlay", ToolState.overlay(preview.overlay()));
    preview.text().ifPresent(text -> fields.put("text", new JsonString(text)));
    result(channel, message, new JsonObject(fields));
  }

  /// What an input's refusal names, with the part's reason when it gave one.
  private static Map<String, JsonValue> refusal(
      ToolInputs.Checked input, Sessions.Answer.InputRefused refused) {
    var data = new LinkedHashMap<String, JsonValue>();
    switch (input) {
      case ToolInputs.Checked.Selection selection ->
          data.put("pick", new JsonString(selection.name()));
      case ToolInputs.Checked.Range range -> data.put("range", new JsonString(range.name()));
      case ToolInputs.Checked.Placement placement ->
          data.put("gesture", new JsonString(placement.request().type()));
      case ToolInputs.Checked.Refused _ ->
          throw new IllegalStateException("validated input was refused");
    }
    refused.text().ifPresent(text -> data.put("text", new JsonString(text)));
    return data;
  }

  /// Commits a valid session and returns its canonical edit.
  private void commit(ChildChannel channel, JsonObject message, Delivery.Load load)
      throws IOException {
    Open current = current().orElseThrow();
    Optional<ToolText.Current> text = currentText(current, load);
    if (text.isEmpty()) {
      slot = new Slot.Vacant();
      channel.toolClosed();
      error(channel, message, -32801, "Content modified", Map.of());
      return;
    }
    Sessions.Answer answer = current.session().commit();
    if (!(answer instanceof Sessions.Answer.Committed committed)) {
      throw new ToolFailure();
    }
    Proposal proposal = committed.proposal();
    JsonObject edit = edit(current, proposal, text.orElseThrow());
    slot = new Slot.Vacant();
    channel.toolClosed();
    result(channel, message, new JsonObject(Map.of("edit", edit)));
  }

  /// Cancels a valid session.
  private void cancel(ChildChannel channel, JsonObject message) throws IOException {
    if (!(current().orElseThrow().session().cancel() instanceof Sessions.Answer.Cancelled)) {
      throw new ToolFailure();
    }
    slot = new Slot.Vacant();
    channel.toolClosed();
    result(channel, message, JsonNull.NULL);
  }

  /// Projects the engine's canonical edit in the client's encoding.
  private JsonObject edit(Open current, Proposal proposal, ToolText.Current text) {
    MemberEdit printed =
        ToolPrint.proposal(
            engine,
            current.path(),
            text.source().bytes(),
            current.target(),
            current.kind(),
            proposal,
            current.binding().facts().inputs().orElseThrow(),
            current.binding().metadata().orElseThrow().libraries(),
            current.binding().metadata().orElseThrow().libraryIds());
    if (!(printed instanceof MemberEdit.Edited edited)) {
      throw new ToolFailure();
    }
    return current.projection().edit(edited, text.source().bytes(), text.version());
  }

  /// Accepts only a valid state from the session.
  private static State stated(Sessions.Answer answer) {
    if (answer instanceof Sessions.Answer.Stated stated) {
      return stated.state();
    }
    throw new ToolFailure();
  }

  /// Reads the unchanged text on which the session began.
  private Optional<ToolText.Current> currentText(Open current, Delivery.Load load)
      throws IOException {
    return readText(current.path(), load)
        .filter(text -> Arrays.equals(current.initial().bytes(), text.source().bytes()));
  }

  /// Unknown paths are left to the later target refusal.
  private boolean changed(ToolBinding binding, String path, Delivery.Load load) throws IOException {
    EditorResult.Source captured = binding.sources().get(path);
    return captured != null
        && readText(path, load)
            .filter(text -> Arrays.equals(captured.bytes(), text.source().bytes()))
            .isEmpty();
  }

  /// Selects the captured declaration for an existing element.
  private static EditorResult.Kind kind(ToolBinding binding, String component, String name) {
    return binding.metadata().orElseThrow().kinds().stream()
        .filter(value -> value.component().equals(component) && value.name().equals(name))
        .findFirst()
        .orElseThrow();
  }

  /// A runnable session needs the binding's declarations, compile and captured inputs.
  private static boolean complete(ToolBinding binding) {
    return binding.compile().isPresent()
        && binding.metadata().isPresent()
        && binding.facts().inputs().isPresent()
        && binding.facts().load().isPresent();
  }

  /// Finds a registered tool only when its component is used by the captured site.
  private static Optional<OfferedTool> tool(
      Catalog catalog, Delivery.Load load, String component, String name) {
    if (!load.uses().contains(component)) {
      return Optional.empty();
    }
    return catalog.tools().stream()
        .filter(value ->
            value.component().equals(component) && value.declaration().name().text().equals(name))
        .findFirst();
  }

  private static boolean accepts(OfferedTool tool, String kind) {
    return tool.declaration().kinds().stream().anyMatch(name -> name.text().equals(kind));
  }

  /// A scratch kind and element must be names accepted by the authoring API.
  private static boolean name(String value) {
    return value.matches("[a-z][a-z0-9_]*");
  }

  /// Refuses a path inside a captured locked library.
  private static boolean locked(
      ChildChannel channel, JsonObject message, ToolBinding binding, String path)
      throws IOException {
    boolean locked =
        binding.metadata().orElseThrow().libraries().keySet().stream()
            .anyMatch(root -> path.startsWith(root + "/"));
    if (locked) {
      error(channel, message, -32803, "Locked library", Map.of("path", new JsonString(path)));
    }
    return locked;
  }

  /// Refuses a second open only after the earlier target checks.
  private boolean busy(ChildChannel channel, JsonObject message) throws IOException {
    Optional<Open> open = current();
    if (open.isEmpty()) {
      return false;
    }
    error(
        channel,
        message,
        -32803,
        "Session open",
        Map.of("session", new JsonString(open.orElseThrow().id())));
    return true;
  }

  /// Only the matching live session can accept an operation.
  private boolean knownSession(ChildChannel channel, JsonObject message, ToolRequest request)
      throws IOException {
    String id =
        switch (request) {
          case ToolRequest.Move move -> move.key().session();
          case ToolRequest.Insert insert -> insert.key().session();
          case ToolRequest.Remove remove -> remove.key().session();
          case ToolRequest.Pick pick -> pick.session();
          case ToolRequest.Range range -> range.session();
          case ToolRequest.Gesture gesture -> gesture.session();
          case ToolRequest.Commit commit -> commit.session();
          case ToolRequest.Cancel cancel -> cancel.session();
          case ToolRequest.Begin _, ToolRequest.Scratch _ ->
              throw new IllegalArgumentException("an open has no session");
        };
    if (current().filter(value -> value.id().equals(id)).isPresent()) {
      return true;
    }
    error(channel, message, -32602, "Unknown session", Map.of("session", new JsonString(id)));
    return false;
  }

  private Optional<Open> current() {
    return slot instanceof Slot.Active active ? Optional.of(active.session()) : Optional.empty();
  }

  /// The session that excludes a new solve on the shared authoring executor, if one is open.
  Optional<String> openSession() {
    return current().map(Open::id);
  }

  /// Sends a refusal for a request; notifications have no response.
  private static void error(
      ChildChannel channel, JsonObject message, int code, String text, Map<String, JsonValue> data)
      throws IOException {
    if (!message.members().containsKey("id")) {
      return;
    }
    var details = new java.util.LinkedHashMap<String, JsonValue>();
    details.put("code", new org.assemblyengine.canonical.json.JsonInteger(code));
    details.put("message", new JsonString(text));
    if (!data.isEmpty()) {
      details.put("data", new JsonObject(data));
    }
    channel.send(
        new JsonObject(
            Map.of(
                "jsonrpc",
                new JsonString("2.0"),
                "id",
                Objects.requireNonNull(message.members().get("id")),
                "error",
                new JsonObject(details))));
  }

  /// Sends one successful response.
  private static void result(ChildChannel channel, JsonObject request, JsonValue value)
      throws IOException {
    channel.send(
        new JsonObject(
            Map.of(
                "jsonrpc",
                new JsonString("2.0"),
                "id",
                request.members().get("id"),
                "result",
                value)));
  }
}
