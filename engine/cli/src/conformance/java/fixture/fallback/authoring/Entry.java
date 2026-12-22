package fixture.fallback.authoring;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;

/// Reports what a solver is told of a `post`, one line for each way of reading it, so that a case's
/// file states the defaults it was given. The report follows the digests the lowerer compares, 32
/// bytes each.
public final class Entry implements Authoring {
  private static final Member STYLE = Member.optional(new Name("style"), Member.Type.ELEMENT);
  private static final Member KIT = Member.optional(Member.kitFile(new Name("kit")));
  private static final Member NOTES = Member.optional(new Name("notes"), Member.Type.DATA_FILE);
  private static final Member WIDTH = Member.optional(new Name("width"), Member.Type.INTEGER);

  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("report"),
            List.of(new Name("post")),
            (problem, _) -> {
              Element post = problem.element();
              return answer(
                  report(problem),
                  post.digest(),
                  post.digestOf(STYLE.name()),
                  post.dataFileDigest(KIT.name()),
                  post.dataFileDigest(NOTES.name()));
            }));
    registry.solver(
        new SolverDeclaration(
            new Name("survey"),
            List.of(new Name("style")),
            (problem, _) -> answer("", problem.element().digest())));
  }

  private static Solution answer(String report, ByteBuffer... digests) {
    var text = report.getBytes(StandardCharsets.UTF_8);
    var payload = ByteBuffer.allocate(digests.length * 32 + text.length);
    for (ByteBuffer digest : digests) {
      payload.put(digest);
    }
    payload.put(text).flip();
    return new Solution(new Name("answer"), payload, "Reported", List.of());
  }

  private static String report(Problem problem) {
    Element post = problem.element();
    Name style = post.elementOrDefault(STYLE);
    var report = new StringBuilder();
    line(report, "style", style.text());
    line(report, "height", problem.named(style).integer(new Name("height")));
    // The style leaves its own width out.
    line(report, "width", problem.named(style).integerOrDefault(WIDTH));
    line(report, "notes", text(post.dataFileOrDefault(NOTES)));
    line(report, "kit", post.kitOrDefault(KIT).sections().get(0).text());
    line(report, "written", post.has(STYLE.name()) + " " + post.has(KIT.name()));
    return report.toString();
  }

  private static void line(StringBuilder report, String name, Object value) {
    report.append(name).append(' ').append(value).append('\n');
  }

  private static String text(ByteBuffer bytes) {
    return StandardCharsets.UTF_8.decode(bytes).toString().strip();
  }
}
