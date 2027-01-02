package org.assemblyengine.cli;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;

/// Writes the locked jar of a component of the stale solve fixtures from the case's `kinds.txt` and
/// `site.txt`: an engine entry that registers the case's kinds when the component owns them, each
/// lowering by the digests it reads, and an authoring entry that registers the component's solvers.
/// A test can ask for more in a line of its own of `kinds.txt`. A jar asked for nothing is the same
/// bytes whatever a test can ask for, so the job ids the cases expect stay.
final class StaleComponents {
  static final String OWNER = "test.chain";

  /// Has a lowerer refuse a negative width with a reason that holds half of a surrogate pair.
  static final String UNPAIRED = "unpaired";

  /// Has the authoring part print when it registers and when it solves, both from the calling
  /// thread and from one it starts.
  static final String ANNOUNCE = "announce";

  /// Has the authoring part propose design edits, which `Designing.java.txt` reads from the case's
  /// control files.
  static final String DESIGNS = "designs";

  /// Requests the newer authoring API and projects each member edit before returning it.
  static final String PROJECTED = "projected";

  /// Has a component's authoring part ask for the API that has `kitTakes`, for a case whose survey
  /// asks it with a `takes` or `require` step.
  private static final String KIT_QUERY = "kit_query";

  /// Has the authoring part of a component register a survey, which `Surveying.java.txt` declares:
  /// `survey ID NAME`.
  private static final String SURVEY = "survey ";

  /// Has the authoring part of a component register a tool for a kind, whose session takes no input
  /// and which `Idling.java.txt` declares: `tool ID NAME KIND`.
  private static final String TOOL = "tool ";

  /// Has a component register a group of settings with one optional integer: `settings ID GROUP
  /// NAME`.
  private static final String SETTINGS = "settings ";

  /// Has a component's descriptor require another: `requires ID REQUIRED`.
  private static final String REQUIRES = "requires ";

  /// Makes a component a block pack: `families ID JSON`, where the JSON, written without spaces, is
  /// its `families.json`.
  private static final String FAMILIES = "families ";

  private static final String PEER_AREA = "PEER_AREA";

  private static final String REFERS_NAME = "REFERS_NAME";

  private static final String DEFINES_NAME = "DEFINES_NAME";

  private static final String DEFAULT = "default:";

  private static final String ANNOUNCEMENT =
      """
        private static void announce(String stage) {
          System.out.println(stage);
          Thread started = new Thread(() -> System.out.println(stage + " on a started thread"));
          started.start();
          try {
            started.join();
          } catch (InterruptedException failure) {
            throw new IllegalStateException(failure);
          }
        }
      """;

  /// One cell on the floor of the site, and a span over the box named in place of `@SPAN@`.
  private static final String HANGING =
      """
            var at = new org.assemblyengine.extension.api.space.Position(1, 64, 1);
            var cell = new org.assemblyengine.extension.api.space.Box(at, at);
            var aside = new org.assemblyengine.extension.api.space.Position(2, 64, 1);
            var nowhere = new org.assemblyengine.extension.api.space.Box(aside, aside);
            var role =
                new org.assemblyengine.extension.api.Role(
                    new org.assemblyengine.extension.api.RoleName("chain:deck"),
                    org.assemblyengine.extension.api.SpatialClass.BODY,
                    org.assemblyengine.extension.api.Scope.UNSCOPED);
            var stone =
                new org.assemblyengine.extension.api.space.BlockState(
                    "minecraft:stone", java.util.Map.of());
            var part = org.assemblyengine.extension.api.lowering.Part.of(role, "deck", stone);
            return List.of(new Form.Solid(cell, part), new Form.Span(@SPAN@, "the deck"));
      """;

  /// A solid of the block at `@AT@`, for a cell that `kinds.txt` has a kind set.
  private static final String SOLID =
      """
      new Form.Solid(
          new org.assemblyengine.extension.api.space.Box(
              new org.assemblyengine.extension.api.space.Position(@AT@),
              new org.assemblyengine.extension.api.space.Position(@AT@)),
          org.assemblyengine.extension.api.lowering.Part.of(
              new org.assemblyengine.extension.api.Role(
                  new org.assemblyengine.extension.api.RoleName("chain:deck"),
                  org.assemblyengine.extension.api.SpatialClass.BODY,
                  org.assemblyengine.extension.api.Scope.UNSCOPED),
              "deck",
              new org.assemblyengine.extension.api.space.BlockState(
                  "minecraft:@BLOCK@", java.util.Map.of(@PROPERTY@))))\
      """;

