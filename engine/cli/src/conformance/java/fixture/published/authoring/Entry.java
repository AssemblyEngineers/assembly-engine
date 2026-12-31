package fixture.published.authoring;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.ValueAnswer;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.ValueKey;

/// Read every written source, even when the first answer is stale.
public final class Entry implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("set"),
            List.of(new Name("unit")),
            (problem, _) -> {
              var sources = new Name("sources");
              var key = new ValueKey("test.spark", new Name("level"), ValueKey.Type.INTEGER, 1);
              long level = 1;
              if (problem.element().has(sources)) {
                for (int i = 0; i < problem.element().count(sources); i++) {
                  var answer =
                      problem.value(problem.reference(sources, i), key, Problem.ValueMode.REQUIRED);
                  if (answer instanceof ValueAnswer.IntegerValue number) level += number.value();
                }
              }
              var member = new Name("result");
              problem.publish(member, key, new ValueAnswer.IntegerValue(level));
              byte revision = (byte) problem.element().integer(new Name("revision"));
              return new Solution(
                  member, ByteBuffer.wrap(new byte[] {revision}), "unit", List.of());
            }));
  }
}
