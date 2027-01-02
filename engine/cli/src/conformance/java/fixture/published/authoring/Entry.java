package fixture.published.authoring;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.authoring.api.ValueAnswer;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.ValueKey;
import org.assemblyengine.extension.api.space.Position;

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
              byte revision = (byte) problem.element().integer(new Name("revision"));
              if (revision == 7 && problem.element().has(member)) level++;
              if (revision == 8) {
                problem.valueSources(new Name("unit"));
                problem.storeFile(StoreName.parse("shared"));
              }
              // A faulty producer omits its required publication.
              if (revision != 10) problem.publish(member, key, new ValueAnswer.IntegerValue(level));
              if (revision == 11 || revision == 12) {
                var file =
                    new StoreFile(
                        StoreName.parse("shared"), ByteBuffer.wrap(new byte[] {revision}));
                return new Solution(
                    member,
                    ByteBuffer.wrap(new byte[] {revision}),
                    "unit",
                    List.of(),
                    List.of(file),
                    List.of());
              }
              if (revision == 13) problem.firstBlocks(List.of(new Position(3, 64, 0)));
              if (revision == 9) {
                var addition =
                    new DesignEdit.NewElement(
                        "test.spark",
                        new Name("unit"),
                        new Name("c"),
                        List.of(new Edit(new Name("revision"), "1")));
                return new Solution(
                    member,
                    ByteBuffer.wrap(new byte[] {revision}),
                    "unit",
                    List.of(),
                    List.of(),
                    List.of(addition));
              }
              return new Solution(
                  member, ByteBuffer.wrap(new byte[] {revision}), "unit", List.of());
            }));
  }
}
