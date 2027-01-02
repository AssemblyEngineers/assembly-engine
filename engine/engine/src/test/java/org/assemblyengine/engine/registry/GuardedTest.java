package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.solve.Guarded;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.read.Value;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Pins what stands between the engine and a component's code: a proxy equal only to itself with a
/// constant hash code and text, the engine's objects that cross it proxied, and the exceptions of
/// the component's code propagated as they were thrown.
class GuardedTest {
  private static final Name MEMBER = new Name("size");
  private static final RoleName ROLE = new RoleName("probe:wall");
  private static final Position AT = new Position(1, 2, 3);

  /// An offer that can return a guarded object or refuse the call.
  public interface Echo {
    Facet echo(Facet value) throws LoweringRefusal;
  }

  @Test
  void aNestedOfferFailureKeepsTheInnermostProvidersAttribution() {
    var cause = new IllegalArgumentException("bad echo");
    Echo implementation =
        value -> {
          throw cause;
        };
    var inner = (Echo) Guarded.offered(Echo.class, implementation, "sample.inner");
    var outer = (Echo) Guarded.offered(Echo.class, inner, "sample.outer");
    var fault = assertThrows(EngineFault.class, () -> outer.echo(new EngineFacet()));
    assertEquals("socket-provider", fault.invariant());
    assertEquals("sample.inner", fault.getMessage());
    assertSame(cause, fault.getCause());
  }

  @Test
  void offersGuardBothDirectionsAndPreserveDeclaredRefusals() throws LoweringRefusal {
    var seen = new AtomicReference<Facet>();
    var result = new EngineFacet();
    var refusal = new LoweringRefusal("no echo");
    Echo implementation =
        value -> {
          if (value == null) throw refusal;
          seen.set(value);
          return result;
        };
    var echo = (Echo) Guarded.offered(Echo.class, implementation, "sample.echo");
    var input = new EngineFacet();
    var output = echo.echo(input);
    assertNotSame(input, seen.get());
    assertNotSame(result, output);
    assertEquals("facet", Objects.requireNonNull(seen.get()).toString());
    assertEquals("facet", output.toString());
    assertSame(refusal, assertThrows(LoweringRefusal.class, () -> echo.echo(null)));
  }

  /// An engine facet that logs each call and has a text of its own.
  private static final class EngineFacet implements Facet {
    final List<String> calls = new ArrayList<>();

    @Override
    public boolean sets(Position at) {
      calls.add("sets " + at.x());
      return true;
    }

    @Override
    public BlockState content(Position at) {
      throw new AssertionError("content");
    }

    @Override
    public boolean isEmpty() {
      calls.add("isEmpty");
      return false;
    }

    @Override
    public Box bounds() {
      throw new AssertionError("bounds");
    }

    @Override
    public String toString() {
      return "the engine's facet";
    }
  }

  /// An engine record that logs each call and has a hash code and a text of its own.
  private static final class EngineRecord implements RecordValue {
    final List<String> calls = new ArrayList<>();

    @Override
    public long integerOrDefault(Member field) {
      return integer(field.name());
    }

    @Override
    public Rational numberOrDefault(Member field) {
      return number(field.name());
    }

    @Override
    public int choiceOrDefault(Member field) {
      return choice(field.name());
    }

    @Override
    public long integerOrSetting(Member field) {
      return integer(field.name());
    }

    @Override
    public Rational numberOrSetting(Member field) {
      return number(field.name());
    }

    @Override
    public int choiceOrSetting(Member field) {
      return choice(field.name());
    }

    @Override
    public Box box(Name field) {
      throw new AssertionError("box");
    }

    @Override
    public long integer(Name field) {
      calls.add("integer " + field.text());
      return 600;
    }

    @Override
    public String resourceId(Name field) {
      throw new AssertionError("resourceId");
    }

    @Override
    public int choice(Name field) {
      calls.add("choice " + field.text());
      return 1;
    }

