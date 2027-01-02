package fixture.presence.authoring;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Name;

/// A supplied source is a switch. Its spelling and the existence of a target are immaterial.
public final class Entry implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("sound"),
            List.of(new Name("chime")),
            (problem, _) -> {
              byte present = (byte) (problem.element().has(new Name("source")) ? 1 : 0);
              return new Solution(
                  new Name("answer"), ByteBuffer.wrap(new byte[] {present}), "Sound", List.of());
            }));
  }
}
