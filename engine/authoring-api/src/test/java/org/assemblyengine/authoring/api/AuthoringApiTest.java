package org.assemblyengine.authoring.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Proxy;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Socket;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.junit.jupiter.api.Test;

/// Holds the authoring API to its type table: the same public types, each of the kind the table
/// gives, with exactly the members it lists, so a change to either is a change to both.
class AuthoringApiTest {
  private static final Path API_TYPES = Path.of("src", "test", "resources", "authoring-types.txt");
  private static final Path SOURCES =
      Path.of("src", "main", "java", "org", "assemblyengine", "authoring", "api");
  private static final Path MODULE = Path.of("src", "main", "java", "module-info.java");
  private static final String PACKAGE = "org.assemblyengine.authoring.api.";
  private static final Pattern SPAN = Pattern.compile("`([^`]+)`");
  private static final Pattern ROW =
      Pattern.compile("^\\| `([A-Za-z]+)` \\| ([a-z ]+) \\| (.+) \\|$", Pattern.MULTILINE);

  /// One row of the table: a type's kind and its members as written.
  private record Row(String kind, String members) {}

  private static Map<String, Row> table() throws IOException {
    String text = Files.readString(API_TYPES, StandardCharsets.UTF_8);
    var rows = rows(section(text, "### Types"));
    rows.putAll(rows(section(text, "### Tool gestures")));
    addSolverInputs(rows, section(text, "### Solver inputs"));
    addSolverLowering(rows, section(text, "### Solver lowering"));
    addPrivateStore(rows, section(text, "### Solver private store"));
    addPeerAreas(rows, section(text, "### Peer areas"));
    addBuilders(rows, section(text, "### Builders"));
    addPeers(rows, section(text, "### Peers"));
    var proposed = section(text, "### Proposed members");
    addPeers(rows, proposed);
    rows.put("ProposedView", rows(proposed).get("ProposedView"));
    rows.putAll(rows(section(text, "### Design questions")));
    rows.putAll(rows(section(text, "### Stop subjects")));
    var published = rows(section(text, "### Published values"));
    var problem = rows.get("Problem");
    String reads = published.remove("Problem").members() + ", " + problem.members();
    rows.put("Problem", new Row(problem.kind(), reads));
    rows.putAll(published);
    return rows;
  }

  private static void addPeers(Map<String, Row> base, String contract) {
    var problem = base.get("Problem");
    String reads = problem.members() + ", " + rows(contract).get("Problem").members();
    base.put("Problem", new Row(problem.kind(), reads));
  }

  private static void addBuilders(Map<String, Row> base, String contract) {
    var additions = rows(contract);
    var problem = base.get("Problem");
    String reads = problem.members() + ", " + additions.get("Problem").members();
    base.put("Problem", new Row(problem.kind(), reads));
    base.put("Builder", additions.get("Builder"));
    base.put("OwnBlocks", additions.get("OwnBlocks"));
    base.put("OwnBlocksComplete", additions.get("OwnBlocksComplete"));
    base.put("OwnBlocksUnavailable", additions.get("OwnBlocksUnavailable"));
    base.put("OwnBlocksReason", additions.get("OwnBlocksReason"));
  }

  private static void addPeerAreas(Map<String, Row> base, String contract) {
    var additions = rows(contract);
    var problem = base.get("Problem");
    String existing = "`List<ElementArea> otherAreas()`";
    String reads = existing + ", " + additions.get("Problem").members();
    base.put("Problem", new Row(problem.kind(), problem.members().replace(existing, reads)));
    base.put("ElementAreaPath", additions.get("ElementAreaPath"));
  }

  private static String section(String text, String heading) {
    int start = text.indexOf(heading);
    Matcher nextHeading = Pattern.compile("(?m)^#{2,3} ").matcher(text);
    int end = start >= 0 && nextHeading.find(start + 1) ? nextHeading.start() : text.length();
    assertTrue(start >= 0 && end > start, "the contract has " + heading);
    return text.substring(start, end);
  }

  private static Map<String, Row> rows(String section) {
    var rows = new TreeMap<String, Row>();
    Matcher row = ROW.matcher(section);
    while (row.find()) {
      rows.put(row.group(1), new Row(row.group(2), row.group(3)));
    }
    return rows;
  }