    @Override
    public boolean has(Name field) {
      calls.add("has " + field.text());
      return true;
    }

    @Override
    public Rational number(Name field) {
      calls.add("number " + field.text());
      return new Rational(1, 3);
    }

    @Override
    public Name element(Name field) {
      calls.add("element " + field.text());
      return new Name("west");
    }

    @Override
    public Name name(Name field) {
      throw new AssertionError("name");
    }

    @Override
    public int hashCode() {
      return 7;
    }

    @Override
    public String toString() {
      return "the engine's record";
    }
  }

  /// An engine setting that logs each call and has a text of its own.
  private static final class EngineSetting implements Setting {
    final List<String> calls = new ArrayList<>();

    @Override
    public boolean has() {
      calls.add("has");
      return true;
    }

    @Override
    public long integer() {
      calls.add("integer");
      return 48;
    }

    @Override
    public long integerOrDefault() {
      return integer();
    }

    @Override
    public int choiceOrDefault() {
      return choice();
    }

    @Override
    public Rational numberOrDefault() {
      return number();
    }

    @Override
    public Box box() {
      throw new AssertionError("box");
    }

    @Override
    public String resourceId() {
      throw new AssertionError("resourceId");
    }

    @Override
    public List<Position> positions() {
      throw new AssertionError("positions");
    }

    @Override
    public List<Long> integers() {
      throw new AssertionError("integers");
    }

    @Override
    public int choice() {
      throw new AssertionError("choice");
    }

    @Override
    public Rational number() {
      throw new AssertionError("number");
    }

    @Override
    public int count() {
      throw new AssertionError("count");
    }

    @Override
    public RecordValue record(int index) {
      throw new AssertionError("record");
    }

    @Override
    public int hashCode() {
      return 7;
    }

    @Override
    public String toString() {
      return "the engine's setting";
    }
  }

  /// An engine element that gives its facet for a read and has a text of its own.
  private static final class EngineElement implements Element {
    final EngineFacet facet = new EngineFacet();
    final EngineRecord record = new EngineRecord();
    final EngineSetting setting = new EngineSetting();
    final List<String> calls = new ArrayList<>();
    final List<String> kitCalls = new ArrayList<>();
    // A kit that answers its name, which is all the guard's test asks of it.
    final Kit kit =
        (Kit)
            Proxy.newProxyInstance(
                Kit.class.getClassLoader(),
                new Class<?>[] {Kit.class},
                (proxy, method, arguments) -> {
                  // A failing assertion prints the stub.
                  if (method.getName().equals("toString")) return "the engine's kit";
                  kitCalls.add(method.getName());
                  return new Name("walls");
                });

    @Override
    public long integerOrDefault(Member member) {
      return integer(member.name());
    }

    @Override
    public Rational numberOrDefault(Member member) {
      return number(member.name());
    }

    @Override
    public int choiceOrDefault(Member member) {
      return choice(member.name());
    }

    @Override
    public long integerOrSetting(Member member) {
      return integer(member.name());
    }

    @Override
    public Rational numberOrSetting(Member member) {
      return number(member.name());
    }

    @Override
    public int choiceOrSetting(Member member) {
      return choice(member.name());
    }

    @Override
    public Setting setting(Name name) {
      calls.add("setting " + name.text());
      return setting;
    }

    @Override
    public Name name() {
      calls.add("name");
      return new Name("kind");
    }

    @Override
    public boolean has(Name member) {
      calls.add("has " + member.text());
      return false;
    }

    @Override
    public int choice(Name member) {
      calls.add("choice " + member.text());
      return 2;
    }

    @Override
    public int count(Name member) {
      calls.add("count " + member.text());
      return 2;
    }

    @Override
    public RecordValue record(Name member, int index) {
      calls.add("record " + member.text() + " " + index);
      return record;
    }

    @Override
    public Box box(Name member) {
      throw new AssertionError("box");
    }

