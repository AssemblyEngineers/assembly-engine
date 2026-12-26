package fixture.peers.authoring;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Name;

/// Solves a deck against the piers and a pier against the decks, so that the two kinds ask for each
/// other. The payload is the digest of the target, then a line for each peer with its name, its own
/// digest and the west edge of its box.
public final class Entry implements Authoring {
  private static final Name AT = new Name("at");

  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(solver("deck", "pier"));
    registry.solver(solver("pier", "deck"));
  }

  private static SolverDeclaration solver(String solves, String asks) {
    return new SolverDeclaration(
        new Name(solves),
        List.of(new Name(solves)),
        (problem, _) -> solve(problem, new Name(asks)));
  }

  private static Outcome solve(Problem problem, Name asked) {
    var lines = new StringBuilder();
    for (var peer : problem.peers(asked)) {
      var digest = peer.digest();
      var bytes = new byte[digest.remaining()];
      digest.get(bytes);
      lines
          .append(peer.name().text())
          .append(' ')
          .append(java.util.HexFormat.of().formatHex(bytes))
          .append(' ')
          .append(peer.box(AT).min().x())
          .append('\n');
    }
    var own = problem.element().digest();
    var text = lines.toString().getBytes(StandardCharsets.UTF_8);
    var payload = ByteBuffer.allocate(own.remaining() + text.length).put(own).put(text).flip();
    return new Solution(new Name("answer"), payload, "Asked", List.of());
  }
}