  /// Folds the additions into the base table and checks the snapshot view's parent.
  private static void addSolverInputs(Map<String, Row> base, String section) {
    var inputs = rows(section);
    var problem = base.get("Problem");
    String members =
        problem.members().replace("`WorldView world()`", inputs.get("Problem").members());
    base.put("Problem", new Row(problem.kind(), members));
    base.put("ElementArea", inputs.get("ElementArea"));

    var snapshot = inputs.get("SnapshotWorld");
    var declaration = Pattern.compile("extends `([^`]+)`; (.+)").matcher(snapshot.members());
    assertTrue(declaration.matches(), "the snapshot world specifies its parent and added reads");
    assertEquals(
        List.of(declaration.group(1)),
        Arrays.stream(SnapshotWorld.class.getInterfaces()).map(Class::getName).toList());
    var biome = Pattern.compile("(?m)^biome (`[^`]+`)$").matcher(section);
    assertTrue(biome.find(), "the contract specifies the biome read");

    String reads = "`String block(int x, int y, int z)`, " + declaration.group(2);
    base.put("SnapshotWorld", new Row(snapshot.kind(), reads + ", " + biome.group(1)));
  }

  private static void addSolverLowering(Map<String, Row> base, String section) {
    var lowering = rows(section);
    var problem = base.get("Problem");
    String next = "`List<ElementArea> otherAreas()`";
    String reads = lowering.remove("Problem").members() + ", " + next;
    base.put("Problem", new Row(problem.kind(), problem.members().replace(next, reads)));
    base.putAll(lowering);
  }

  private static void addPrivateStore(Map<String, Row> base, String section) {
    var store = rows(section);
    base.put("StoreName", store.get("StoreName"));
    base.put("StoreFile", store.get("StoreFile"));
    var original = base.get("Problem");
    base.put(
        "Problem",
        new Row(original.kind(), original.members() + ", " + store.get("Problem").members()));
  }

  @Test
  void thePublicTypesAreTheTables() throws IOException {
    var types = new TreeSet<String>();
    try (Stream<Path> files = Files.list(SOURCES)) {
      for (Path file : files.toList()) {
        String name = file.getFileName().toString().replace(".java", "");
        if (Modifier.isPublic(type(name).getModifiers())) {
          types.add(name);
        }
      }
    }

    assertEquals(table().keySet(), types);
  }

  @Test
  void eachTypeIsOfItsKindWithItsMembers() throws IOException {
    for (var entry : table().entrySet()) {
      Class<?> type = type(entry.getKey());
      Row row = entry.getValue();
      assertEquals(row.kind(), kind(type), "the kind of " + entry.getKey());
      var expected = spans(row.members());
      if (type == Stop.class
          || type == StopSubject.class
          || type == ToolView.class
          || type == Pick.class) {
        String prefix = type.getSimpleName() + "(";
        assertEquals(
            expected.stream().filter(value -> value.startsWith(prefix)).sorted().toList(),
            overloads(type),
            "the overloads of " + entry.getKey());
        expected = expected.stream().filter(value -> !value.startsWith(prefix)).toList();
      }
      // Only a record whose row lists factories is checked for them, as the others' helpers are
      // no part of the surface.
      boolean factories = expected.stream().anyMatch(value -> value.startsWith("static "));
      var actual =
          members(type).stream()
              .filter(value -> factories || !value.startsWith("static "))
              .toList();
      assertEquals(expected, actual, "the members of " + entry.getKey());
    }
  }

  @Test
  void aPeerOnlyViewHasNoSiteSettings() {
    var view = new ToolView(Optional.empty());
    assertTrue(view.setting(new Name("style"), new Name("rise")).isEmpty());
    assertThrows(NullPointerException.class, () -> new ToolView(null));
    assertThrows(NullPointerException.class, () -> new ToolView(Optional.empty(), null));
  }

  @Test
  void worldKeepsItsEarlierJvmDescriptor() {
    assertTrue(
        Arrays.stream(Problem.class.getDeclaredMethods())
            .anyMatch(method ->
                method.getName().equals("world")
                    && method.getParameterCount() == 0
                    && method.getReturnType() == WorldView.class));
  }

  @Test
  void legacyProblemsRefuseDefaultStateLookupsAndCheckNullFirst() {
    var legacy =
        (Problem)
            Proxy.newProxyInstance(
                Problem.class.getClassLoader(),
                new Class<?>[] {Problem.class},
                (proxy, method, arguments) -> {
                  assertTrue(method.isDefault());
                  return InvocationHandler.invokeDefault(proxy, method, arguments);
                });
    assertThrows(
        UnsupportedOperationException.class, () -> legacy.defaultBlockState("minecraft:birch_log"));
    assertThrows(NullPointerException.class, () -> legacy.defaultBlockState(null));
    assertThrows(NullPointerException.class, () -> legacy.kitReference(null));
    assertThrows(
        UnsupportedOperationException.class,
        () -> legacy.kitReference(Member.kitFile(new Name("kit"))));
    assertThrows(UnsupportedOperationException.class, () -> legacy.lower(List.of()));
    assertThrows(NullPointerException.class, () -> legacy.lower(null));
    assertThrows(NullPointerException.class, () -> legacy.lower(Arrays.asList((Form) null)));
    assertThrows(NullPointerException.class, () -> legacy.incoming(null));
    assertThrows(NullPointerException.class, () -> legacy.firstUnused(null));
    assertThrows(
        UnsupportedOperationException.class, () -> legacy.firstUnused(List.of(new Name("a"))));
  }

