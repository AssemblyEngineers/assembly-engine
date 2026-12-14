package org.assemblyengine.engine.registry.guarded;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PartKind;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.ReportDeclaration;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.RuleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.PartLowerer;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.report.ReportContributor;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;

/// The entry class of a component that `ComponentRegistryTest` packs into a jar, so that a load
/// registers a rule, a rule that names cells, a report contributor and a part lowerer whose code
/// the engine then calls. The class bytes are read from the test classpath, so it uses only the
/// extension API. Each of the four asks what it is given whether it equals itself and returns the
/// answer, unless the element's integer `mode` is 1, when it throws a checked exception that its
/// method does not declare. The rule that names cells is [Positioned], packed into the same jar,
/// because a component may not link a lambda.
public final class Entry implements Component, Rule, ReportContributor, PartLowerer {
  private Role body;

  @Override
  public void register(Registry registry) {
    body = registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));

    Name gadget = new Name("gadget");
    registry.elementKind(new ElementKind(gadget));
    registry.rule(new RuleDeclaration(gadget, new Name("probe"), 1, this));
    registry.rule(new RuleDeclaration(gadget, new Name("positioned"), 1, new Positioned()));
    registry.report(new ReportDeclaration(gadget, new Name("probe"), this));
    registry.partKind(new PartKind(new Name("piece"), List.of(), this));
  }

  @Override
  public List<String> check(Element element, WorldView view) {
    throwIfAsked(element, "rule");
    return List.of(seen(element), seen(view));
  }

  @Override
  public Report contribute(Element element, Facet planned) {
    throwIfAsked(element, "contributor");
    return new Report.Str(seen(element) + " " + seen(planned));
  }

  @Override
  public Map<Position, Part> lower(Element element) {
    throwIfAsked(element, "part lowerer");
    return Map.of(
        new Position(0, 0, 0),
        Part.of(body, seen(element), new BlockState("minecraft:stone", Map.of())));
  }

  static String seen(Object value) {
    Object same = value;
    return value.equals(same) ? "equal" : "unequal";
  }

  static void throwIfAsked(Element element, String who) {
    if (element.integer(new Name("mode")) == 1) {
      Entry.<RuntimeException>sneak(new Exception("thrown by the " + who));
    }
  }

  @SuppressWarnings("unchecked")
  private static <T extends Throwable> void sneak(Throwable thrown) throws T {
    throw (T) thrown;
  }
}
