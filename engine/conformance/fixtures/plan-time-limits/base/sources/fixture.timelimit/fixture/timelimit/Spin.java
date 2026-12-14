package fixture.timelimit;

import java.util.List;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;

/// The lowerer of `spin`, which loops and never returns. The loop reads nothing and takes no clock,
/// so how long a plan stays in it depends on nothing but the process that runs it.
final class Spin implements Lowerer {
  @Override
  public List<Form> lower(Element element) {
    while (true) {
      // Nothing ends the loop but the end of the process.
    }
  }
}