  @Test
  void aLoweringKeepsItsOrderAndCopiesWhatItIsGiven() {
    var cell = new LoweredCell(new BlockState("minecraft:air", Map.of()), Optional.empty());
    var cells = new LinkedHashMap<Position, LoweredCell>();
    cells.put(new Position(5, 0, 0), cell);
    cells.put(new Position(0, 0, 1), cell);
    cells.put(new Position(-1, 1, 0), cell);
    var given = List.copyOf(cells.keySet());
    var point = new SlotPoint(new Position(0, 0, 0), Side.NORTH);
    var slot = new LoweredSlot(false, List.of(point));
    var lowered = new Lowered(cells, Map.of(new Name("rail"), slot));
    cells.clear();

    assertEquals(given, List.copyOf(lowered.cells().keySet()));
    assertThrows(UnsupportedOperationException.class, () -> lowered.cells().clear());
    assertThrows(UnsupportedOperationException.class, () -> lowered.slots().clear());
    assertThrows(IllegalArgumentException.class, () -> new LoweredSlot(true, List.of(point)));
    assertThrows(IllegalArgumentException.class, () -> new LoweringRefused(List.of()));
  }

  @Test
  void legacyProblemsKeepTheRemovalOperationAndRefuseReplacements() {
    var cell = new Position(0, 1, 0);
    var positions = List.of(cell, cell);
    var legacy =
        (Problem)
            Proxy.newProxyInstance(
                Problem.class.getClassLoader(),
                new Class<?>[] {Problem.class},
                (proxy, method, arguments) -> {
                  if (method.isDefault())
                    return InvocationHandler.invokeDefault(proxy, method, arguments);
                  assertEquals("stranded", method.getName());
                  assertEquals(1, method.getParameterCount());
                  assertEquals(positions, arguments[0]);
                  return new ArrayList<>(List.of(cell));
                });
    assertEquals(List.of(cell), legacy.stranded(positions));
    var result = legacy.stranded(positions, Map.of());
    assertEquals(List.of(cell), result);
    assertThrows(UnsupportedOperationException.class, result::clear);
    var replacement = new BlockState("minecraft:stone", Map.of());
    assertThrows(
        UnsupportedOperationException.class,
        () -> legacy.stranded(positions, Map.of(cell, replacement)));
    assertThrows(NullPointerException.class, () -> legacy.stranded(positions, null));
    Position[] incomplete = new Position[2];
    incomplete[0] = cell;
    assertThrows(
        NullPointerException.class,
        () -> legacy.stranded(Arrays.asList(incomplete), Map.of(cell, replacement)));
    var malformed = new HashMap<Position, BlockState>();
    malformed.put(cell, null);
    assertThrows(NullPointerException.class, () -> legacy.stranded(positions, malformed));
  }

  @Test
  void legacyProblemsRefuseBuilderQueriesAndCheckThePositionsFirst() {
    var legacy =
        (Problem)
            Proxy.newProxyInstance(
                Problem.class.getClassLoader(),
                new Class<?>[] {Problem.class},
                (proxy, method, arguments) -> {
                  assertTrue(method.isDefault());
                  return InvocationHandler.invokeDefault(proxy, method, arguments);
                });

    assertThrows(UnsupportedOperationException.class, () -> legacy.builders(List.of()));
    assertThrows(NullPointerException.class, () -> legacy.builders(null));
    assertThrows(NullPointerException.class, () -> legacy.builders(Arrays.asList((Position) null)));
    assertThrows(UnsupportedOperationException.class, () -> legacy.ownBlocks(List.of()));
    assertThrows(UnsupportedOperationException.class, legacy::ownBlocks);
    assertThrows(NullPointerException.class, () -> legacy.ownBlocks(null));
    assertThrows(
        NullPointerException.class, () -> legacy.ownBlocks(Arrays.asList((Position) null)));
    assertThrows(UnsupportedOperationException.class, () -> legacy.firstBlocks(List.of()));
    assertThrows(NullPointerException.class, () -> legacy.firstBlocks(null));
    assertThrows(
        NullPointerException.class, () -> legacy.firstBlocks(Arrays.asList((Position) null)));
    assertThrows(UnsupportedOperationException.class, () -> legacy.originalBlocks(List.of()));
    assertThrows(NullPointerException.class, () -> legacy.originalBlocks(null));
    assertThrows(
        NullPointerException.class, () -> legacy.originalBlocks(Arrays.asList((Position) null)));
  }

