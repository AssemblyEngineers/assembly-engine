package fixture.settings;

import java.util.List;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.extension.api.rule.WorldView;

/// The rule of `aborting`: it reads the radius, catches the exception of a read the site wrote no
/// block for, and throws another exception, which ends the plan.
final class Swallows implements Rule {
  @Override
  public List<String> check(Element element, WorldView view) {
    try {
      element.setting(Entry.RADIUS).integer();
    } catch (IllegalStateException absent) {
      // Nothing to do here.
    }

    throw new IllegalStateException("another exception");
  }
}
