package test.line.authoring;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.DesignKey;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.DesignRow;
import org.assemblyengine.authoring.api.DesignValue;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolvedMember;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;

/// Only this fixture interprets the two gaps and the line that crosses the first one.
public final class Entry implements Authoring {
  private static final String COVER = "test.cover";
  private static final Name ON = new Name("on");
  private static final Name FROM = new Name("from");
  private static final Name TO = new Name("to");
  private static final Name FROM_AT = new Name("from_at");
  private static final Name TO_AT = new Name("to_at");
  private static final Name ACROSS = new Name("across");
  private static final Name SLOT = new Name("slot");
  private static final Name MODE = new Name("mode");
  private static final Name SOURCE = new Name("source");
  private static final List<Name> MEMBERS = List.of(FROM, TO, FROM_AT, TO_AT, ACROSS);
  private static final List<String> MODES =
      List.of(
          "inspect",
          "assert",
          "duplicate",
          "two",
          "wrong",
          "legacy",
          "absent",
          "unkeyed",
          "keyed",
          "exhausted",
          "collision",
          "probe",
          "watch",
          "fresh",
          "exact",
          "report",
          "review",
          "manual");

  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("line"),
            List.of(new Name("line"), new Name("relay")),
            (problem, _) -> solve(problem)));
  }

  /// Other lines can be ordinary jobs before or after the main solve in a batch.
  private static Solution solve(Problem problem) {
    var target = problem.element();
    String name = target.name().text();
    if (name.equals("b")) {
      problem.incoming(link(target, "cap"));
      var edits = List.of(Edit.word(SOURCE, new Name("a")));
      var answer = problem.digestWith(edits);
      return new Solution(
          new Name("answer"),
          answer,
          "Connect b",
          List.of(),
          List.of(),
          List.of(new DesignEdit.Members(edits)),
          List.of(new SolvedMember(new Name("history"), answer)));
    }
    String mode = target.has(MODE) ? MODES.get(target.choice(MODE)) : "";
    if (name.equals("first")) {
      var first = problem.firstBlocks(List.of(new Position(3, 64, 0)));
      return solved(problem, List.of(), "Read first block", Boolean.toString(!first.isEmpty()));
    }
    if (name.equals("reader")) {
      int choice = problem.named(target.element(SOURCE)).choice(MODE);
      return solved(problem, List.of(), "Read choice", Integer.toString(choice));
    }
    if (mode.equals("watch")) problem.incoming(link(target, "cap"));
    if (mode.equals("watch") || name.equals("observer")) {
      var marker = problem.peers(new Name("marker")).getFirst();
      return solved(problem, List.of(), "Observed marker", Boolean.toString(marker.has(SOURCE)));
    }
    if (mode.equals("probe")) {
      problem.incoming(link(target, "cap"));
      return probe(problem);
    }
    if (name.equals("anchor")) return probe(problem);
    if (mode.equals("inspect")) {
      problem.incoming(link(target, "cap"));
      return solved(problem, List.of(), "Inspected", "");
    }
    if (mode.equals("duplicate")) {
      var manual = sleeve(new Name("manual"), "main", false);
      return solved(problem, List.of(manual), "Added another cover", "");
    }
    if (name.equals("rack")) return pins(problem, mode);
    if (name.equals("main")) return gaps(problem, mode);
    if (name.equals("under")) return crossing(problem);
    return solved(problem, List.of(), "Checked line", "");
  }

  /// Propose each pin once. A report of an earlier pin never authorizes another edit.
  private static Solution pins(Problem problem, String mode) {
    var rack = problem.element();
    var history = new Name("history");
    boolean review = mode.equals("review") || mode.equals("report");
    if (review) {
      var link = new DesignLink(rack, "test.line", new Name("pin"), ON, List.of());
      problem.reportPrevious(
          link, new Name("old"), new DesignKey(SLOT, new DesignValue.Word(new Name("side"))));
    }
    var additions = new ArrayList<DesignEdit>();
    String names = review ? "old" : "";
    if (rack.has(history)) {
      names = StandardCharsets.UTF_8.decode(rack.dataFile(history)).toString();
    } else if (!mode.equals("review")) {
      var name = new Name("new");
      if (mode.equals("exact")) problem.requireUnusedOrExact(name);
      else if (!mode.equals("manual")) problem.requireUnused(name);
      additions.add(
          new DesignEdit.NewElement(
              "test.line",
              new Name("pin"),
              name,
              List.of(Edit.word(ON, rack.name()), Edit.word(SLOT, new Name("top"))),
              Optional.of("covers.ae")));
      names = review ? "old,new" : "new";
    }
    var data = StandardCharsets.UTF_8.encode(names);
    return new Solution(
        new Name("answer"),
        data,
        "Checked pins",
        List.of(),
        List.of(new StoreFile(new StoreName(Optional.of(rack.name()), "intervals"), data)),
        additions,
        List.of(new SolvedMember(history, data)));
  }

  private static DesignLink link(Element subject, String kind) {
    return new DesignLink(subject, COVER, new Name(kind), ON, MEMBERS);
  }

  /// The same read is possible in a guarded solve and in an ordinary job of a guarded batch.
  private static Solution probe(Problem problem) {
    var target = problem.element();
    ByteBuffer data;
    if (target.has(SOURCE)) {
      var source = problem.named(target.element(SOURCE));
      data = source.name().text().equals("trim") ? flag(source.has(ON)) : source.digestOf(ON);
    } else {
      var cells = List.of(new Position(3, 64, 0));
      var others = problem.builders(cells);
      var own = problem.ownBlocks(cells);
      data = flag(!others.isEmpty() || !own.isEmpty());
    }
    return new Solution(
        new Name("answer"),
        data,
        "Probed",
        List.of(),
        List.of(),
        List.of(),
        List.of(new SolvedMember(new Name("history"), data)));
  }

  private static ByteBuffer flag(boolean present) {
    return ByteBuffer.wrap(new byte[] {(byte) (present ? 1 : 0)});
  }

  /// Record the covered intervals as they will stand after the proposed additions.
  private static Solution gaps(Problem problem, String mode) {
    var target = problem.element();
    var caps = problem.incoming(link(target, "cap"));
    var sleeves = link(target, "sleeve");
    var existing = problem.incoming(sleeves);
    var peers = problem.peers(new Name("line"));
    if (mode.equals("legacy")) problem.namedBy(ON);
    if (mode.equals("exhausted")) problem.firstUnused(List.of(new Name("main")));
    var additions = new ArrayList<DesignEdit>();
    var names = new ArrayList<Name>();
    var all = new ArrayList<>(caps);
    all.addAll(existing);
    boolean first = covers(all, 2, 4);
    boolean second = covers(all, 8, 10);
    if (!first && List.of("two", "keyed", "unkeyed").contains(mode)) {
      var west = new Name("west");
      additions.add(sleeve(west, "main", true));
      names.add(west);
      first = true;
    }
    if (!second && !mode.equals("absent")) {
      Name east = problem.firstUnused(List.of(new Name("east"), new Name("spare")));
      additions.add(sleeve(east, "main", false));
      names.add(east);
      second = true;
    }
    if (mode.equals("collision")) additions.add(sleeve(new Name("oak"), "main", false));
    if (!mode.equals("wrong")) problem.predictLinks(sleeves, names);
    if (!names.isEmpty()) conditions(problem, mode, names);
    String summary =
        peers.stream().anyMatch(peer -> peer.name().text().equals("under"))
            ? warning(caps)
            : "Checked gaps";
    return solved(problem, additions, summary, first + "," + second);
  }

  /// The creation condition is separate from the continuing design question.
  private static void conditions(Problem problem, String mode, List<Name> additions) {
    var link = new DesignLink(problem.element(), COVER, new Name("sleeve"), ON, List.of());
    if (mode.equals("assert") || mode.equals("unkeyed")) problem.requireUnlinked(link, additions);
    if (mode.equals("keyed")) {
      for (var name : additions) {
        var slot = new Name(name.text().equals("west") ? "side" : "top");
        problem.requireUnlinked(link, new DesignKey(SLOT, new DesignValue.Word(slot)), name);
      }
    }
  }

  /// A cover may give stations or coordinates. A coordinate's first entry is the station here.
  private static boolean covers(List<DesignRow> rows, int start, int end) {
    return rows.stream()
        .anyMatch(row -> station(row, FROM, FROM_AT) == start && station(row, TO, TO_AT) == end);
  }

  private static long station(DesignRow row, Name integer, Name coordinates) {
    if (row.written().get(integer) instanceof DesignValue.IntegerValue value) return value.value();
    if (row.written().get(coordinates) instanceof DesignValue.Integers values
        && !values.values().isEmpty()) return values.values().getFirst();
    return -1;
  }

  private static DesignEdit.NewElement sleeve(Name name, String owner, boolean west) {
    var members = new ArrayList<Edit>();
    members.add(Edit.word(ON, new Name(owner)));
    if (west) {
      members.add(new Edit(FROM, "2"));
      members.add(new Edit(TO, "4"));
      members.add(Edit.word(SLOT, new Name("side")));
    } else {
      members.add(new Edit(FROM_AT, "[8,1,0]"));
      members.add(new Edit(TO_AT, "[10,1,0]"));
      members.add(Edit.word(SLOT, new Name("top")));
    }
    return new DesignEdit.NewElement(
        COVER, new Name("sleeve"), name, members, Optional.of("covers.ae"));
  }

  /// Read a returned peer's design references as well as the target's empty answer.
  private static Solution crossing(Problem problem) {
    var own = problem.incoming(link(problem.element(), "cap"));
    var main =
        problem.peers(new Name("line")).stream()
            .filter(peer -> peer.name().text().equals("main"))
            .findFirst()
            .orElseThrow();
    var caps = problem.incoming(link(main, "cap"));
    return solved(problem, List.of(), warning(caps), Integer.toString(own.size()));
  }

  private static String warning(List<DesignRow> caps) {
    for (var row : caps) {
      if (station(row, FROM, FROM_AT) > 3 || station(row, TO, TO_AT) < 3) continue;
      if (!(row.written().get(ACROSS) instanceof DesignValue.Words names)
          || !names.values().contains(new Name("under"))) {
        return row.name().text() + " omits under from across";
      }
    }
    return "Checked crossing";
  }

  /// The two files share the same payload and observations. The store is part of the review.
  private static Solution solved(
      Problem problem, List<DesignEdit> additions, String summary, String intervals) {
    var target = problem.element();
    var digest = target.digest();
    byte[] suffix = intervals.getBytes(StandardCharsets.UTF_8);
    var data =
        ByteBuffer.allocate(digest.remaining() + suffix.length).put(digest).put(suffix).flip();
    var store = new StoreFile(new StoreName(Optional.of(target.name()), "intervals"), data);
    return new Solution(
        new Name("answer"),
        data,
        summary,
        List.of(),
        List.of(store),
        additions,
        List.of(new SolvedMember(new Name("history"), data)));
  }
}