  @Test
  void legacyProblemsRefusePeerQueriesAndCheckTheKindFirst() {
    var legacy =
        (Problem)
            Proxy.newProxyInstance(
                Problem.class.getClassLoader(),
                new Class<?>[] {Problem.class},
                (proxy, method, arguments) -> {
                  assertTrue(method.isDefault());
                  return InvocationHandler.invokeDefault(proxy, method, arguments);
                });

    assertThrows(UnsupportedOperationException.class, () -> legacy.peers(new Name("lamps")));
    assertThrows(NullPointerException.class, () -> legacy.peers(null));
    var kind = new Name("lamps");
    assertThrows(UnsupportedOperationException.class, () -> legacy.peersNear(kind, List.of()));
    assertThrows(UnsupportedOperationException.class, () -> legacy.peerNames(kind));
    assertThrows(UnsupportedOperationException.class, () -> legacy.peer(kind, kind));
    assertThrows(NullPointerException.class, () -> legacy.peersNear(null, List.of()));
    assertThrows(NullPointerException.class, () -> legacy.peersNear(kind, null));
    assertThrows(NullPointerException.class, () -> legacy.peersNear(null, kind));
    assertThrows(
        NullPointerException.class, () -> legacy.peersNear(kind, Arrays.asList((Box) null)));
    assertThrows(NullPointerException.class, () -> legacy.peerNames(null));
    assertThrows(NullPointerException.class, () -> legacy.peer(null, kind));
    assertThrows(NullPointerException.class, () -> legacy.peer(kind, null));
    assertThrows(UnsupportedOperationException.class, () -> legacy.namedBy(new Name("fits")));
    assertThrows(NullPointerException.class, () -> legacy.namedBy(null));
    assertThrows(NullPointerException.class, () -> legacy.proposed(null));
    var edit = new DesignEdit.Members(List.of(new Edit(kind, "1")));
    assertThrows(UnsupportedOperationException.class, () -> legacy.proposed(edit));
  }

  @Test
  void legacyProblemsCannotInferSiteProtectionsFromTargetProtections() {
    var problem =
        (Problem)
            Proxy.newProxyInstance(
                Problem.class.getClassLoader(),
                new Class<?>[] {Problem.class},
                InvocationHandler::invokeDefault);
    assertThrows(UnsupportedOperationException.class, problem::protectionsForNewElement);
  }

  @Test
  void legacyViewsCheckNullsBeforeRefusingEndQueries() {
    var member = new Name("line");
    var element =
        (Element)
            Proxy.newProxyInstance(
                Element.class.getClassLoader(), new Class<?>[] {Element.class}, (_, _, _) -> null);
    var problem =
        (Problem)
            Proxy.newProxyInstance(
                Problem.class.getClassLoader(),
                new Class<?>[] {Problem.class},
                InvocationHandler::invokeDefault);
    var view =
        (ProposedView)
            Proxy.newProxyInstance(
                ProposedView.class.getClassLoader(),
                new Class<?>[] {ProposedView.class},
                InvocationHandler::invokeDefault);
    assertThrows(UnsupportedOperationException.class, () -> problem.peersAtEnds(member));
    assertThrows(UnsupportedOperationException.class, () -> problem.peersAtEnds(element, member));
    assertThrows(NullPointerException.class, () -> problem.peersAtEnds(null));
    assertThrows(NullPointerException.class, () -> problem.peersAtEnds(null, member));
    assertThrows(NullPointerException.class, () -> problem.peersAtEnds(element, null));
    assertThrows(UnsupportedOperationException.class, () -> view.peersAtEnds(member));
    assertThrows(UnsupportedOperationException.class, () -> view.peersAtEnds(element, member));
    assertThrows(NullPointerException.class, () -> view.peersAtEnds(null));
    assertThrows(NullPointerException.class, () -> view.peersAtEnds(null, member));
    assertThrows(NullPointerException.class, () -> view.peersAtEnds(element, null));
  }

  /// A component built against 0.2.9 calls the constructors without further names, which have to
  /// stay and mean what they did.
  @Test
  void aGuardWithoutFurtherNamesKeepsItsConstructors() throws ReflectiveOperationException {
    var name = new Name("keep");
    var box = new Box(new Position(0, 0, 0), new Position(1, 1, 1));
    var file = Optional.of("guards.ae");
    Class<DesignEdit.GuardBox> guard = DesignEdit.GuardBox.class;

    assertEquals(
        new DesignEdit.GuardBox(name, box, file, List.of()),
        guard.getConstructor(Name.class, Box.class, Optional.class).newInstance(name, box, file));
    assertEquals(
        new DesignEdit.GuardBox(name, box, Optional.empty(), List.of()),
        guard.getConstructor(Name.class, Box.class).newInstance(name, box));
  }