    @Override
    public long integer(Name member) {
      calls.add("integer " + member.text());
      return 42;
    }

    @Override
    public Rational number(Name member) {
      calls.add("number " + member.text());
      return new Rational(5, 2);
    }

    @Override
    public List<Position> positions(Name member) {
      throw new AssertionError("positions");
    }

    @Override
    public List<Long> integers(Name member) {
      throw new AssertionError("integers");
    }

    @Override
    public String resourceId(Name member) {
      throw new AssertionError("resourceId");
    }

    @Override
    public Name element(Name member) {
      throw new AssertionError("element");
    }

    @Override
    public Name name(Name member) {
      throw new AssertionError("name");
    }

    @Override
    public ByteBuffer dataFile(Name member) {
      throw new AssertionError("dataFile");
    }

    @Override
    public ByteBuffer dataFileDigest(Name member) {
      throw new AssertionError("dataFileDigest");
    }

    @Override
    public Kit kit(Name member) {
      calls.add("kit " + member.text());
      return kit;
    }

    @Override
    public Name elementOrDefault(Member member) {
      throw new AssertionError("elementOrDefault");
    }

    @Override
    public ByteBuffer dataFileOrDefault(Member member) {
      throw new AssertionError("dataFileOrDefault");
    }

    @Override
    public Kit kitOrDefault(Member member) {
      throw new AssertionError("kitOrDefault");
    }

    @Override
    public ByteBuffer digest() {
      calls.add("digest");
      return ByteBuffer.wrap(new byte[] {1, 2}).asReadOnlyBuffer();
    }

    @Override
    public ByteBuffer digestOf(Name member) {
      calls.add("digestOf " + member.text());
      return ByteBuffer.wrap(new byte[] {3}).asReadOnlyBuffer();
    }

    @Override
    public ByteBuffer digestOf(Name member, int index) {
      calls.add("digestOf " + member.text() + " " + index);
      return ByteBuffer.wrap(new byte[] {4, 5, 6}).asReadOnlyBuffer();
    }

    @Override
    public Value feature(Name member, Name feature) {
      throw new AssertionError("feature");
    }

    @Override
    public Facet facet(Name member, RoleName role) {
      calls.add("facet " + member.text() + " " + role.text());
      return facet;
    }

    @Override
    public Facet composedFacet(Name member, RoleName role) {
      throw new AssertionError("composedFacet");
    }

    @Override
    public Name element(Name member, int index) {
      calls.add("element " + member.text() + " " + index);
      return new Name("arm");
    }

    @Override
    public Value feature(Name member, int index, Name feature) {
      throw new AssertionError("feature");
    }

    @Override
    public Facet facet(Name member, int index, RoleName role) {
      calls.add("facet " + member.text() + " " + index + " " + role.text());
      return facet;
    }

    @Override
    public Facet composedFacet(Name member, int index, RoleName role) {
      throw new AssertionError("composedFacet");
    }

    @Override
    public String toString() {
      return "the engine's element";
    }
  }

  @Test
  void aProxyIsEqualOnlyToItselfAndAnswersWithConstantsWithoutCallingItsTarget() {
    Rule rule =
        (element, view) -> {
          throw new AssertionError("the target ran");
        };
    Rule first = Guarded.over(Rule.class, rule, "rule");
    Rule second = Guarded.over(Rule.class, rule, "rule");

    assertEquals(0, first.hashCode());
    assertEquals("rule", first.toString());
    assertEquals(first, first);
    assertNotEquals(first, second);
    assertFalse(first.equals(null));
    assertNotEquals(first, "rule");
  }

  @Test
  void aProxyGivesTheTargetsResultFromTheArgumentsItWasGiven() throws LoweringRefusal {
    Lowerer lowerer = element -> List.of();
    var engine = new EngineElement();

    List<?> forms = Guarded.over(Lowerer.class, lowerer, "lowerer").lower(engine);

    assertEquals(List.of(), forms);
  }

