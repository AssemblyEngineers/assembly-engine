package org.assemblyengine.authoring;

import java.util.List;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.SurveyDeclaration;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.authoring.kernel.KernelTool;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult;

/// The registry one part declares its tools, solvers and surveys to. A name is unique among a
/// part's tools, among its solvers and among its surveys, and the registry takes nothing once the
/// part's `register` has returned.
final class Registrar implements AuthoringRegistry {
  private final String component;
  private final List<EditorResult.Kind> kinds;
  private final SortedMap<String, ToolDeclaration> tools = new TreeMap<>(CodePointOrder.INSTANCE);
  private final SortedMap<String, SolverDeclaration> solvers =
      new TreeMap<>(CodePointOrder.INSTANCE);
  private final SortedMap<String, OfferedSurvey> surveys = new TreeMap<>(CodePointOrder.INSTANCE);
  // Written by the worker's thread after `register` returns, and read on whatever thread the part
  // calls from later.
  private volatile boolean closed;

  Registrar(String component, List<EditorResult.Kind> kinds) {
    this.component = component;
    this.kinds = kinds;
  }

  @Override
  public synchronized void tool(ToolDeclaration tool) {
    Objects.requireNonNull(tool, "a tool needs a declaration");
    open();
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
  void close() {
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