  @Test
  void aGuardHoldsItsFurtherNamesOnceEach() {
    var name = new Name("keep");
    var box = new Box(new Position(0, 0, 0), new Position(1, 1, 1));
    var lamp = new Name("lamp");
    var names = new ArrayList<>(List.of(lamp, new Name("bank")));
    var guard = new DesignEdit.GuardBox(name, box, Optional.empty(), names);
    names.clear();

    assertEquals(List.of(lamp, new Name("bank")), guard.allows());
    assertThrows(
        IllegalArgumentException.class,
        () -> new DesignEdit.GuardBox(name, box, Optional.empty(), List.of(lamp, lamp)));
    assertThrows(
        NullPointerException.class,
        () -> new DesignEdit.GuardBox(name, box, Optional.empty(), null));
  }

  @Test
  void aBuilderNamesItsElement() {
    assertTrue(new Builder(new Name("lamps"), true).followsTarget());
    assertThrows(NullPointerException.class, () -> new Builder(null, false));
  }

  @Test
  void solutionWithoutCompanionsHasNoStoreFilesOrDesignEdits() {
    var solution = new Solution(new Name("answer"), ByteBuffer.allocate(0), "", List.of());
    assertEquals(List.of(), solution.storeFiles());
    assertEquals(List.of(), solution.edits());
    assertEquals(List.of(), solution.others());
    assertEquals(
        List.of("member", "data", "summary", "stops", "storeFiles", "edits", "others"),
        Arrays.stream(Solution.class.getRecordComponents())
            .map(component -> component.getName())
            .toList());
  }

  @Test
  void aSolutionRefusesTwoDesignEditsOfOneName() {
    var name = new Name("bore");
    var origin = new Position(0, 0, 0);
    var guard = new DesignEdit.GuardBox(name, new Box(origin, origin));
    var removal = new DesignEdit.RemoveGuard(name);
    var added = new DesignEdit.NewElement("fixture.extension", new Name("road"), name, List.of());
    var members = new DesignEdit.Members(List.of());

    assertEquals(List.of(members, guard), solutionWith(members, guard).edits());
    for (var pair :
        List.of(
            List.of(guard, removal),
            List.of(added, removal),
            List.of(guard, added),
            List.of(members, members))) {
      assertThrows(
          IllegalArgumentException.class, () -> solutionWith(pair.toArray(DesignEdit[]::new)));
    }
  }

  @Test
  void aSolutionHoldsAtMost1024DesignEdits() {
    var edits = new ArrayList<DesignEdit>();
    for (int index = 0; index < 1024; index++) {
      edits.add(new DesignEdit.RemoveGuard(new Name("guard_" + index)));
    }
    assertEquals(1024, solutionWith(edits.toArray(DesignEdit[]::new)).edits().size());
    edits.add(new DesignEdit.RemoveGuard(new Name("one_more")));
    var tooMany = edits.toArray(DesignEdit[]::new);
    assertThrows(IllegalArgumentException.class, () -> solutionWith(tooMany));
  }

  @Test
  void legacyProblemsRefuseDigestsOfEditsAndCheckTheListFirst() {
    var legacy =
        (Problem)
            Proxy.newProxyInstance(
                Problem.class.getClassLoader(),
                new Class<?>[] {Problem.class},
                (proxy, method, arguments) -> {
                  assertTrue(method.isDefault());
                  return InvocationHandler.invokeDefault(proxy, method, arguments);
                });
    var edit = new Edit(new Name("width"), "5");

    assertThrows(UnsupportedOperationException.class, () -> legacy.digestWith(List.of()));
    assertThrows(NullPointerException.class, () -> legacy.digestWith(null));
    assertThrows(IllegalArgumentException.class, () -> legacy.digestWith(List.of(edit, edit)));
  }

  @Test
  void registriesFromBeforeSurveysRefuseThem() {
    var legacy =
        (AuthoringRegistry)
            Proxy.newProxyInstance(
                AuthoringRegistry.class.getClassLoader(),
                new Class<?>[] {AuthoringRegistry.class},
                (proxy, method, arguments) -> {
                  assertTrue(method.isDefault());
                  return InvocationHandler.invokeDefault(proxy, method, arguments);
                });
    var survey = surveyWith(List.of());

    assertThrows(UnsupportedOperationException.class, () -> legacy.survey(survey));
    assertThrows(NullPointerException.class, () -> legacy.survey(null));
  }

