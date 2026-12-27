package fixture.fresh.authoring;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolvedMember;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.extension.api.Name;

/// A follower copies the source's saved width. Both jobs save a second member and write the same
/// store file. Only the source proposes a new span.
public final class Effects implements Authoring {
  private static final Name NEIGHBOR = new Name("neighbor");

  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("effects"), List.of(Entry.TRACE), (problem, _) -> solve(problem)));
  }

  private static Solution solve(Problem problem) {
    var target = problem.element();
    boolean follower = target.has(NEIGHBOR);
    long width =
        follower
            ? problem.named(target.element(NEIGHBOR)).dataFile(new Name("answer")).getLong(32)
            : target.integer(Entry.WIDTH);
    var answer = Entry.answer(target, width);
    var note = new SolvedMember(new Name("note"), ByteBuffer.wrap(new byte[] {7}));
    var store = new StoreFile(StoreName.parse("shared"), ByteBuffer.wrap(new byte[] {7}));
    var side =
        new DesignEdit.NewElement(
            "fixture.fresh",
            new Name("span"),
            new Name("side"),
            List.of(
                new Edit(new Name("left"), "0"),
                new Edit(new Name("right"), "4"),
                new Edit(Entry.WIDTH, "7")));
    return new Solution(
        answer.member(),
        answer.data(),
        answer.summary(),
        List.of(),
        List.of(store),
        follower ? List.of() : List.of(side),
        List.of(note));
  }
}
