package org.assemblyengine.authoring;

import java.util.List;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Pick;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.SurveyDeclaration;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.authoring.kernel.KernelTool;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.extension.api.Aspect;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Offers;
import org.assemblyengine.extension.api.Socket;

/// The registry one part declares its tools, solvers and surveys to. A name is unique among a
/// part's tools, among its solvers and among its surveys, and the registry takes nothing once the
/// part's `register` has returned.
final class Registrar implements AuthoringRegistry {
  private final String component;
  private final List<EditorResult.Kind> kinds;
  private final EditorResult.Aspects aspects;
  private final SocketBatch sockets;
  private boolean usesSockets;
  private final SortedMap<String, ToolDeclaration> tools = new TreeMap<>(CodePointOrder.INSTANCE);
  private final SortedMap<String, SolverDeclaration> solvers =
      new TreeMap<>(CodePointOrder.INSTANCE);
  private final SortedMap<String, OfferedSurvey> surveys = new TreeMap<>(CodePointOrder.INSTANCE);
  // Written by the worker's thread after `register` returns, and read on whatever thread the part
  // calls from later.
  private volatile boolean closed;

  Registrar(String component, List<EditorResult.Kind> kinds) {
    this(component, kinds, EditorResult.Aspects.UNAVAILABLE);
  }

  Registrar(String component, List<EditorResult.Kind> kinds, EditorResult.Aspects aspects) {
    this(component, kinds, aspects, new SocketBatch());
  }

  /// Share the unpublished socket declarations across parts of this load.
  Registrar(
      String component,
      List<EditorResult.Kind> kinds,
      EditorResult.Aspects aspects,
      SocketBatch sockets) {
    this.component = component;
    this.kinds = kinds;
    this.aspects = aspects;
    this.sockets = sockets;
  }

  @Override
  public synchronized <T> Offers<T> socket(Socket<T> socket) {
    open();
    Objects.requireNonNull(socket, "a socket is null");
    usesSockets = true;
    return sockets.open(component, socket);
  }

  @Override
  public synchronized <T> void offer(Socket<T> socket, Name word, T implementation) {
    open();
    Objects.requireNonNull(socket, "a socket is null");
    Objects.requireNonNull(word, "an offer needs a word");
    Objects.requireNonNull(implementation, "an offer needs an implementation");
    usesSockets = true;
    sockets.offer(component, socket, word, implementation);
  }

  synchronized boolean usesSockets() {
    return usesSockets;
  }

  @Override
  public synchronized void tool(ToolDeclaration tool) {
    Objects.requireNonNull(tool, "a tool needs a declaration");
    open();
    for (var pick : tool.picks()) {
      pick.aspect().ifPresent(id -> validateAspect(tool, pick, id));
    }
    if (tool.tool() instanceof KernelTool) {
      validateHandles(tool);
    }
    if (tools.putIfAbsent(tool.name().text(), tool) != null) {
      throw new IllegalArgumentException(
          component + " already registered a tool named " + tool.name().text());
    }
  }

  @Override
  public synchronized void solver(SolverDeclaration solver) {
    Objects.requireNonNull(solver, "a solver needs a declaration");
    open();
    if (solvers.putIfAbsent(solver.name().text(), solver) != null) {
      throw new IllegalArgumentException(
          component + " already registered a solver named " + solver.name().text());
    }
  }

  @Override
  public synchronized void survey(SurveyDeclaration survey) {
    Objects.requireNonNull(survey, "a survey needs a declaration");
    open();
    String name = survey.name().text();
    var offered =
        new OfferedSurvey(
            component, survey, Engine.surveySettings(survey.settings(), survey.presentation()));
    if (surveys.putIfAbsent(name, offered) != null) {
      throw new IllegalArgumentException(component + " already registered a survey named " + name);
    }
  }

  /// Takes no more declarations.
  synchronized void close() {
    closed = true;
  }

  /// The tools the part declared, in code point order of name.
  synchronized List<OfferedTool> tools() {
    return tools.values().stream().map(tool -> new OfferedTool(component, tool)).toList();
  }

  /// The solvers the part declared, in code point order of name.
  synchronized List<OfferedSolver> solvers() {
    return solvers.values().stream().map(solver -> new OfferedSolver(component, solver)).toList();
  }

  /// The surveys the part declared, in code point order of name.
  synchronized List<OfferedSurvey> surveys() {
    return List.copyOf(surveys.values());
  }

  /// A transitive export may expose the ID to Java, but only a direct requirement permits its use.
  private void validateAspect(ToolDeclaration tool, Pick pick, Aspect.Id id) {
    String owner = id.component();
    String key = owner + ":" + id.name().text();
    String use =
        component
            + " tool "
            + tool.name().text()
            + " pick "
            + pick.name().text()
            + " uses "
            + key
            + ". ";
    var direct = aspects.requires().get(component);
    if (direct == null) {
      throw new IllegalArgumentException(
          use + "Rebuild the binding to capture aspect registrations.");
    }
    if (!component.equals(owner) && !direct.contains(owner)) {
      throw new IllegalArgumentException(use + "Add " + owner + " to requires in component.json.");
    }
    if (!aspects.definitions().containsKey(key)) {
      var names =
          aspects.definitions().keySet().stream()
              .filter(name -> name.startsWith(owner + ":"))
              .sorted(CodePointOrder.INSTANCE)
              .toList();
      throw new IllegalArgumentException(
          use
              + owner
              + " does not define "
              + key
              + ". It defines "
              + (names.isEmpty() ? "no aspects" : String.join(", ", names))
              + ".");
    }
  }

  /// Rejects every listed kind that lacks a handled spatial member before publishing the tool.
  private void validateHandles(ToolDeclaration tool) {
    for (var name : tool.kinds()) {
      List<EditorResult.Kind> declared =
          kinds.stream().filter(kind -> kind.name().equals(name.text())).toList();
      if (declared.isEmpty()) {
        throw new IllegalArgumentException("unknown handled kind " + name.text());
      }
      for (EditorResult.Kind kind : declared) {
        for (var handle : tool.handles()) {
          String type = kind.members().get(handle.name().text());
          if (!"BOX".equals(type) && !"POSITIONS".equals(type)) {
            throw new IllegalArgumentException(
                name.text() + "." + handle.name().text() + " must be BOX or POSITIONS");
          }
        }
      }
    }
  }

  /// Refuses a declaration once the part's `register` has returned.
  private void open() {
    if (closed) {
      throw new IllegalStateException(
          component + " declared after its register returned, when the registry takes nothing");
    }
  }
}