  @Test
  void registriesWithoutSocketSupportRefuseBothOperations() throws NoSuchMethodException {
    var legacy =
        (AuthoringRegistry)
            Proxy.newProxyInstance(
                AuthoringRegistry.class.getClassLoader(),
                new Class<?>[] {AuthoringRegistry.class},
                InvocationHandler::invokeDefault);
    var socket = new Socket<>("sample.music", new Name("tone"), Runnable.class);
    var word = new Name("soft");
    Runnable implementation = () -> {};
    assertThrows(UnsupportedOperationException.class, () -> legacy.socket(socket));
    assertThrows(
        UnsupportedOperationException.class, () -> legacy.offer(socket, word, implementation));
    assertThrows(NullPointerException.class, () -> legacy.socket(null));
    assertThrows(NullPointerException.class, () -> legacy.offer(null, word, implementation));
    assertThrows(NullPointerException.class, () -> legacy.offer(socket, null, implementation));
    // Exercise a caller that bypasses the generic non-null contract.
    var offer = AuthoringRegistry.class.getMethod("offer", Socket.class, Name.class, Object.class);
    var failure =
        assertThrows(
            InvocationTargetException.class, () -> offer.invoke(legacy, socket, word, null));
    assertInstanceOf(NullPointerException.class, failure.getCause());
  }

  @Test
  void aSurveyTakesSettingsThatARequestCanWrite() {
    var name = new Name("width");
    var scope = new Name("part");
    var settings =
        List.of(
            new Member(name, Member.Type.INTEGER),
            Member.number(new Name("grade")),
            Member.choice(new Name("edge"), "open", "closed"),
            Member.optional(new Name("surface"), Member.Type.RESOURCE_ID),
            Member.openName(new Name("style"), scope));

    assertEquals(settings, surveyWith(settings).settings());
    for (Member refused :
        List.of(
            new Member(name, Member.Type.BOX),
            new Member(name, Member.Type.ELEMENT),
            new Member(name, Member.Type.DATA_FILE),
            new Member(name, Member.Type.POSITIONS),
            Member.elements(name),
            Member.integers(name),
            Member.records(name, new Member(scope, Member.Type.INTEGER)),
            Member.definesName(name, scope),
            Member.refersToName(name, scope),
            Member.choice(name),
            Member.choice(name, "open", "open"),
            Member.choice(name, "Open"))) {
      assertThrows(IllegalArgumentException.class, () -> surveyWith(List.of(refused)));
    }
    assertThrows(
        IllegalArgumentException.class,
        () -> surveyWith(List.of(new Member(name, Member.Type.INTEGER), Member.number(name))));
  }

  @Test
  void aSurveyTakesAtMost32Settings() {
    var settings = new ArrayList<Member>();
    for (int index = 0; index < 32; index++) {
      settings.add(Member.number(new Name("setting_" + index)));
    }
    assertEquals(32, surveyWith(settings).settings().size());
    settings.add(Member.number(new Name("one_more")));
    assertThrows(IllegalArgumentException.class, () -> surveyWith(settings));
  }

  @Test
  void aProposalProposesSomethingAndAddsEachNameOnce() {
    var road = element("road");
    var file = new DataFile("kits/stone.aekit", ByteBuffer.allocate(1));

    assertEquals(1, proposal(List.of(file), List.of()).files().size());
    assertEquals(1, proposal(List.of(), List.of(road)).elements().size());
    assertThrows(IllegalArgumentException.class, () -> proposal(List.of(), List.of()));
    assertThrows(
        IllegalArgumentException.class, () -> proposal(List.of(), List.of(road, element("road"))));
  }

  @Test
  void aProposalHoldsAtMost1024FilesAnd1024Elements() {
    var elements = new ArrayList<DesignEdit.NewElement>();
    var files = new ArrayList<DataFile>();
    for (int index = 0; index < 1024; index++) {
      elements.add(element("road_" + index));
      files.add(new DataFile("kits/k" + index + ".aekit", ByteBuffer.allocate(0)));
    }
    assertEquals(1024, proposal(files, elements).elements().size());

    var file = new DataFile("kits/last.aekit", ByteBuffer.allocate(0));
    var moreFiles = Stream.concat(files.stream(), Stream.of(file)).toList();
    var moreElements = Stream.concat(elements.stream(), Stream.of(element("last"))).toList();
    assertThrows(IllegalArgumentException.class, () -> proposal(moreFiles, List.of()));
    assertThrows(IllegalArgumentException.class, () -> proposal(List.of(), moreElements));
  }

  @Test
  void aDataFileHoldsAtMost64MiBAndAProposalAtMost256MiB() {
    int most = 64 * 1024 * 1024;
    var source = ByteBuffer.allocate(most + 1);
    assertThrows(IllegalArgumentException.class, () -> new DataFile("a", source));

    // The same file four times over, so that its bytes are held once.
    var whole = new DataFile("a", source.limit(most));
    var four = List.of(whole, whole, whole, whole);
    assertEquals(4, proposal(four, List.of()).files().size());

    var one = new DataFile("b", ByteBuffer.allocate(1));
    var more = Stream.concat(four.stream(), Stream.of(one)).toList();
    assertThrows(IllegalArgumentException.class, () -> proposal(more, List.of()));
  }