  @Test
  void anElementAndAViewCrossAsProxiesWhoseCallsReachTheEnginesObjects() {
    var engine = new EngineElement();
    var received = new AtomicReference<Element>();
    var seen = new AtomicReference<WorldView>();
    Rule rule =
        (element, view) -> {
          received.set(element);
          seen.set(view);
          assertEquals(42, element.integer(MEMBER));
          assertEquals("probe:" + 7, view.block(7, 0, 0));
          return Arrays.asList("one", null);
        };
    WorldView world = (x, y, z) -> "probe:" + x;

    List<String> texts = Guarded.over(Rule.class, rule, "rule").check(engine, world);

    assertEquals(Arrays.asList("one", null), texts);
    assertEquals(List.of("integer size"), engine.calls);
    assertNotSame(engine, received.get());
    assertNotSame(world, seen.get());
    assertEquals("element", received.get().toString());
    assertEquals("view", seen.get().toString());
    assertEquals(0, received.get().hashCode());
    assertEquals(0, seen.get().hashCode());
  }

  @Test
  void anOptionalMemberIsTestedAndAChoiceIsReadThroughTheProxy() {
    var engine = new EngineElement();
    var received = new AtomicReference<Element>();
    Rule rule =
        (element, view) -> {
          received.set(element);
          assertEquals(false, element.has(MEMBER));
          assertEquals(2, element.choice(MEMBER));
          return List.of();
        };

    Guarded.over(Rule.class, rule, "rule").check(engine, (x, y, z) -> "");

    assertEquals(List.of("has size", "choice size"), engine.calls);
    assertNotSame(engine, received.get());
    assertEquals(true, Proxy.isProxyClass(received.get().getClass()));
  }

  @Test
  void aRecordTheEngineGivesCrossesAsAProxyWhoseCallsReachTheEnginesRecord() {
    var engine = new EngineElement();
    var first = new AtomicReference<RecordValue>();
    var second = new AtomicReference<RecordValue>();
    Rule rule =
        (element, view) -> {
          assertEquals(2, element.count(MEMBER));
          RecordValue record = element.record(MEMBER, 1);
          first.set(record);
          second.set(element.record(MEMBER, 0));
          assertEquals(600, record.integer(MEMBER));
          assertEquals(1, record.choice(MEMBER));
          return List.of();
        };

    Guarded.over(Rule.class, rule, "rule").check(engine, (x, y, z) -> "");

    // The component holds a proxy, never the engine's object, and the proxy answers for itself.
    RecordValue record = first.get();
    assertNotSame(engine.record, record);
    assertEquals(true, Proxy.isProxyClass(record.getClass()));
    assertEquals("record", record.toString());
    assertEquals(0, record.hashCode());
    assertEquals(record, record);
    assertEquals(false, record.equals(second.get()));
    assertEquals(false, record.equals(engine.record));
    assertEquals(false, engine.record.equals(record));
    assertEquals(List.of("count size", "record size 1", "record size 0"), engine.calls);
    assertEquals(List.of("integer size", "choice size"), engine.record.calls);
  }

  @Test
  void scalarFallbackReadsReachTheEngineThroughBothProxies() {
    var engine = new EngineElement();
    var integer = Member.optional(MEMBER, Member.Type.INTEGER);
    var number = Member.optional(Member.number(MEMBER));
    var choice = Member.optional(Member.choice(MEMBER, "low", "medium", "high"));
    Rule rule =
        (element, view) -> {
          assertEquals(42, element.integerOrDefault(integer));
          assertEquals(new Rational(5, 2), element.numberOrDefault(number));
          assertEquals(2, element.choiceOrDefault(choice));

          var record = element.record(MEMBER, 0);
          assertEquals(600, record.integerOrDefault(integer));
          assertEquals(new Rational(1, 3), record.numberOrDefault(number));
          assertEquals(1, record.choiceOrDefault(choice));
          return List.of();
        };

    Guarded.over(Rule.class, rule, "rule").check(engine, (x, y, z) -> "");

    assertEquals(
        List.of("integer size", "number size", "choice size", "record size 0"), engine.calls);
    assertEquals(List.of("integer size", "number size", "choice size"), engine.record.calls);
  }

