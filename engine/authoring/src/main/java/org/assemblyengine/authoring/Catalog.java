package org.assemblyengine.authoring;

import java.util.List;
import java.util.Optional;
import java.util.SortedMap;
import org.assemblyengine.extension.api.Name;

/// What the loaded parts of a site offer: their tools and solvers, each known by its component's id
/// and its name. A worker loads its parts once, so one catalog serves every session and solve of
/// the worker, and a tool stays loaded from one session to the next.
public final class Catalog {
  private final List<String> parts;
  private final List<OfferedTool> tools;
  private final List<OfferedSolver> solvers;
  private final SortedMap<String, PartClassLoader> loaders;
  private final Calls calls;

  /// A catalog of loaded parts, with the class loader of each part by component id and the calls
  /// every session and solve of the worker shares.
  Catalog(
      List<String> parts,
      List<OfferedTool> tools,
      List<OfferedSolver> solvers,
      SortedMap<String, PartClassLoader> loaders,
      Calls calls) {
    this.parts = List.copyOf(parts);
    this.tools = List.copyOf(tools);
    this.solvers = List.copyOf(solvers);
    this.loaders = loaders;
    this.calls = calls;
  }

  /// The ids of the components whose parts are loaded, in code point order.
  public List<String> parts() {
    return parts;
  }

  /// Every tool, in code point order of component id and then of name.
  public List<OfferedTool> tools() {
    return tools;
  }

  /// Every solver, in code point order of component id and then of name.
  public List<OfferedSolver> solvers() {
    return solvers;
  }

  /// The tool a component's part registered under a name, if any.
  public Optional<OfferedTool> tool(String component, Name name) {
    return tools.stream()
        .filter(tool -> tool.component().equals(component))
        .filter(tool -> tool.declaration().name().equals(name))
        .findFirst();
  }

  /// The solver a component's part registered under a name, if any.
  public Optional<OfferedSolver> solver(String component, Name name) {
    return solvers.stream()
        .filter(solver -> solver.component().equals(component))
        .filter(solver -> solver.declaration().name().equals(name))
        .findFirst();
  }

  /// The class loader of a component's part, which is the context class loader of a call into it.
  ClassLoader loader(String component) {
    PartClassLoader loader = loaders.get(component);
    if (loader == null) {
      throw new IllegalArgumentException("no part of " + component + " is loaded");
    }
    return loader;
  }

  /// The one way the worker calls into its parts.
  Calls calls() {
    return calls;
  }
}