  @Test
  void aDataFileCopiesWhatIsLeftOfItsBuffer() {
    var buffer = ByteBuffer.wrap(new byte[] {1, 2, 3}).position(1);
    var file = new DataFile("a", buffer);
    buffer.put(1, (byte) 9);

    assertEquals(ByteBuffer.wrap(new byte[] {2, 3}), file.data());
    assertEquals(1, buffer.position());
  }

  private static SurveyDeclaration surveyWith(List<Member> settings) {
    return new SurveyDeclaration(
        new Name("copy"), settings, (problem, job) -> new Stopped("", List.of()));
  }

  private static DesignEdit.NewElement element(String name) {
    return new DesignEdit.NewElement(
        "fixture.extension", new Name("road"), new Name(name), List.of());
  }

  private static SurveyProposal proposal(
      List<DataFile> files, List<DesignEdit.NewElement> elements) {
    return new SurveyProposal(files, elements, "", List.of());
  }

  private static Solution solutionWith(DesignEdit... edits) {
    return new Solution(
        new Name("answer"), ByteBuffer.allocate(0), "", List.of(), List.of(), Arrays.asList(edits));
  }

  @Test
  void anAreaKeepsItsRecordPatternAndItsIndexedViewValidatesPaths() {
    var origin = new Position(0, 0, 0);
    var box = new Box(origin, origin);
    var element = new Name("peer");
    var kind = new Name("earthwork");
    var member = new Name("areas");
    var area = new ElementArea(element, kind, member, box);

    var nested = new ElementAreaPath(area, "areas[2147483647].box");
    assertEquals("areas[2147483647].box", nested.memberPath());
    assertEquals(member, legacyAreaMember(nested.area()));
    for (String malformed :
        List.of(
            "areas[00].box",
            "areas[-1].box",
            "areas[2147483648].box",
            "areas[0]",
            "areas.box",
            "spoils[0].box")) {
      assertThrows(IllegalArgumentException.class, () -> new ElementAreaPath(area, malformed));
    }
  }

  @Test
  void legacyProblemsCanFilterTheirExistingPeerView() {
    var corner = new Position(1, 1, 1);
    var inside = new Box(corner, corner);
    var edge = new Box(corner, new Position(2, 2, 2));
    var above = new Box(new Position(1, 2, 1), new Position(1, 2, 1));
    var name = new Name("peer");
    var kind = new Name("earthwork");
    var member = new Name("edge");
    var matching = new ElementArea(name, kind, member, edge);
    var legacy =
        (Problem)
            Proxy.newProxyInstance(
                Problem.class.getClassLoader(),
                new Class<?>[] {Problem.class},
                (proxy, method, arguments) -> {
                  if (method.isDefault())
                    return InvocationHandler.invokeDefault(proxy, method, arguments);
                  if (method.getName().equals("otherAreas")) {
                    return List.of(matching, new ElementArea(name, kind, new Name("roof"), above));
                  }
                  throw new AssertionError(method);
                });
    var result = legacy.intersectingAreaPaths(List.of(inside, inside));
    assertEquals(List.of(new ElementAreaPath(matching, "edge")), result);
    assertEquals(List.of(), legacy.intersectingAreaPaths(List.of()));
    assertThrows(UnsupportedOperationException.class, result::clear);
    assertThrows(NullPointerException.class, () -> legacy.intersectingAreaPaths(null));
    Box[] incomplete = new Box[2];
    incomplete[0] = inside;
    assertThrows(
        NullPointerException.class, () -> legacy.intersectingAreaPaths(Arrays.asList(incomplete)));
  }

  /// Compiles the four-component pattern used by existing clients.
  private static Name legacyAreaMember(Object area) {
    return switch (area) {
      case ElementArea(_, _, Name member, _) -> member;
      default -> throw new AssertionError("not an element area");
    };
  }

  @Test
  void theModuleExportsOnePackageAndGivesTheExtensionApi() throws IOException {
    String module = Files.readString(MODULE, StandardCharsets.UTF_8);

    assertTrue(module.contains("requires transitive org.assemblyengine.extension.api;"), module);
    Matcher exports = Pattern.compile("exports ([a-z.]+);").matcher(module);
    var exported = new ArrayList<String>();
    while (exports.find()) {
      exported.add(exports.group(1));
    }
    assertEquals(List.of("org.assemblyengine.authoring.api"), exported);
  }

