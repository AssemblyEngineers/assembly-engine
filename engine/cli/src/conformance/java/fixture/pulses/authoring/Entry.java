package fixture.pulses.authoring;

import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// A stopped solve names the interval and the member the author can change.
public final class Entry implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("pace"),
            List.of(new Name("pulse")),
            (_, _) -> {
              var box = new Box(new Position(2, 4, 6), new Position(3, 4, 6));
              var subject = new StopSubject(new Name("tick"), new Name("rate"));
              String reason = "The interval is too short for two pulses.";
              return new Stopped(
                  "The pulse could not be placed.", List.of(new Stop(reason, box, subject)));
            }));
  }
}
