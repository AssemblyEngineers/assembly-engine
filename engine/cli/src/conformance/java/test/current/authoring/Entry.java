package test.current.authoring;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.DesignKey;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.DesignValue;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;

/// The copy solver deliberately trusts the input that the engine admitted.
public final class Entry implements Authoring {
  private static final Name LINE = new Name("line");
  private static final Name SOURCE = new Name("source");
  private static final Name OFFSET = new Name("offset");

  @Override
  public void register(AuthoringRegistry registry) {
    var kinds =
        List.of("guide", "plan", "copy", "plain", "many", "fallback").stream()
            .map(Name::new)
            .toList();
    registry.solver(new SolverDeclaration(LINE, kinds, (problem, _) -> solve(problem)));
  }

  private static Solution solve(Problem problem) {
    var target = problem.element();
    String name = target.name().text();
    if (!target.has(OFFSET)) return guide(problem);
    boolean many = name.equals("many");
    boolean fallback = name.equals("fallback");
    int count = target.has(SOURCE) ? (many ? target.count(SOURCE) : 1) : (fallback ? 1 : 0);
    int value = 0;
    for (int i = 0; i < count; i++) {
      var source =
          fallback && !target.has(SOURCE)
              ? new Name("guide")
              : many ? target.element(SOURCE, i) : target.element(SOURCE);
      value = problem.named(source).dataFile(LINE).get(1);
    }
    if (name.equals("b")) value = 0;
    if (name.equals("first")) value = 1;
    return copy(problem, count, value, many);
  }

  private static Solution copy(Problem problem, int count, int value, boolean many) {
    var target = problem.element();
    String name = target.name().text();
    var edits =
        target.integer(OFFSET) == value
            ? List.<Edit>of()
            : List.of(new Edit(OFFSET, Integer.toString(value)));
    var bytes = ByteBuffer.allocate(34 + 32 * count).put((byte) 1).put((byte) value);
    bytes.put(edits.isEmpty() ? target.digest() : problem.digestWith(edits));
    for (int i = 0; i < count; i++) {
      bytes.put(many ? target.digestOf(SOURCE, i) : target.digestOf(SOURCE));
    }
    if (name.equals("planner") && !target.has(LINE)) {
      return new Solution(LINE, bytes.flip(), name, List.of(), List.of(), followers(problem));
    }
    if (name.equals("request") && target.integer(OFFSET) == -1) {
      var addition =
          new DesignEdit.NewElement(
              "test.current",
              new Name("plan"),
              new Name("second"),
              List.of(new Edit(OFFSET, "0")),
              Optional.of("lines.ae"));
      return new Solution(
          LINE,
          bytes.flip(),
          name,
          List.of(),
          List.of(),
          List.of(new DesignEdit.Members(edits), addition));
    }
    return new Solution(
        LINE,
        bytes.flip(),
        name,
        List.of(),
        List.of(),
        edits.isEmpty() ? List.of() : List.of(new DesignEdit.Members(edits)));
  }

  private static List<DesignEdit> followers(Problem problem) {
    String component = "test.current";
    var kind = new Name("copy");
    var slot = new Name("slot");
    var link = new DesignLink(problem.element(), component, kind, SOURCE, List.of());
    var additions = new java.util.ArrayList<DesignEdit>();
    for (String name : List.of("a", "b")) {
      var follower = new Name(name);
      problem.requireUnlinked(link, new DesignKey(slot, new DesignValue.Word(follower)), follower);
      var members =
          List.of(
              Edit.word(SOURCE, problem.element().name()),
              Edit.word(slot, follower),
              new Edit(OFFSET, name.equals("a") ? "1" : "0"));
      additions.add(
          new DesignEdit.NewElement(component, kind, follower, members, Optional.of("lines.ae")));
    }
    return additions;
  }

  private static Solution guide(Problem problem) {
    var target = problem.element();
    if (target.name().text().equals("counter")) {
      int count = problem.peers(new Name("plan")).size();
      return new Solution(LINE, ByteBuffer.wrap(new byte[] {1, (byte) count}), "count", List.of());
    }
    int side = problem.setting(new Name("traffic"), new Name("side")).choice();
    problem.world().blockState(3, 64, 0);
    if (target.name().text().equals("guide") || target.name().text().equals("spare")) {
      problem.builders(List.of(new Position(3, 64, 0)));
    }
    if (target.name().text().equals("source")) problem.peers(new Name("copy"));
    if (target.name().text().equals("root")) problem.peers(new Name("plain"));
    if (target.name().text().equals("empty")
        || (target.name().text().equals("other") && !problem.peers(new Name("marker")).isEmpty())) {
      return new Solution(new Name("note"), ByteBuffer.wrap(new byte[] {1}), "note", List.of());
    }
    String history = target.has(LINE) ? "history " + target.dataFile(LINE).get(1) : "new";
    return new Solution(LINE, ByteBuffer.wrap(new byte[] {1, (byte) side}), history, List.of());
  }
}
