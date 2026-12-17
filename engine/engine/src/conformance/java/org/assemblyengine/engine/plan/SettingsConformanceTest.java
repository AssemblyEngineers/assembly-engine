package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.TestSites;
import org.assemblyengine.engine.plan.SettingsCases.Component;
import org.assemblyengine.engine.plan.SettingsCases.Group;
import org.assemblyengine.engine.plan.SettingsCases.Usage;
import org.assemblyengine.engine.plan.cells.CellPlanner;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.plan.element.ElementData;
import org.assemblyengine.engine.plan.element.GroupSettings;
import org.assemblyengine.engine.plan.lower.Lowering;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.engine.registry.TestGuards;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every design case of the settings fixtures through the real engine: the binding of the
/// settings blocks against the groups the components declare, and for a design that binds, the
/// lowerers, rules and report contributors of the case's kinds, which make the reads of its
/// `reads.txt` through the proxy a loaded component is given, then the cell planner, whose findings
/// are compared with the case.
///
/// The components are registered as a loaded component's are, without a jar. The lowerer of a kind
/// sets one cell for each element unless the kind is `empty`, so a rule and a report contributor
/// are called for it. Each case runs twice: once with every exception of a read caught by the
/// component and once with the component letting the exception of the first read of a required
/// setting leave its lowerer, rule or report contributor, so the engine ends that call and not the
/// plan in both. The registration cases, those with no design, are run by the registry's test of
/// the same fixtures, and the editor and canonical form by the language's.
class SettingsConformanceTest {
  private static final String OVERWORLD = "minecraft:overworld";
  private static final String LIBRARY = ".ae/libraries/lib";
  private static final String STONE = "minecraft:stone";
  private static final Set<Code> PLAN_CODES =
      Set.of(Code.SETTING, Code.LOWERING, Code.PLAN_UNCHANGED);
  private static final Pattern LINE = Pattern.compile("(\\S+) (lowerer|rule|report) (.+) \\| (.+)");
  private static final Pattern CALL = Pattern.compile("setting\\((\\w+)\\)(?:\\.(\\w+)\\(\\))?");

  @TestFactory
  Stream<DynamicTest> everyDesignCase() throws IOException {
    List<Path> cases = designCases();
    assertFalse(cases.isEmpty(), "the settings fixtures hold no design case");

    return cases.stream()
        .flatMap(directory ->
            Stream.of(
                dynamicTest(name(directory) + " catching", () -> run(directory, false)),
                dynamicTest(name(directory) + " propagating", () -> run(directory, true))));
  }

  private static List<Path> designCases() throws IOException {
    return SettingsCases.all().stream()
        .filter(directory -> Files.exists(directory.resolve("design.ae")))
        .toList();
  }

  private static String name(Path directory) {
    return directory.getFileName().toString();
  }

  /// One read a case makes.
  ///
  /// @param element the element's name
  /// @param context `lowerer`, `rule` or `report`
  /// @param call the call as written
  /// @param answer what the call gives
  private record Read(String element, String context, String call, String answer) {
    String key() {
      return element + " " + context + " " + call;
    }
  }

  private static List<Read> reads(Path directory) throws IOException {
    var reads = new ArrayList<Read>();
    for (String line : SettingsCases.lines(directory, "reads.txt")) {
      Matcher matcher = LINE.matcher(line);
      assertEquals(true, matcher.matches(), line);
      reads.add(new Read(matcher.group(1), matcher.group(2), matcher.group(3), matcher.group(4)));
    }
    return reads;
  }

  private static void run(Path directory, boolean propagate) throws IOException {
    List<Component> components = SettingsCases.components(directory);
    List<Read> reads = reads(directory);
    var answers = new LinkedHashMap<String, String>();
    var columns = new TreeMap<String, Integer>(CodePointOrder.INSTANCE);
    var owners = new TreeMap<String, Component>(CodePointOrder.INSTANCE);

    var registrations = new ArrayList<Registration>();
    var settings = new TreeMap<String, org.assemblyengine.extension.api.SettingsDeclaration>();
    var scripted = new Scripted(reads, owners, answers, propagate);
    for (Component component : components) {
      if (!component.groups().isEmpty()) {
        settings.put(component.id(), component.groups().getFirst().declaration());
      }
      for (SettingsCases.Kind kind : component.kinds()) {
        registrations.add(scripted.registration(component, kind, columns));
      }
    }

    boolean library = Files.exists(directory.resolve("library.ae"));
    var libraries = new TreeMap<String, List<String>>();
    if (library) {
      libraries.put(
          LIBRARY,
          components.stream()
              .filter(component -> component.usage() != Usage.LOCKED)
              .map(Component::id)
              .toList());
    }
    var loaded =
        new Loaded(
            registrations,
            components.stream().map(Component::id).toList(),
            List.of(),
            Conditions.NONE,
            List.of(),
            List.of(),
            Map.of(),
            settings,
            libraries,
            Optional.empty(),
            Map.of());

    Map<String, byte[]> files = files(directory, components, library);
    Outcome<Site> compiled = TestSites.compile(files, loaded.kinds());
    List<String> expected = SettingsCases.lines(directory, "findings.txt");
    if (compiled instanceof Outcome.Refused<Site> refused) {
      assertEquals(
          expected, refused.findings().stream().map(SettingsConformanceTest::entry).toList());
      assertEquals(true, reads.isEmpty(), "a design with findings makes no read");
      return;
    }

    Site site = ((Outcome.Done<Site>) compiled).value();
    int next = 0;
    for (Site.Extension extension : site.extensions()) {
      columns.put(extension.name(), next++);
      owners.put(
          extension.name(),
          components.stream()
              .filter(component -> component.id().equals(extension.component()))
              .findFirst()
              .orElseThrow());
    }

    List<Finding> findings = plan(site, loaded, registrations, components, scripted);
    assertEquals(
        expected, findings.stream().map(SettingsConformanceTest::entry).toList(), "findings");
    for (Read read : reads) {
      assertNotNull(answers.get(read.key()), "the read was made: " + read.key());
      assertEquals(read.answer(), answers.get(read.key()), read.key());
    }
  }

