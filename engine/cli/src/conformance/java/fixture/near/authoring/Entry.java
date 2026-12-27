package fixture.near.authoring;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;

/// Save the own digest and the ordered matches. The shape cases also use the neighbor's footprint.
public final class Entry implements Authoring {
  private static final Name AT = new Name("at");
  private static final Name WIDTH = new Name("width");
  private static final Name ANSWER = new Name("answer");

  @Override
  public void register(AuthoringRegistry registry) {
    for (String kind :
        List.of("trace", "fixed", "covered", "uncovered", "shape", "deck", "faulty")) {
      var name = new Name(kind);
      registry.solver(
          new SolverDeclaration(name, List.of(name), (problem, _) -> solve(problem, name)));
    }
  }

  /// The width of the middle element at the crossing depends on its other end.
  private static Outcome solve(Problem problem, Name kind) {
    var subject = problem.element();
    var peers = problem.peersNear(kind, List.of(subject.box(AT)));
    var names = String.join(",", peers.stream().map(peer -> peer.name().text()).toList());
    if (subject.name().text().equals("a") && !peers.isEmpty()) {
      // The negative control deliberately omits the question about the middle trace.
      if (kind.text().equals("faulty")) names = names + ":" + peers.getFirst().integer(WIDTH);
      if (kind.text().equals("shape") || kind.text().equals("deck")) {
        names = names + ":" + shape(problem, kind, peers.getFirst());
      }
    }
    var own = subject.digest();
    var text = names.getBytes(StandardCharsets.UTF_8);
    var bytes = ByteBuffer.allocate(own.remaining() + text.length).put(own).put(text).flip();
    return new Solution(ANSWER, bytes, "Asked", List.of());
  }

  /// The taper starts at the far junction and reaches full width after 80 stations.
  private static long shape(Problem problem, Name kind, Element middle) {
    long width = middle.integer(WIDTH);
    long least = width;
    for (var other : problem.peersNear(middle, kind)) {
      // The crossing itself is not the far junction that sets the taper.
      if (kind.text().equals("deck") && other.box(AT).min().x() != middle.box(AT).max().x()) {
        continue;
      }
      least = Math.min(least, other.integer(WIDTH));
    }
    if (kind.text().equals("shape")) return least;
    long end = least / 2;
    return end + ((width / 2 - end) * 30 + 40) / 80;
  }
}
