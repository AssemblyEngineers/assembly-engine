package org.assemblyengine.authoring;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.UndeclaredThrowableException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.SortedMap;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.SocketFacts;
import org.assemblyengine.engine.solve.LockedComponent;

/// Loads the authoring parts of a load that registered: every part is judged by the part rules
/// before any class of any part loads, and only when none breaks one does each part get its class
/// loader and its entry constructed and registered, once, in code point order of component id.
public final class AuthoringParts {
  private static final Comparator<Finding> ORDER =
      Comparator.comparing((Finding finding) -> finding.code().text(), CodePointOrder.INSTANCE)
          .thenComparing(finding -> finding.cause().text(), CodePointOrder.INSTANCE)
          .thenComparing(AuthoringParts::path, CodePointOrder.INSTANCE)
          .thenComparing(AuthoringParts::named, CodePointOrder.INSTANCE);

  private AuthoringParts() {}

  /// Loads the parts of a load's components, which [org.assemblyengine.engine.Engine] gives for a
  /// load that registered with no finding and nothing thrown.
  ///
  /// @param components every component of the load, in code point order of id
  public static PartsLoad load(List<LockedComponent> components, List<EditorResult.Kind> kinds) {
    return load(components, kinds, EditorResult.Aspects.UNAVAILABLE);
  }

  /// Loads one checked generation. A capture without aspect facts can serve kind-only tools.
  public static PartsLoad load(
      List<LockedComponent> components,
      List<EditorResult.Kind> kinds,
      EditorResult.Aspects aspects) {
    return load(components, kinds, aspects, SocketFacts.Batch.UNAVAILABLE);
  }

  /// Pair the authoring batch with this registration's checked openings.
  public static PartsLoad load(
      List<LockedComponent> components,
      List<EditorResult.Kind> kinds,
      EditorResult.Aspects aspects,
      SocketFacts.Batch sockets) {
    SortedMap<String, Cause> broken = PartRules.broken(components);
    if (!broken.isEmpty()) {
      var findings = new ArrayList<Finding>();
      for (LockedComponent component : components) {
        Cause cause = broken.get(component.id());
        if (cause != null) {
          findings.add(finding(cause, component, reason(cause, component)));
        }
      }
      findings.sort(ORDER);
      return new PartsLoad.Refused(findings);
    }
    return register(components, PartLoaders.of(components), kinds, aspects, sockets);
  }

  /// Why no part built against the level can be loaded, or nothing when one can, for the command
  /// that adds a component before any worker has its part to judge.
  public static Optional<String> levelRefusal(String level) {
    return AuthoringLevel.refusal(level);
  }

  private static String reason(Cause cause, LockedComponent component) {
    return cause == Cause.UNSUPPORTED_API
        ? AuthoringLevel.refusal(component.authoring().orElseThrow().api()).orElseThrow()
        : "";
  }

  /// Constructs and registers the entry of each part, and ends the load at the first that throws.
  static PartsLoad register(
      List<LockedComponent> components,
      SortedMap<String, PartClassLoader> loaders,
      List<EditorResult.Kind> kinds,
      EditorResult.Aspects aspects) {
    return register(components, loaders, kinds, aspects, SocketFacts.Batch.UNAVAILABLE);
  }

  /// Check the level each registration claims before publishing any of the batch's offers.
  private static PartsLoad register(
      List<LockedComponent> components,
      SortedMap<String, PartClassLoader> loaders,
      List<EditorResult.Kind> kinds,
      EditorResult.Aspects aspects,
      SocketFacts.Batch engineSockets) {
    var calls = new Calls();
    var sockets = new SocketBatch();
    var findings = new ArrayList<Finding>();
    var tools = new ArrayList<OfferedTool>();
    var solvers = new ArrayList<OfferedSolver>();
    var surveys = new ArrayList<OfferedSurvey>();
    for (LockedComponent component : components) {
      PartClassLoader loader = loaders.get(component.id());
      if (loader == null) {
        continue;
      }
      String entry = component.authoring().orElseThrow().entry();
      var registrar = new Registrar(component.id(), kinds, aspects, sockets);
      Calls.Called<Boolean> called = calls.call(loader, () -> registered(entry, loader, registrar));
      registrar.close();
      if (called instanceof Calls.Called.Threw<Boolean>(Throwable thrown)
          && !SocketBatch.earlyRead(thrown)) {
        return new PartsLoad.Threw(
            thrown,
            finding(
                Cause.INVALID_ENTRY,
                component,
                "Loading it threw " + thrown.getClass().getName() + "."));
      }
      String level = component.authoring().orElseThrow().api();
      if (registrar.usesSockets() && !AuthoringLevel.supportsSockets(level)) {
        findings.add(
            finding(
                Cause.UNSUPPORTED_API,
                component,
                "It declares authoring API "
                    + level
                    + " but registers sockets. "
                    + "Declare authoring API 0.2."
                    + AuthoringLevel.SOCKETS
                    + " and lock the corrected jar of "
                    + component.id()
                    + "."));
      }
      tools.addAll(registrar.tools());
      solvers.addAll(registrar.solvers());
      surveys.addAll(registrar.surveys());
    }
    if (findings.isEmpty()) findings.addAll(sockets.finish(components, loaders, engineSockets));
    if (!findings.isEmpty()) return new PartsLoad.Refused(findings);
    return new PartsLoad.Loaded(
        new Catalog(List.copyOf(loaders.keySet()), tools, solvers, surveys, loaders, calls));
  }

  /// The AE8022 of one part, at its jar.
  private static Finding finding(Cause cause, LockedComponent component, String reason) {
    return new Finding.Named(
        Code.AUTHORING_PART,
        cause,
        new Place.WholeFile(component.path()),
        component.id(),
        FindingCells.NONE,
        reason);
  }

  /// Loads and initializes a part's entry class, constructs it with its constructor of no argument
  /// and calls its `register`. What the constructor throws is thrown as itself, not wrapped.
  private static boolean registered(String entry, ClassLoader loader, Registrar registrar)
      throws Exception {
    Class<?> type = Class.forName(entry, true, loader);
    Object constructed;
    try {
      constructed = type.getConstructor().newInstance();
    } catch (InvocationTargetException failed) {
      throw unwrapped(Objects.requireNonNull(failed.getCause(), "a constructor's failure"));
    }
    ((Authoring) constructed).register(registrar);
    return true;
  }

  /// What a constructor threw, as an exception the call can throw: an error is thrown here, and a
  /// throwable that is neither is wrapped, since no call can throw it bare.
  private static Exception unwrapped(Throwable thrown) {
    return switch (thrown) {
      case Exception exception -> exception;
      case Error error -> throw error;
      default -> new UndeclaredThrowableException(thrown);
    };
  }

  /// The path a finding is placed at; every finding of a part is placed at a whole jar.
  private static String path(Finding finding) {
    return switch (finding.place()) {
      case Place.WholeFile file -> file.path();
      case Place.Position position -> position.path();
      case Place.None _ -> "";
    };
  }

  /// The component a finding names, or empty when it names none.
  private static String named(Finding finding) {
    return switch (finding) {
      case Finding.Named named -> named.name();
      case Finding.Plain _ -> "";
    };
  }
}