  /// The files of the site: its block, the design files and the library's file.
  private static Map<String, byte[]> files(
      Path directory, List<Component> components, boolean library) throws IOException {
    String uses =
        String.join(
            ", ",
            components.stream()
                .filter(component -> component.usage() == Usage.SITE)
                .map(component -> "\"" + component.id() + "\"")
                .toList());
    String site =
        "site test { language = 1 dimension = \""
            + OVERWORLD
            + "\" bounds = { min = [0, 0, 0] max = [15, 255, 15] } uses = ["
            + uses
            + "] }\n";
    var files = new TreeMap<String, byte[]>();
    files.put("site.ae", site.getBytes(StandardCharsets.UTF_8));
    files.put(
        "design.ae", SettingsCases.text(directory, "design.ae").getBytes(StandardCharsets.UTF_8));
    if (Files.exists(directory.resolve("more.ae"))) {
      files.put(
          "more.ae", SettingsCases.text(directory, "more.ae").getBytes(StandardCharsets.UTF_8));
    }
    if (library) {
      files.put(
          LIBRARY + "/library.ae",
          SettingsCases.text(directory, "library.ae").getBytes(StandardCharsets.UTF_8));
    }
    return files;
  }

  /// Lowers the site's elements and plans their cells with the rules and report contributors of the
  /// case, as the planner's final pass does, and gives the findings that the contract speaks of:
  /// the refusals of an element and the warning of one that sets no cell. What the cells do to the
  /// world, such as a block that floats, is no matter of the settings contract.
  private static List<Finding> plan(
      Site site,
      Loaded loaded,
      List<Registration> registrations,
      List<Component> components,
      Scripted scripted) {
    var settings = new GroupSettings(loaded.settings(), site.settings());
    Registry registry = registry();
    StoredSnapshot snapshot = snapshot();
    List<Lowered> lowered =
        Lowering.lower(
            registrations,
            new Lowering.Inputs(site, snapshot, registry, Map.of(), Map.of(), Map.of(), settings));

    var families =
        new FamilyDeclarations(
            Map.of(), Map.of(), Map.of(), Map.of(), Set.of(), Map.of(), Map.of());
    CellPlanner.Planned planned =
        CellPlanner.plan(
            new CellPlanner.SiteInput(site, lowered),
            new CellPlanner.Stored(snapshot, registry),
            families,
            new CellPlanner.Declared(
                Conditions.NONE,
                new Rules(scripted.rules(components), ElementData.raw(Map.of()), settings),
                new Reports(scripted.reports(components), ElementData.raw(Map.of()), settings)));
    return planned.findings().stream()
        .filter(finding -> PLAN_CODES.contains(finding.code()))
        .toList();
  }

