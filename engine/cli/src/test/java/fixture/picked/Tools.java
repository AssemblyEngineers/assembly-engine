package fixture.picked;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.BoxGesture;
import org.assemblyengine.authoring.api.BoxInput;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.GestureInput;
import org.assemblyengine.authoring.api.Pick;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.RangeLine;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.authoring.api.ToolInputRefused;
import org.assemblyengine.authoring.api.ToolRange;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;

/// Tools that pick elements and record which of their methods ran and what each was given.
///
/// `names` overrides only `pick`, `elements` only `pickElements`, `both` both of them, and `bad`
/// refuses with texts that no refusal can hold.
public final class Tools implements Authoring {
  private static final String CALLBACK = "assembly.picked.callback";
  private static final Name ROAD = new Name("road");
  private static final Name SIGN = new Name("sign");
  private static final Name STATION = new Name("station");

  @Override
  public void register(AuthoringRegistry registry) {
    for (String mode : List.of("names", "elements", "both", "bad")) {
      registry.tool(
          new ToolDeclaration(
              new Name(mode),
              List.of(ROAD),
              List.of(),
              new Picking(mode),
              List.of(
                  new Pick(new Name("targets"), List.of(ROAD, SIGN, new Name("cells")), 0, 2),
                  new Pick(new Name("crossing"), List.of(ROAD), 1, 1),
                  new Pick(new Name("many"), List.of(ROAD), 0, 64)),
              List.of(new ToolRange(STATION)),
              Optional.of(new BoxGesture())));
    }
  }

  /// Opens a session of one mode.
  public record Picking(String mode) implements Tool {
    @Override
    public Session begin(Element element) {
      System.setProperty(CALLBACK, "begin " + Read.element(element));
      return session(new Proposal(List.of()), element.digest());
    }

    @Override
    public Session scratch(Name kind, Name element) {
      var path = new Edit(new Name("path"), "[[0, 1, 0], [1, 1, 0]]");
      return session(new Proposal(List.of(path)), ByteBuffer.allocate(0));
    }

    /// `begun` is the digest of the element the session began on, empty for a new one.
    private Session session(Proposal proposal, ByteBuffer begun) {
      return switch (mode) {
        case "names" -> new Names(proposal);
        case "elements" -> new Elements(proposal, begun);
        case "both" -> new Both(proposal, begun);
        default -> new Bad(proposal);
      };
    }
  }

  /// A session whose state is its proposal and the line of the road it follows.
  public static class Base implements Session {
    private final Proposal proposal;
    List<RangeLine> lines = List.of();

    Base(Proposal proposal) {
      this.proposal = proposal;
    }

    @Override
    public State state() {
      return new State(List.of(), proposal, List.of(), lines);
    }

    @Override
    public State move(Name handle, int index, Point to) {
      return state();
    }

    @Override
    public State insert(Name handle, int index, Point at) {
      return state();
    }

    @Override
    public State remove(Name handle, int index) {
      return state();
    }

    @Override
    public State range(Name range, Rational from, Rational to) {
      return state();
    }

    @Override
    public State gesture(GestureInput input) {
      return state();
    }

    @Override
    public Proposal commit() {
      return proposal;
    }

    @Override
    public void cancel() {}
  }

  /// A session that knows a selection only by its names.
  public static final class Names extends Base {
    Names(Proposal proposal) {
      super(proposal);
    }

    @Override
    public State pick(Name pick, List<Name> elements) {
      System.setProperty(CALLBACK, "pick " + pick.text() + " " + Read.names(elements));
      return state();
    }
  }

  /// A session that reads what was picked and follows the first road.
  public static class Elements extends Base {
    private final ByteBuffer begun;

    Elements(Proposal proposal, ByteBuffer begun) {
      super(proposal);
      this.begun = begun;
    }

    @Override
    public State pickElements(Name pick, List<Element> elements) {
      requireUnmodifiable(elements);
      System.setProperty(CALLBACK, "pickElements " + pick.text() + " " + described(pick, elements));
      if (elements.stream().anyMatch(element -> element.name().text().equals("own"))) {
        throw new ToolInputRefused(
            "This bridge has a path of its own. Remove the path to put it on a road.");
      }
      lines = line(elements);
      return state();
    }

    @Override
    public State range(Name range, Rational from, Rational to) {
      if (from.equals(to)) {
        throw new ToolInputRefused("A span needs two stations.");
      }
      if (from.numerator() < 0) {
        throw new ToolInputRefused();
      }
      return state();
    }

    @Override
    public State gesture(GestureInput input) {
      var box = (BoxInput) input;
      if (box.first().equals(box.second())) {
        throw new ToolInputRefused("A box needs two corners.");
      }
      return state();
    }

