package org.assemblyengine.engine.registry.isolation;

import fixture.dependency.Dependency;
import fixture.own.Own;
import fixture.reach.ReachSubject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.extension.api.Component;

/// A separate VM records the lookup routes of its actual launch mode.
public final class PlatformLookupProbe {
  private final List<String> cases;
  private final String mode;
  private final ComponentClassLoader component;
  private final Map<ClassLoader, String> routes;

  private PlatformLookupProbe(
      List<String> cases,
      String mode,
      ComponentClassLoader component,
      Map<ClassLoader, String> routes) {
    this.cases = cases;
    this.mode = mode;
    this.component = component;
    this.routes = routes;
  }

  /// Checks the routes and scanner in the launch mode named by the caller.
  public static void main(String[] args) throws Exception {
    String mode = args[0];
    List<String> cases = Files.readAllLines(Path.of(args[1]));
    var api = Component.class.getClassLoader();
    var own = new TreeMap<String, byte[]>();
    own.put(Own.class.getName(), bytes(Own.class));
    var dependency = new TreeMap<String, byte[]>();
    dependency.put(Dependency.class.getName(), bytes(Dependency.class));
    var exporter = new ComponentClassLoader("dependency", dependency);
    var component = new ComponentClassLoader("own", own);
    component.exportedBy(Dependency.class.getPackageName(), exporter);

    var subject = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    subject.put(ReachSubject.class.getName(), bytes(ReachSubject.class));
    if (Reach.check(subject).isPresent()) {
      throw new AssertionError("application class was checked as platform");
    }

    var probe =
        new PlatformLookupProbe(
            cases, mode, component, Map.of(api, "api", exporter, "dependency", component, "own"));
    probe.check("java.lang.String", "other");
    probe.check("java.sql.Driver", "other");
    probe.check(Component.class.getName(), "api");
    probe.check(Dependency.class.getName(), "dependency");
    probe.check(Own.class.getName(), "own");
    probe.check(EngineFault.class.getName(), "other");
    probe.check("fixture.absent.Missing", "other");

    if (component.loadClass(Component.class.getName()) != Component.class) {
      throw new AssertionError("API identity was not shared with the engine");
    }
    try {
      component.loadClass(EngineFault.class.getName());
      throw new AssertionError("component loader found an engine class");
    } catch (ClassNotFoundException expected) {
      // The API's loader is the engine's, and the component's loader reaches only the API through
      // it.
    }
  }

  /// Matches one observed platform origin and component result to a declared case.
  private void check(String name, String route) throws Exception {
    Class<?> platform = null;
    try {
      platform = Class.forName(name, false, ClassLoader.getPlatformClassLoader());
    } catch (ClassNotFoundException expected) {
      // The lookup can have no result.
    }
    ClassLoader source = platform == null ? null : platform.getClassLoader();
    String origin =
        platform == null
            ? "none"
            : source == null
                ? "bootstrap"
                : ClassLoader.getPlatformClassLoader().equals(source) ? "platform" : "application";
    String allow = Reach.platformClass(name).isPresent() ? "yes" : "no";
    String result;
    try {
      ClassLoader defining = component.loadClass(name).getClassLoader();
      result =
          defining == null
              ? "bootstrap"
              : ClassLoader.getPlatformClassLoader().equals(defining)
                  ? "platform"
                  : routes.getOrDefault(defining, "application");
    } catch (ClassNotFoundException expected) {
      result = "missing";
    }
    String observed = String.join(" ", mode, origin, route, allow, result);
    if (cases.stream().noneMatch(line -> line.startsWith(observed + " "))) {
      throw new AssertionError("no matching case: " + observed + " for " + name);
    }
    System.out.println(observed + " " + name);
  }

  private static byte[] bytes(Class<?> type) throws Exception {
    try (var in = type.getResourceAsStream("/" + type.getName().replace('.', '/') + ".class")) {
      return in.readAllBytes();
    }
  }
}