  @Test
  void aSettingTheEngineGivesCrossesAsAProxyWhoseCallsReachTheEnginesSetting() {
    var engine = new EngineElement();
    var first = new AtomicReference<Setting>();
    var second = new AtomicReference<Setting>();
    Rule rule =
        (element, view) -> {
          Setting setting = element.setting(MEMBER);
          first.set(setting);
          second.set(element.setting(MEMBER));
          assertEquals(true, setting.has());
          assertEquals(48, setting.integer());
          return List.of();
        };

    Guarded.over(Rule.class, rule, "rule").check(engine, (x, y, z) -> "");

    // The component holds a proxy, never the engine's object, and the proxy answers for itself.
    Setting setting = first.get();
    assertNotSame(engine.setting, setting);
    assertEquals(true, Proxy.isProxyClass(setting.getClass()));
    assertEquals("setting", setting.toString());
    assertEquals(0, setting.hashCode());
    assertEquals(setting, setting);
    assertEquals(false, setting.equals(second.get()));
    assertEquals(false, setting.equals(engine.setting));
    assertEquals(false, engine.setting.equals(setting));
    assertEquals(List.of("setting size", "setting size"), engine.calls);
    assertEquals(List.of("has", "integer"), engine.setting.calls);
  }

  @Test
  void aNumberIsReadThroughTheProxyAsTheEnginesOwnValue() {
    var engine = new EngineElement();
    var read = new AtomicReference<Rational>();
    Rule rule =
        (element, view) -> {
          read.set(element.number(MEMBER));
          return List.of();
        };

    Guarded.over(Rule.class, rule, "rule").check(engine, (x, y, z) -> "");

    assertEquals(List.of("number size"), engine.calls);
    assertEquals(new Rational(5, 2), read.get());
  }

  @Test
  void aKitTheEngineGivesCrossesAsAProxyWhoseCallsReachTheEnginesKit() {
    var engine = new EngineElement();
    var held = new AtomicReference<Kit>();
    Rule rule =
        (element, view) -> {
          Kit kit = element.kit(MEMBER);
          held.set(kit);
          assertEquals(new Name("walls"), kit.name());
          return List.of();
        };

    Guarded.over(Rule.class, rule, "rule").check(engine, (x, y, z) -> "");

    Kit kit = held.get();
    assertNotSame(engine.kit, kit);
    assertEquals(true, Proxy.isProxyClass(kit.getClass()));
    assertEquals("kit", kit.toString());
    assertEquals(0, kit.hashCode());
    assertEquals(false, kit.equals(engine.kit));
    assertEquals(List.of("kit size"), engine.calls);
    assertEquals(List.of("name"), engine.kitCalls);
  }

  @Test
  void aFacetTheEngineGivesCrossesAsAProxyWhoseCallsReachTheEnginesFacet() {
    var engine = new EngineElement();
    Rule rule =
        (element, view) -> {
          Facet facet = element.facet(MEMBER, ROLE);
          assertEquals(true, facet.sets(AT));
          assertEquals(false, facet.isEmpty());
          assertEquals("facet", facet.toString());
          assertEquals(0, facet.hashCode());
          return List.of();
        };

    Guarded.over(Rule.class, rule, "rule").check(engine, (x, y, z) -> "");

    assertEquals(List.of("facet size probe:wall"), engine.calls);
    assertEquals(List.of("sets 1", "isEmpty"), engine.facet.calls);
  }