  private StaleComponents() {}

  /// The package of a component's classes, which no other component's classes share.
  private static String pack(String id) {
    return "fixture.chain." + id.replace('.', '_');
  }

  /// One member of a kind, with its type name, whether the design must give it, and the element
  /// that stands for it when the design does not.
  private record Member(String name, String type, boolean required, Optional<String> standing) {}

  /// One kind: its members, the members it reads the digest of, its solved members, the box of
  /// [#HANGING] that is a span when an element of it is one cell with a span, and the `sets` lines
  /// of the cells a current element of it sets.
  private record Kind(
      String name,
      List<Member> members,
      List<String> reads,
      List<String> solved,
      Optional<String> span,
      List<String> cells) {
    boolean hangs() {
      return span.isPresent();
    }

    boolean setsBlocks() {
      return hangs() || !cells.isEmpty();
    }
  }

  /// The jar of the component.
  static byte[] jar(String id, String kinds, List<String> solvers) throws IOException {
    return jar(id, kinds, solvers, OWNER);
  }

  /// The same fixture with a named owner for its kinds.
  static byte[] jar(String id, String kinds, List<String> solvers, String owner)
      throws IOException {
    var parsed = parse(kinds);
    var asked = kinds.lines().toList();
    String refusal =
        asked.contains(UNPAIRED) ? "\"too narrow for \" + (char) 0xD83D" : "\"refused\"";
    String engineName = pack(id) + ".engine";
    String authoringName = pack(id) + ".authoring";
    Path engine =
        compile(
            Map.of(
                engineName.replace('.', '/') + "/Entry.java",
                engine(
                    engineName,
                    id.equals(owner) ? parsed : List.of(),
                    refusal,
                    asked(asked, SETTINGS, id))));
    boolean projected = asked.contains(PROJECTED);
    boolean designs = asked.contains(DESIGNS) || projected;
    boolean several = several(parsed);
    var surveys = asked(asked, SURVEY, id);
    var tools = asked(asked, TOOL, id);
    var offers = new ArrayList<String>();
    for (var words : surveys) {
      offers.add("registry.survey(Surveying.declaration(\"" + words[0] + "\"));");
    }
    for (var words : tools) {
      offers.add("registry.tool(Idling.declaration(\"" + words[0] + "\", \"" + words[1] + "\"));");
    }
    var sources = new TreeMap<String, String>();
    sources.put(
        authoringName.replace('.', '/') + "/Entry.java",
        authoring(authoringName, parsed, solvers, asked.contains(ANNOUNCE), designs, offers));
    sources.put(
        authoringName.replace('.', '/') + "/Solving.java",
        template("Solving")
            .replace("@PACKAGE@", authoringName)
            .replace(".ae/jobs/serve-1", ".ae-world/jobs/serve-1"));
    if (!surveys.isEmpty()) part(sources, authoringName, "Surveying");
    if (!tools.isEmpty()) part(sources, authoringName, "Idling");
    if (designs) designPart(sources, authoringName, projected);
    if (several) part(sources, authoringName, "Several");
    Path authoring = compile(sources);
    try {
      var entries = classes(engine);
      entries.add(
          new FixtureZip.Entry(
              "META-INF/assembly/authoring.jar",
              new FixtureZip.Bytes(FixtureZip.write(classes(authoring)))));
      String descriptor =
          "{\"id\":\""
              + id
              + "\",\"api\":\""
              + (parsed.stream().anyMatch(Kind::hangs) ? "0.5.24" : "0.5.15")
              + "\",\"requires\":["
              + requirements(asked, id)
              + "],\"exports\":[],\"entry\":\""
              + engineName
              + ".Entry\",\"authoring\":{\"api\":\""
              + authoringApi(asked, several, !surveys.isEmpty())
              + "\",\"entry\":\""
              + authoringName
              + ".Entry\",\"exports\":[]}}";
      entries.add(
          new FixtureZip.Entry(
              "component.json", new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8))));
      for (var words : asked(asked, FAMILIES, id)) {
        entries.add(
            new FixtureZip.Entry(
                "families.json", new FixtureZip.Bytes(words[0].getBytes(StandardCharsets.UTF_8))));
      }
      return FixtureZip.write(entries);
    } finally {
      CaseFiles.delete(engine);
      CaseFiles.delete(authoring);
    }
  }

  /// The declared dependencies of this component, in fixture order.
  private static String requirements(List<String> asked, String id) {
    return asked.stream()
        .filter(line -> line.startsWith(REQUIRES + id + " "))
        .map(line -> "\"" + line.substring(line.lastIndexOf(' ') + 1) + "\"")
        .collect(Collectors.joining(","));
  }

  /// Request the first API level supporting the calls this fixture makes.
  private static String authoringApi(List<String> asked, boolean several, boolean surveys) {
    if (asked.contains(PROJECTED)) return "0.2.13";
    if (asked.contains(KIT_QUERY)) return "0.2.11";
    if (asked.contains(DESIGNS)) return "0.2.10";
    if (several) return "0.2.6";
    return surveys ? "0.2.5" : "0.2.1";
  }

  /// Only a projected fixture can call the newer method on its design edits.
  private static void designPart(Map<String, String> sources, String pack, boolean projected)
      throws IOException {
    var path = pack.replace('.', '/') + "/Designing.java";
    var code = template("Designing").replace("@PACKAGE@", pack);
    sources.put(path, code.replace("@PROPOSE@", projected ? "problem.proposed(edit);" : ""));
  }

  /// Whether some kind has several solved members, which `Several.java.txt` answers for.
  private static boolean several(List<Kind> kinds) {
    return kinds.stream().anyMatch(kind -> kind.solved().size() > 1);
  }

  /// The words after the component's id of each line that asks `what` of it.
  private static List<String[]> asked(List<String> lines, String what, String id) {
    return lines.stream()
        .filter(line -> line.startsWith(what + id + " "))
        .map(line -> line.substring(what.length() + id.length() + 1).split(" ", -1))
        .toList();
  }

  /// Adds a class of the authoring part that a template holds.
  private static void part(Map<String, String> sources, String pack, String name)
      throws IOException {
    sources.put(
        pack.replace('.', '/') + "/" + name + ".java",
        template(name).replace("@PACKAGE@", pack).replace(".ae/jobs", ".ae-world/jobs"));
  }

  private static List<Kind> parse(String text) {
    var kinds = new ArrayList<Kind>();
    String name = null;
    var members = new ArrayList<Member>();
    var reads = new ArrayList<String>();
    var solved = new ArrayList<String>();
    Optional<String> span = Optional.empty();
    var cells = new ArrayList<String>();
    for (String line : text.lines().toList()) {
      String[] words = line.split(" ", -1);
      switch (words[0]) {
        case "kind" -> {
          if (name != null) kinds.add(new Kind(name, members, reads, solved, span, cells));
          name = words[1];
          span = Optional.empty();
          cells = new ArrayList<>();
          members = new ArrayList<>();
          reads = new ArrayList<>();
          solved = new ArrayList<>();
        }
        case "member" -> {
          // A fifth word marks a box as a peer area, or a name as one that the element defines or
          // refers to, none of which the type name alone can say, or gives the element that stands
          // for the member, as `default:NAME`.
          String fifth = words.length > 4 ? words[4] : "";
          String type =
              switch (fifth) {
                case "peer" -> PEER_AREA;
                case "refers" -> REFERS_NAME;
                case "defines" -> DEFINES_NAME;
                default -> words[2];
              };
          Optional<String> standing =
              fifth.startsWith(DEFAULT)
                  ? Optional.of(fifth.substring(DEFAULT.length()))
                  : Optional.empty();
          members.add(new Member(words[1], type, words[3].equals("required"), standing));
        }
        case "read" -> reads.add(words[1]);
        case "solved" -> solved.add(words[1]);
        case "hangs" -> span = Optional.of(words.length > 1 ? words[1] : "cell");
        case "sets" -> cells.add(line);
        case UNPAIRED,
            ANNOUNCE,
            DESIGNS,
            PROJECTED,
            KIT_QUERY,
            "survey",
            "tool",
            "settings",
            "families" -> {}
        default -> {
          if (!line.startsWith(REQUIRES)) throw new IllegalArgumentException(line);
        }
      }
    }
    if (name != null) kinds.add(new Kind(name, members, reads, solved, span, cells));
    return kinds;
  }

  private static String engine(
      String pack, List<Kind> kinds, String refusal, List<String[]> groups) {
    var registrations = new StringBuilder();
    var lowerers = new StringBuilder();
    for (var words : groups) {
      registrations
          .append("    registry.settings(new org.assemblyengine.extension.api.SettingsDeclaration(")
          .append("new Name(\"" + words[0] + "\"), List.of(Member.optional(new Member(")
          .append("new Name(\"" + words[1] + "\"), Member.Type.INTEGER)))));\n");
    }
    if (kinds.stream().anyMatch(Kind::setsBlocks)) {
      registrations
          .append("    registry.role(new org.assemblyengine.extension.api.RoleDeclaration(")
          .append("new Name(\"deck\"), org.assemblyengine.extension.api.SpatialClass.BODY, ")
          .append("org.assemblyengine.extension.api.Scope.UNSCOPED));\n");
    }
    int index = 0;
    for (Kind kind : kinds) {
      var members = new ArrayList<String>();
      for (Member member : kind.members()) members.add(declaration(member));
      for (String solved : kind.solved()) {
        members.add("Member.solvedDataFile(new Name(\"" + solved + "\"))");
      }
      var reads = new ArrayList<String>();
      for (String read : kind.reads()) reads.add("new Read.OfDigest(new Name(\"" + read + "\"))");
      registrations
          .append("    registry.elementKind(new ElementKind(new Name(\"")
          .append(kind.name())
          .append("\"), List.of(")
          .append(String.join(", ", members))
          .append("), List.of(), List.of(")
          .append(String.join(", ", reads))
          .append("), new L")
          .append(index)
          .append("())")
          .append(presentation(kind))
          .append(");\n");
      lowerers.append(lowerer(index, kind, refusal));
      index++;
    }
    return """
    package %s;

    import java.nio.ByteBuffer;
    import java.util.ArrayList;
    import java.util.List;
    import org.assemblyengine.extension.api.Component;
    import org.assemblyengine.extension.api.Element;
    import org.assemblyengine.extension.api.ElementKind;
    import org.assemblyengine.extension.api.Member;
    import org.assemblyengine.extension.api.Name;
    import org.assemblyengine.extension.api.Registry;
    import org.assemblyengine.extension.api.lowering.Form;
    import org.assemblyengine.extension.api.lowering.Lowerer;
    import org.assemblyengine.extension.api.lowering.LoweringRefusal;
    import org.assemblyengine.extension.api.read.Read;

    public final class Entry implements Component {
      @Override
      public void register(Registry registry) {
    %s  }
    %s}
    """
        .formatted(pack, registrations, lowerers);
  }

  /// What registers the default elements of a kind, or nothing when no member declares one, so that
  /// a jar asked for none stays the same bytes.
  private static String presentation(Kind kind) {
    var facts = new ArrayList<String>();
    for (Member member : kind.members()) {
      member
          .standing()
          .ifPresent(element ->
              facts.add(
                  declaration(member)
                      + ".withPresentation(org.assemblyengine.extension.api.MemberPresentation"
                      + ".builder().defaultElement(new Name(\""
                      + element
                      + "\")).build())"));
    }
    return facts.isEmpty()
        ? ""
        : ".withPresentation(new org.assemblyengine.extension.api.MemberPresentation.Kind(List.of("
            + String.join(", ", facts)
            + "), List.of()))";
  }

  private static String declaration(Member member) {
    String name = "new Name(\"" + member.name() + "\")";
    String declared =
        switch (member.type()) {
          case "ELEMENTS" -> "Member.elements(" + name + ")";
          case PEER_AREA -> "Member.peerArea(" + name + ")";
          case REFERS_NAME -> "Member.refersToName(" + name + ", new Name(\"part\"))";
          case DEFINES_NAME -> "Member.definesName(" + name + ", new Name(\"part\"))";
          default -> "new Member(" + name + ", Member.Type." + member.type() + ")";
        };
    return member.required() ? declared : "Member.optional(" + declared + ")";
  }

  /// A lowerer that refuses a negative width, reads the digest of each element its kind reads, and
  /// compares the digests its solved file records with the digests it read.
  private static String lowerer(int index, Kind kind, String refusal) {
    var body = new StringBuilder();
    for (Member member : kind.members()) {
      if (member.name().equals("width")) {
        body.append("      if (element.integer(new Name(\"width\")) < 0) {\n")
            .append("        throw new LoweringRefusal(" + refusal + ");\n      }\n");
      }
    }
    body.append("      ArrayList<ByteBuffer> expected = new ArrayList<>();\n");
    if (!kind.solved().isEmpty()) body.append("      expected.add(element.digest());\n");
    for (String read : new TreeSet<>(kind.reads())) {
      Member member =
          kind.members().stream().filter(m -> m.name().equals(read)).findFirst().orElseThrow();
      String name = "new Name(\"" + read + "\")";
      String reading =
          member.type().equals("ELEMENTS")
              ? "for (int at = 0; at < element.count("
                  + name
                  + "); at++) {\n        expected.add(element.digestOf("
                  + name
                  + ", at));\n      }\n"
              : "expected.add(element.digestOf(" + name + "));\n";
      body.append(
          member.required() || member.standing().isPresent()
              ? "      " + reading
              : "      if (element.has(" + name + ")) {\n        " + reading + "      }\n");
    }
    if (kind.hangs()) {
      body.append(HANGING.replace("@SPAN@", kind.span().orElseThrow()));
    } else if (kind.solved().isEmpty()) {
      body.append("      return List.of();\n");
    } else if (kind.solved().size() > 1) {
      body.append(severalFiles(kind.solved()));
    } else {
      body.append(
          """
                ByteBuffer file;
                try {
                  file = element.dataFile(new Name("%s"));
                } catch (IllegalStateException absent) {
                  throw new LoweringRefusal("missing_solution");
                }
                int used = 0;
                for (ByteBuffer part : expected) {
                  for (int at = 0; at < part.remaining(); at++) {
                    if (used >= file.remaining() || file.get(used) != part.get(at)) {
                      throw new LoweringRefusal("stale_solution");
                    }
                    used++;
                  }
                }
                if (used != file.remaining()) throw new LoweringRefusal("stale_solution");
                return List.of(%s);
          """
              .formatted(kind.solved().getFirst(), solids(kind.cells())));
    }
    return "\n  static final class L"
        + index
        + " implements Lowerer {\n    @Override\n    public List<Form> lower(Element element)"
        + " throws LoweringRefusal {\n"
        + body
        + "    }\n  }\n";
  }

  /// The forms of the cells that `sets <x> <y> <z> <block>` lines name, each with the
  /// `<property>=<value>` that may follow, as arguments of a list.
  private static String solids(List<String> cells) {
    var solids = new ArrayList<String>();
    for (String line : cells) {
      String[] words = line.split(" ", -1);
      String at = words[1] + ", " + words[2] + ", " + words[3];
      String property =
          words.length > 5 ? "\"" + String.join("\", \"", words[5].split("=", -1)) + "\"" : "";
      solids.add(
          SOLID.replace("@AT@", at).replace("@BLOCK@", words[4]).replace("@PROPERTY@", property));
    }
    return String.join(", ", solids);
  }

  /// Holds each file of a kind with several solved members to the digests followed by its member's
  /// name, so that a file under the wrong member is stale too.
  private static String severalFiles(List<String> members) {
    // A component's classes can use few of the platform's, so the names are written out in bytes.
    var names = new StringJoiner(",");
    var bytes = new StringJoiner(",");
    for (String member : members) {
      names.add("\"" + member + "\"");
      var name = new StringJoiner(",", "{", "}");
      for (byte value : member.getBytes(StandardCharsets.UTF_8)) name.add(Byte.toString(value));
      bytes.add(name.toString());
    }
    return """
          String[] members = {%s};
          byte[][] names = {%s};
          for (int one = 0; one < members.length; one++) {
            ByteBuffer file;
            try {
              file = element.dataFile(new Name(members[one]));
            } catch (IllegalStateException absent) {
              throw new LoweringRefusal("missing_solution");
            }
            int used = 0;
            for (ByteBuffer part : expected) {
              for (int at = 0; at < part.remaining(); at++) {
                if (used >= file.remaining() || file.get(used) != part.get(at)) {
                  throw new LoweringRefusal("stale_solution");
                }
                used++;
              }
            }
            for (byte letter : names[one]) {
              if (used >= file.remaining() || file.get(used) != letter) {
                throw new LoweringRefusal("stale_solution");
              }
              used++;
            }
            if (used != file.remaining()) throw new LoweringRefusal("stale_solution");
          }
          return List.of();
    """
        .formatted(names, bytes);
  }

  private static String authoring(
      String pack,
      List<Kind> kinds,
      List<String> solvers,
      boolean announce,
      boolean designs,
      List<String> offers) {
    var elements = new TreeSet<String>();
    var reads = new TreeSet<String>();
    var solved = new ArrayList<String>();
    for (Kind kind : kinds) {
      for (Member member : kind.members()) {
        if (member.type().startsWith("ELEMENT")) elements.add(member.name());
      }
      reads.addAll(kind.reads());
      for (String member : kind.solved()) {
        if (!solved.contains(member)) solved.add(member);
      }
    }
    String solving = designs ? "new Designing(solving)" : "solving";
    if (several(kinds)) {
      solving = "new Several(" + solving + "::solve, " + list(elements) + ", " + list(solved) + ")";
    }
    String solve =
        announce
            ? "(problem, job) -> { announce(\"solving\"); return "
                + solving
                + ".solve(problem, job); }"
            : solving + "::solve";

    var registrations = new StringBuilder();
    for (String line : solvers) {
      String[] words = line.split(" ", -1);
      var names = new ArrayList<String>();
      for (int index = 2; index < words.length; index++) {
        names.add("new Name(\"" + words[index] + "\")");
      }
      registrations
          .append("    registry.solver(new SolverDeclaration(new Name(\"")
          .append(words[1])
          .append("\"), List.of(")
          .append(String.join(", ", names))
          .append("), ")
          .append(solve)
          .append("));\n");
    }
    for (String offer : offers) registrations.append("    ").append(offer).append('\n');
    return """
    package %s;

    import java.util.List;
    import org.assemblyengine.authoring.api.Authoring;
    import org.assemblyengine.authoring.api.AuthoringRegistry;
    import org.assemblyengine.authoring.api.SolverDeclaration;
    import org.assemblyengine.extension.api.Name;

    public final class Entry implements Authoring {
      @Override
      public void register(AuthoringRegistry registry) {
        %s
        Solving solving = new Solving(%s, %s, %s);
    %s  }
    %s}
    """
        .formatted(
            pack,
            announce ? "announce(\"registering\");" : "",
            list(elements),
            list(reads),
            list(solved),
            registrations,
            announce ? ANNOUNCEMENT : "");
  }

  private static String list(Iterable<String> names) {
    var quoted = new ArrayList<String>();
    for (String name : names) quoted.add("\"" + name + "\"");
    return quoted.isEmpty() ? "List.<String>of()" : "List.of(" + String.join(", ", quoted) + ")";
  }

  /// Compiles the source into a new directory, with the options the other generated components use.
  static Path compile(Map<String, String> sources) throws IOException {
    Path classes = Files.createTempDirectory("chain-classes");
    var units = new ArrayList<JavaFileObject>();
    for (var source : new TreeMap<>(sources).entrySet()) {
      units.add(
          new SimpleJavaFileObject(
              URI.create("string:///" + source.getKey()), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
              return source.getValue();
            }
          });
    }
    var task =
        ToolProvider.getSystemJavaCompiler()
            .getTask(
                null,
                null,
                null,
                List.of(
                    "--release",
                    "25",
                    "-g:none",
                    "-proc:none",
                    "-classpath",
                    System.getProperty("java.class.path"),
                    "-d",
                    classes.toString()),
                null,
                units);
    if (!task.call()) throw new IllegalStateException("the fixture component does not compile");
    return classes;
  }

  /// The class files of a directory as entries of a jar, in a fixed order.
  static List<FixtureZip.Entry> classes(Path directory) throws IOException {
    var entries = new ArrayList<FixtureZip.Entry>();
    try (Stream<Path> walk = Files.walk(directory)) {
      for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
        entries.add(
            new FixtureZip.Entry(
                directory.relativize(file).toString().replace('\\', '/'),
                new FixtureZip.Bytes(Files.readAllBytes(file))));
      }
    }
    return entries;
  }

  /// The source of a class of the solver of a component, with a marker for its package.
  private static String template(String name) throws IOException {
    try (var input =
        StaleComponents.class
            .getClassLoader()
            .getResourceAsStream("fixture-chain/" + name + ".java.txt")) {
      if (input == null) throw new IOException("missing the source of the fixture solver");
      return new String(input.readAllBytes(), StandardCharsets.UTF_8);
    }
  }
}