  private static Registry registry() {
    var blocks = new TreeMap<String, Registry.Family>();
    var states = new Registry.States(Map.of(), new TreeMap<>());
    blocks.put(STONE, RegistryFixtures.family(states, RegistryFixtures.plain()));
    blocks.put("minecraft:air", RegistryFixtures.family(states, RegistryFixtures.plain()));
    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  /// A snapshot of one chunk of air, 256 cells tall, whose cells the elements of a case set.
  private static StoredSnapshot snapshot() {
    var air = new Content.Plain("minecraft:air", Map.of());
    return new StoredSnapshot(
        OVERWORLD,
        0,
        0,
        256,
        new Snapshot.Area(0, 0, 1, 1),
        List.of(
            new SnapshotChunk.Ok(
                new ChunkPos(0, 0), List.of(air), List.of(new SnapshotChunk.Run(0, 65536)))));
  }

  /// A finding as `findings.txt` writes it: code, cause, path, line and column, and for `AE2003`
  /// and `AE3510` the part it names. A library's file is written by its own name.
  private static String entry(Finding finding) {
    var place = (Place.Position) finding.place();
    String path = place.path().substring(place.path().lastIndexOf('/') + 1);
    String named =
        finding instanceof Finding.Named found
                && (finding.code() == Code.MEMBER || finding.code() == Code.SETTING)
            ? " " + found.name()
            : "";
    return finding.code().text()
        + " "
        + finding.cause().text()
        + " "
        + path
        + " "
        + place.line()
        + ":"
        + place.column()
        + named;
  }

  /// The components of a case as a loaded component's are: lowerers, rules and report contributors
  /// that make the reads of the case, each behind the proxy that guards a component.
  private static final class Scripted {
    private final List<Read> reads;
    private final Map<String, Component> owners;
    private final Map<String, String> answers;
    private final boolean propagate;

    Scripted(
        List<Read> reads,
        Map<String, Component> owners,
        Map<String, String> answers,
        boolean propagate) {
      this.reads = reads;
      this.owners = owners;
      this.answers = answers;
      this.propagate = propagate;
    }

    Registration registration(
        Component component, SettingsCases.Kind kind, Map<String, Integer> columns) {
      var roles = new TreeMap<String, Role>(CodePointOrder.INSTANCE);
      var role =
          new Role(new RoleName(component.segment() + ":body"), SpatialClass.BODY, Scope.UNSCOPED);
      roles.put(role.name().text(), role);

      return new Registration(
          kind.name(),
          component.id(),
          List.<Member>of(),
          List.<Member>of(),
          List.of(),
          new Lowers.Forms(
              TestGuards.lowerer(element -> {
                play(element, "lowerer");
                if (kind.empty()) {
                  return List.of();
                }

                int column = columns.get(element.name().text());
                var at = new Position((column % 8) * 2L, 0, (column / 8) * 2L);
                var part = Part.of(role, "tag", new BlockState(STONE, Map.of()));
                return List.of(new Form.Solid(new Box(at, at), part));
              })),
          roles);
    }

    List<Rules.Registered> rules(List<Component> all) {
      var rules = new ArrayList<Rules.Registered>();
      for (Component component : all) {
        for (SettingsCases.Kind kind : component.kinds()) {
          rules.add(
              new Rules.Registered(
                  component.id(),
                  kind.name(),
                  "check",
                  1,
                  TestGuards.rule((element, view) -> {
                    play(element, "rule");
                    return List.of();
                  }),
                  List.of(),
                  List.of(),
                  List.of()));
        }
      }
      return rules;
    }

    List<Reports.Registered> reports(List<Component> all) {
      var reports = new ArrayList<Reports.Registered>();
      for (Component component : all) {
        for (SettingsCases.Kind kind : component.kinds()) {
          reports.add(
              new Reports.Registered(
                  component.id(),
                  kind.name(),
                  "report",
                  TestGuards.contributor((element, planned) -> {
                    play(element, "report");
                    return Report.Bool.TRUE;
                  }),
                  List.of(),
                  List.of(),
                  List.of()));
        }
      }
      return reports;
    }

    /// Makes the reads of the element in the context, keeping each answer, and in the propagating
    /// style lets the exception of the first read of a required setting leave the call.
    private void play(Element element, String context) {
      String name = element.name().text();
      RuntimeException refusal = null;
      for (Read read : reads) {
        if (!read.element().equals(name) || !read.context().equals(context)) {
          continue;
        }

        try {
          answers.put(read.key(), ask(element, read.call()));
        } catch (RuntimeException thrown) {
          answers.put(read.key(), thrown.getClass().getSimpleName());
          if (refusal == null && thrown instanceof IllegalStateException && required(name, read)) {
            refusal = thrown;
          }
        }
      }

      if (propagate && refusal != null) {
        throw refusal;
      }
    }

    /// Whether the read is of a setting the element's component declares as required.
    private boolean required(String element, Read read) {
      Matcher call = CALL.matcher(read.call());
      if (!call.matches()) {
        return false;
      }

      Component owner = owners.get(element);
      return owner.groups().stream().findFirst().map(Group::settings).orElse(List.of()).stream()
          .anyMatch(setting -> setting.name().equals(call.group(1)) && !setting.optional());
    }

    private static String ask(Element element, String call) {
      Matcher parts = Pattern.compile("setting\\((\\w+)\\)(?:\\.(\\w+)\\(\\))?").matcher(call);
      assertEquals(true, parts.matches(), call);
      Setting setting =
          element.setting(parts.group(1).equals("null") ? null : new Name(parts.group(1)));
      if (parts.group(2) == null) {
        return "ok";
      }

      return switch (parts.group(2)) {
        case "has" -> String.valueOf(setting.has());
        case "integer" -> String.valueOf(setting.integer());
        case "resourceId" -> setting.resourceId();
        case "choice" -> String.valueOf(setting.choice());
        case "number" -> {
          Rational number = setting.number();
          yield number.numerator() + "/" + number.denominator();
        }
        case "box" -> String.valueOf(setting.box());
        case "positions" -> String.valueOf(setting.positions());
        case "count" -> String.valueOf(setting.count());
        case "hashCode" -> String.valueOf(setting.hashCode());
        case "toString" -> setting.toString();
        default -> throw new AssertionError(call);
      };
    }
  }
}