  @Test
  void aFacetOfAnElementListCrossesAsAProxyToo() {
    var engine = new EngineElement();
    var received = new AtomicReference<Facet>();
    Rule rule =
        (element, view) -> {
          received.set(element.facet(MEMBER, 2, ROLE));
          return List.of();
        };

    Guarded.over(Rule.class, rule, "rule").check(engine, (x, y, z) -> "");

    assertEquals(List.of("facet size 2 probe:wall"), engine.calls);
    assertEquals(false, received.get() == engine.facet);
    assertEquals("facet", received.get().toString());
  }

  @Test
  void aDigestTheEngineGivesCrossesAsTheBufferItIsAndEachCallReachesTheEnginesElement() {
    var engine = new EngineElement();
    var buffers = new ArrayList<ByteBuffer>();
    Rule rule =
        (element, view) -> {
          buffers.add(element.digest());
          buffers.add(element.digestOf(MEMBER));
          buffers.add(element.digestOf(MEMBER, 1));
          return List.of();
        };

    Guarded.over(Rule.class, rule, "rule").check(engine, (x, y, z) -> "");

    // A buffer is a platform object whose members the allow-list names, so it crosses as it is.
    assertEquals(List.of("digest", "digestOf size", "digestOf size 1"), engine.calls);
    assertEquals(3, buffers.size());
    for (ByteBuffer buffer : buffers) {
      assertFalse(Proxy.isProxyClass(buffer.getClass()));
      assertEquals(true, buffer.isReadOnly());
      assertEquals(0, buffer.position());
    }
    assertEquals(List.of(2, 1, 3), buffers.stream().map(ByteBuffer::remaining).toList());
  }

  @Test
  void aRegistryCrossesAsAProxyThatStillRefusesWhatTheRecorderRefuses() {
    var recorder = new Recorder("probe");
    var received = new AtomicReference<Registry>();
    Component entry =
        registry -> {
          received.set(registry);
          assertThrows(NullPointerException.class, () -> registry.elementKind(null));
          registry.elementKind(new ElementKind(new Name("arch")));
        };

    Guarded.over(Component.class, entry, "component").register(recorder);
    recorder.close();

    assertNotSame(recorder, received.get());
    assertEquals("registry", received.get().toString());
    assertEquals(0, received.get().hashCode());
    assertEquals(List.of("arch"), List.copyOf(recorder.accepted().keySet()));
    assertThrows(IllegalStateException.class, () -> received.get().elementKind(null));
  }

  @Test
  void anUncheckedExceptionAnErrorAndADeclaredRefusalPropagateUnchanged() {
    var unchecked = new IllegalStateException("thrown by the lowerer");
    var error = new AssertionError("thrown by the lowerer");
    var refusal = new LoweringRefusal();
    var element = new EngineElement();

    assertSame(
        unchecked,
        assertThrows(
            IllegalStateException.class,
            () ->
                Guarded.over(
                        Lowerer.class,
                        e -> {
                          throw unchecked;
                        },
                        "lowerer")
                    .lower(element)));
    assertSame(
        error,
        assertThrows(
            AssertionError.class,
            () ->
                Guarded.over(
                        Lowerer.class,
                        e -> {
                          throw error;
                        },
                        "lowerer")
                    .lower(element)));
    assertSame(
        refusal,
        assertThrows(
            LoweringRefusal.class,
            () ->
                Guarded.over(
                        Lowerer.class,
                        e -> {
                          throw refusal;
                        },
                        "lowerer")
                    .lower(element)));
  }

  @Test
  void aProxyIsAnApiInterfaceNotTheTargetsClass() {
    Lowerer lowerer = element -> List.of();

    Lowerer proxy = Guarded.over(Lowerer.class, lowerer, "lowerer");

    assertInstanceOf(Lowerer.class, proxy);
    assertSame(true, Proxy.isProxyClass(proxy.getClass()));
    assertNotSame(lowerer.getClass(), proxy.getClass());
  }
}