    private static void requireUnmodifiable(List<Element> elements) {
      try {
        elements.add(null);
        throw new AssertionError("the selection can be changed");
      } catch (UnsupportedOperationException expected) {
        // The list is the Engine's own.
      }
    }

    private String described(Name pick, List<Element> elements) {
      if (pick.text().equals("many")) {
        var width = Member.optional(new Name("width"), Member.Type.INTEGER);
        long widths = elements.stream().mapToLong(road -> road.integerOrDefault(width)).sum();
        return "count="
            + elements.size()
            + " first="
            + elements.getFirst().name().text()
            + " last="
            + elements.getLast().name().text()
            + " widths="
            + widths;
      }
      return elements.stream().map(this::described).collect(Collectors.joining(", ", "[", "]"));
    }

    private String described(Element element) {
      String read = Read.element(element);
      if (!begun.hasRemaining() || !element.name().text().equals("drawn")) {
        return read;
      }
      return read + (element.digest().equals(begun) ? " as-begun" : " changed");
    }

    private static List<RangeLine> line(List<Element> elements) {
      if (elements.isEmpty() || elements.getFirst().name().text().equals("post")) {
        return List.of();
      }
      List<Position> points = elements.getFirst().positions(new Name("path"));
      var path = new Path(points, points.stream().map(point -> 0L).toList(), Path.Laying.SEGMENTED);
      return List.of(new RangeLine(STATION, 0, path.cells(0).stream().map(Path.Cell::at).toList()));
    }
  }

  /// A session that reads elements and says why it cannot take names alone.
  public static final class Both extends Elements {
    Both(Proposal proposal, ByteBuffer begun) {
      super(proposal, begun);
    }

    @Override
    public State pick(Name pick, List<Name> elements) {
      System.setProperty(CALLBACK, "pick " + pick.text() + " " + Read.names(elements));
      throw new ToolInputRefused("This tool needs the road itself.");
    }
  }

  /// A session whose refusals carry texts that the constructor refuses, chosen by the range.
  public static final class Bad extends Base {
    Bad(Proposal proposal) {
      super(proposal);
    }

    @Override
    public State range(Name range, Rational from, Rational to) {
      String text =
          switch ((int) from.numerator()) {
            case 1 -> "x".repeat(201);
            case 2 -> "two\nlines";
            case 3 -> "half " + (char) 0xD800;
            default -> "";
          };
      throw new ToolInputRefused(text);
    }
  }

  /// Writes out what an element gives to a part that knows its kind.
  static final class Read {
    private Read() {}

    static String names(List<Name> names) {
      return names.stream().map(Name::text).collect(Collectors.joining(","));
    }

    static String element(Element element) {
      // An element is the worker's own object, so no component's classes come with it.
      boolean foreign =
          !Objects.equals(element.getClass().getClassLoader(), Element.class.getClassLoader());
      String members = element.name().text().equals("post") ? sign(element) : road(element);
      return element.name().text() + members + (foreign ? " foreign" : "");
    }

    private static String sign(Element element) {
      var height = Member.optional(new Name("height"), Member.Type.INTEGER);
      var size = Member.optional(new Name("size"), Member.Type.INTEGER);
      return "{height="
          + element.integerOrDefault(height)
          + " size="
          + element.integerOrSetting(size)
          + "}";
    }

    private static String road(Element element) {
      var width = Member.optional(new Name("width"), Member.Type.INTEGER);
      var lanes = Member.optional(new Name("lanes"), Member.Type.INTEGER);
      var edge = Member.optional(new Name("edge"), Member.Type.DATA_FILE);
      var surface = new Name("surface");
      var next = new Name("next");
      String path =
          element.positions(new Name("path")).stream()
              .map(at -> "(" + at.x() + " " + at.y() + " " + at.z() + ")")
              .collect(Collectors.joining());
      return "{path="
          + path
          + " width="
          + element.integerOrDefault(width)
          + " lanes="
          + element.integerOrSetting(lanes)
          + " surface="
          + (element.has(surface) ? text(element.dataFile(surface)) : "-")
          + " edge="
          + text(element.dataFileOrDefault(edge))
          + " next="
          + (element.has(next) ? named(element, next) : "-")
          + "}";
    }

    /// The name an element holds, which is all it gives of the element named.
    private static String named(Element element, Name member) {
      String name = element.element(member).text();
      try {
        element.feature(member, new Name("length"));
        return name + " feature=read";
      } catch (IllegalStateException expected) {
        return name + " feature=refused";
      }
    }

    private static String text(ByteBuffer bytes) {
      return StandardCharsets.UTF_8.decode(bytes).toString();
    }
  }
}