  private static Class<?> type(String name) {
    try {
      return Class.forName(PACKAGE + name);
    } catch (ClassNotFoundException e) {
      throw new AssertionError(name + " is no type of the API", e);
    }
  }

  private static String kind(Class<?> type) {
    if (type.isEnum()) {
      return "enum";
    }
    if (type.isRecord()) {
      return "record";
    }
    if (!type.isInterface()) {
      return "final class";
    }
    return type.isSealed() ? "sealed interface" : "interface";
  }

  /// The members as the table writes them, each code span its own item, with the names of an
  /// interface method's parameters left out, since a class file need not keep them.
  private static List<String> spans(String members) {
    var spans = new ArrayList<String>();
    Matcher span = SPAN.matcher(members);
    while (span.find()) {
      spans.add(span.group(1).replaceAll(" [a-z][A-Za-z]*(?=[,)])", ""));
    }
    return spans;
  }

  /// The members of a type as the table would write them.
  private static List<String> members(Class<?> type) {
    if (type.isEnum()) {
      return Arrays.stream(type.getEnumConstants()).map(Object::toString).toList();
    }
    if (type.isRecord()) {
      var members = new ArrayList<String>();
      Arrays.stream(type.getInterfaces()).map(Class::getSimpleName).forEach(members::add);
      for (RecordComponent component : type.getRecordComponents()) {
        members.add(simple(component.getGenericType()) + " " + component.getName());
      }
      // A record's factories are part of its surface, as the table lists them after the components.
      Arrays.stream(type.getDeclaredMethods())
          .filter(method -> Modifier.isPublic(method.getModifiers()))
          .filter(method -> Modifier.isStatic(method.getModifiers()))
          .filter(method -> !method.isSynthetic())
          .sorted((a, b) -> order(type, a) - order(type, b))
          .map(method -> "static " + signature(method))
          .forEach(members::add);
      return members;
    }
    if (type.isSealed()) {
      return Arrays.stream(type.getPermittedSubclasses()).map(Class::getSimpleName).toList();
    }
    if (!type.isInterface()) {
      return Arrays.stream(type.getConstructors())
          .map(constructor ->
              type.getSimpleName()
                  + "("
                  + Arrays.stream(constructor.getGenericParameterTypes())
                      .map(AuthoringApiTest::simple)
                      .collect(Collectors.joining(", "))
                  + ")")
          .toList();
    }
    return Arrays.stream(type.getDeclaredMethods())
        .filter(method -> Modifier.isPublic(method.getModifiers()))
        .filter(method -> !method.isSynthetic())
        .sorted((a, b) -> order(type, a) - order(type, b))
        .map(AuthoringApiTest::signature)
        .toList();
  }

  /// Reads a record's additional constructor descriptors, independent of reflection order.
  private static List<String> overloads(Class<?> type) {
    Class<?>[] canonical =
        Arrays.stream(type.getRecordComponents())
            .map(RecordComponent::getType)
            .toArray(Class<?>[]::new);
    return Arrays.stream(type.getConstructors())
        .filter(constructor -> !Arrays.equals(constructor.getParameterTypes(), canonical))
        .map(constructor ->
            type.getSimpleName()
                + "("
                + Arrays.stream(constructor.getGenericParameterTypes())
                    .map(AuthoringApiTest::simple)
                    .collect(Collectors.joining(", "))
                + ")")
        .sorted()
        .toList();
  }

  // An interface's methods in the order its source declares them, which reflection does not keep:
  // where its signature, with the parameters' names left out, first stands in the source.
  private static int order(Class<?> type, Method method) {
    try {
      String source =
          Files.readString(SOURCES.resolve(type.getSimpleName() + ".java"), StandardCharsets.UTF_8)
              .replaceAll(" [a-z][A-Za-z]*(?=[,)])", "");
      int at = source.indexOf(signature(method));
      assertTrue(at >= 0, "the source of " + type.getSimpleName() + " declares " + method);
      return at;
    } catch (IOException e) {
      throw new AssertionError(e);
    }
  }

  private static String signature(Method method) {
    return simple(method.getGenericReturnType())
        + " "
        + method.getName()
        + "("
        + Arrays.stream(method.getGenericParameterTypes())
            .map(AuthoringApiTest::simple)
            .collect(Collectors.joining(", "))
        + ")";
  }

  private static String simple(Type type) {
    if (type == DesignEdit.Members.class) return "DesignEdit.Members";
    if (type instanceof TypeVariable<?> variable) return variable.getName();
    if (type instanceof ParameterizedType parameterized) {
      return simple(parameterized.getRawType())
          + Arrays.stream(parameterized.getActualTypeArguments())
              .map(AuthoringApiTest::simple)
              .collect(Collectors.joining(", ", "<", ">"));
    }
    return ((Class<?>) type).getSimpleName();
  }
}
