package org.assemblyengine.cli;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Function;
import org.assemblyengine.authoring.ElementValues;
import org.assemblyengine.authoring.SiteSettings;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.solve.CapturedKits;
import org.assemblyengine.engine.solve.MemberDefaultObservations;
import org.assemblyengine.engine.solve.SurfaceReads;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Socket;
import org.assemblyengine.engine.editor.SocketFacts;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.lsp.ToolProjection;
import org.assemblyengine.serve.ToolBinding;
import org.jspecify.annotations.Nullable;

/// Adapts one retained binding into the immutable values an authoring part reads.
final class WorkerBinding {
  private WorkerBinding() {}

  /// Only a typed element identity crosses back into the extension's local Name API.
  static String local(String identity) {
    int dot = identity.indexOf('.');
    return dot < 0 ? identity : ElementScope.of(identity.substring(0, dot)).local(identity);
  }

  /// A captured digest is keyed by the full identity of the referenced element.
  static String qualified(String owner, String name) {
    return ElementScope.reference(owner, name);
  }

  /// A data member names an assembly-relative file, even when a host needs a world-relative URI.
  static String visibleData(String owner, String path) {
    int dot = owner.indexOf('.');
    if (dot < 0 || !path.startsWith("data/")) return path;
    return ElementScope.of(owner.substring(0, dot)).assembly() + "/" + path;
  }

  /// Private solver stores are local to the assembly of the bound element.
  static java.nio.file.Path dataRoot(java.nio.file.Path site, String owner) {
    int dot = owner.indexOf('.');
    return dot < 0 ? site : site.resolve(ElementScope.of(owner.substring(0, dot)).assembly());
  }

  /// Reuse the immutable spans and bound values while projecting the element into a solve.
  static EditorResult.Element localElement(EditorResult.Element element) {
    String local = local(element.name());
    if (local.equals(element.name())) return element;
    return new EditorResult.Element(
        local,
        element.kind(),
        element.component(),
        element.start(),
        element.end(),
        element.nameStart(),
        element.nameEnd(),
        element.box(),
        element.cells(),
        element.members(),
        element.solved(),
        element.origin());
  }

  /// Recreate the solver's local view while replaying the world capture at acceptance.
  static EditorResult.SolvedBinding localBinding(EditorResult.SolvedBinding binding, String owner) {
    int separator = owner.indexOf('.');
    if (separator < 0) return binding;
    return localBinding(binding, ElementScope.of(owner.substring(0, separator)));
  }

  /// Convert the captured world to its sole assembly's local element namespace.
  static EditorResult.SolvedBinding localBinding(
      EditorResult.SolvedBinding binding, ElementScope scope) {
    return new EditorResult.SolvedBinding(
        binding.metadata(),
        binding.uses(),
        binding.constraints(),
        binding.elements().stream().map(WorkerBinding::localElement).toList(),
        binding.settings(),
        name -> binding.ownDigests().apply(scope.qualify(name)),
        binding.requires(),
        binding.names(),
        name -> binding.namedDigests().apply(scope.qualify(name)),
        binding.calculations());
  }

  /// The binding's typed references and extension digests use local element names.
  static EditorResult.SolvedBinding localBinding(ToolBinding binding, EditorResult.Element target) {
    var facts = binding.facts();
    var capture = facts.authoring().orElseThrow();
    var names = facts.elements().stream().map(WorkerBinding::localElement).toList();
    return new EditorResult.SolvedBinding(
            binding.metadata().orElseThrow(),
            facts.load().orElseThrow().uses(),
            capture.constraints().orElseThrow(),
            names,
            facts.settings(),
            name ->
                Objects.requireNonNull(capture.own().get(qualified(target.name(), name)), name)
                    .bytes())
        .withNamedDigests(name ->
            Objects.requireNonNull(capture.named().get(qualified(target.name(), name)), name)
                .bytes());
  }

  /// Finds the element whose captured start matches the client's encoded position.
  static Optional<EditorResult.Element> target(
      ToolBinding binding, ToolProjection projection, ToolRequest.Target target) {
    EditorResult.Source source = binding.sources().get(target.path());
    if (source == null) {
      return Optional.empty();
    }
    var position =
        new JsonObject(
            Map.of(
                "line",
                new JsonInteger(target.line()),
                "character",
                new JsonInteger(target.character())));
    return binding.facts().elements().stream()
        .filter(element -> element.start().path().equals(target.path()))
        .filter(element ->
            projection
                .position(source.bytes(), element.start())
                .filter(position::equals)
                .isPresent())
        .findFirst();
  }

  /// Gives an element when the checkpoint retained all data needed by an authoring call.
  static Optional<Element> element(ToolBinding binding, EditorResult.Element element) {
    return reader(binding).apply(element);
  }

  /// Reads the elements of one binding as [#element] does. Each data file is copied from the
  /// capture, and each kit with no finding parsed, once and then kept by path for as long as the
  /// function is, so the elements that name one file share its bytes however often a session picks
  /// them.
  static Function<EditorResult.Element, Optional<Element>> reader(ToolBinding binding) {
    return binding
        .facts()
        .authoring()
        .map(capture ->
            reader(binding, path -> captured(binding, path), Engine.capturedKits(capture)))
        .orElseGet(() -> _ -> Optional.empty());
  }

  /// [#reader(ToolBinding)] over the given reading of files and kits. It asks for a path's bytes
  /// once, and for its kit once unless the kit has a finding, which a captured site never has.
  ///
  /// @param files gives the bytes of a captured data file in an array that nothing else writes
  static Function<EditorResult.Element, Optional<Element>> reader(
      ToolBinding binding, Function<String, byte[]> files, CapturedKits kits) {
    var read = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    var parsed = new TreeMap<String, Kit>(CodePointOrder.INSTANCE);
    Function<String, byte[]> once = path -> read.computeIfAbsent(path, files);
    // A tool saves no solved file, so the blocks its kits turn are recorded nowhere, and one view
    // of a kit serves every element.
    CapturedKits shared =
        (path, bytes, turning) -> {
          if (!parsed.containsKey(path)) {
            kits.kit(path, bytes, turning).ifPresent(kit -> parsed.put(path, kit));
          }
          return Optional.ofNullable(parsed.get(path));
        };
    return element ->
        values(binding, element, once, shared, _ -> {}, new SurfaceReads())
            .map(values ->
                values.element(
                    settings(
                        binding.metadata().orElseThrow(),
                        binding.facts().load().orElseThrow(),
                        binding.facts().settings())));
  }

  /// Gives the captured values so one solve can share its settings across all its elements. They
  /// are not complete, and so are not given, when a file is missing or a kit has a finding.
  ///
  /// @param kits reads the element's kits, shared by the elements of one solve
  /// @param turning is told each block that one of the element's kits turns
  static Optional<ElementValues> values(
      ToolBinding binding,
      EditorResult.Element element,
      CapturedKits kits,
      Consumer<String> turning) {
    return values(binding, element, kits, turning, new SurfaceReads());
  }

  /// Shares the solve's observations with every element it can ask about.
  static Optional<ElementValues> values(
      ToolBinding binding,
      EditorResult.Element element,
      CapturedKits kits,
      Consumer<String> turning,
      SurfaceReads reads) {
    return values(binding, element, path -> captured(binding, path), kits, turning, reads);
  }

  /// The bytes of a captured data file, in an array that no one else holds.
  private static byte[] captured(ToolBinding binding, String path) {
    var capture = binding.facts().authoring().orElseThrow();
    return Objects.requireNonNull(capture.data().get(path)).bytes();
  }

  /// [#values] with `data` giving the bytes of each data file, which the values hold without
  /// copying them.
  private static Optional<ElementValues> values(
      ToolBinding binding,
      EditorResult.Element element,
      Function<String, byte[]> data,
      CapturedKits kits,
      Consumer<String> turning,
      SurfaceReads reads) {
    var facts = binding.facts();
    if (binding.metadata().isEmpty() || facts.load().isEmpty() || facts.authoring().isEmpty()) {
      return Optional.empty();
    }
    EditorResult.Metadata metadata = binding.metadata().orElseThrow();
    EditorResult.AuthoringCapture capture = facts.authoring().orElseThrow();
    Optional<EditorResult.Kind> declared =
        metadata.kinds().stream()
            .filter(candidate ->
                candidate.component().equals(element.component())
                    && candidate.name().equals(element.kind()))
            .findFirst();
    if (declared.isEmpty() || !complete(declared.orElseThrow(), element, capture)) {
      return Optional.empty();
    }
    EditorResult.Kind kind = declared.orElseThrow();
    var values = written(element);
    var files = new TreeMap<String, ByteBuffer>(CodePointOrder.INSTANCE);
    var held = new TreeMap<String, Kit>(CodePointOrder.INSTANCE);
    for (var file : Objects.requireNonNull(capture.files().get(element.name())).entrySet()) {
      String member = file.getKey();
      String path = file.getValue();
      byte[] content = data.apply(path);
      // Read-only, so that the values hold these bytes and no copy of them.
      files.put(member, ByteBuffer.wrap(content).asReadOnlyBuffer());
      if (kind.solved().orElse(Set.of()).contains(member)) values.put(member, new JsonString(path));
      if (!kind.kits().contains(member)) continue;
      Optional<Kit> kit =
          kits.kit(
              path,
              content,
              turning,
              () -> {
                var reference = (JsonString) kind.named(element, member).orElseThrow();
                reads.record(local(element.name()), member, reference.value(), content);
              });
      if (kit.isEmpty()) return Optional.empty();
      held.put(member, kit.orElseThrow());
    }
    var digests = new TreeMap<String, List<ByteBuffer>>(CodePointOrder.INSTANCE);
    digestReads(kind)
        .forEach(member -> {
          Optional<JsonValue> value = kind.named(element, member);
          digests.put(
              member, value.map(names -> named(names, capture, element.name())).orElse(List.of()));
        });
    var supplied =
        new ElementValues(
            element.component(),
            new Name(local(element.name())),
            members(kind),
            values,
            bytes(Objects.requireNonNull(capture.own().get(element.name()))),
            files,
            digests,
            kind.presentation(),
            held);
    return Optional.of(supplied);
  }

  /// The values of an element as a peer of a solve's target. A peer reads no file and no digest
  /// through a member, so its values are given whether or not the capture holds what they name.
  ///
  /// @param digest the digest of the element's own members
  static ElementValues peer(EditorResult.Kind kind, EditorResult.Element element, byte[] digest) {
    var digests = new TreeMap<String, List<ByteBuffer>>(CodePointOrder.INSTANCE);
    // The members stay declared, so that a read through one is refused for what the peer lacks.
    digestReads(kind).forEach(member -> digests.put(member, List.of()));
    return new ElementValues(
        element.component(),
        new Name(local(element.name())),
        members(kind),
        written(element),
        ByteBuffer.wrap(digest),
        Map.of(),
        digests,
        kind.presentation());
  }

  /// Exactly the members for which a peer can report has() as true. Its own digest covers their
  /// effective values, but a default and an explicit reference can give the same digest.
  static JsonArray peerPresence(EditorResult.Kind kind, EditorResult.Element element) {
    return new JsonArray(
        element.members().keySet().stream()
            .filter(kind.optional()::contains)
            .filter(name -> !"DATA_FILE".equals(kind.members().get(name)))
            .sorted(CodePointOrder.INSTANCE)
            .<JsonValue>map(JsonString::new)
            .toList());
  }

  private static Map<String, JsonValue> written(EditorResult.Element element) {
    var values = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    element.members().forEach((name, value) -> values.put(name, value.value()));
    return values;
  }

  /// The element members whose digest the kind reads.
  static List<String> digestReads(EditorResult.Kind kind) {
    return kind.reads().stream()
        .filter(read -> read.read() == EditorResult.ReadKind.DIGEST)
        .map(EditorResult.KindRead::member)
        .toList();
  }

  /// The kind's member declarations, in the order declared.
  static List<Member> members(EditorResult.Kind kind) {
    return members(
        kind.members(),
        kind.optional(),
        kind.choices(),
        kind.fields(),
        kind.presentation(),
        dataFileKinds(kind),
        kind.names(),
        kind.rules());
  }

  /// An authoring call must have every value its element may expose, even after a restart.
  private static boolean complete(
      EditorResult.Kind kind, EditorResult.Element element, EditorResult.AuthoringCapture capture) {
    Map<String, String> files = capture.files().get(element.name());
    if (files == null || !capture.own().containsKey(element.name())) {
      return false;
    }
    var heldFiles =
        kind.members().entrySet().stream()
            .filter(entry -> entry.getValue().equals("DATA_FILE"))
            .map(Map.Entry::getKey)
            .filter(member ->
                kind.solved().orElse(Set.of()).contains(member)
                    ? files.containsKey(member)
                    : kind.named(element, member).isPresent())
            .toList();
    if (files.size() != heldFiles.size()
        || !files.keySet().containsAll(heldFiles)
        || files.values().stream().anyMatch(path -> !capture.data().containsKey(path))) {
      return false;
    }
    return kind.reads().stream()
        .filter(read -> read.read() == EditorResult.ReadKind.DIGEST)
        .allMatch(read ->
            kind.named(element, read.member())
                .map(value -> namedAvailable(value, capture, element.name()))
                .orElse(true));
  }

  /// A digest-read member needs a captured digest for every name it holds or has by default.
  private static boolean namedAvailable(
      JsonValue held, EditorResult.AuthoringCapture capture, String owner) {
    List<JsonValue> names = held instanceof JsonArray array ? array.elements() : List.of(held);
    return names.stream()
        .allMatch(item ->
            item instanceof JsonString(String name)
                && capture.named().containsKey(qualified(owner, name)));
  }

  /// The named digests of an element member, in the order it names them.
  private static List<ByteBuffer> named(
      JsonValue value, EditorResult.AuthoringCapture capture, String owner) {
    return digestNames(value).stream()
        .map(name -> bytes(Objects.requireNonNull(capture.named().get(qualified(owner, name)))))
        .toList();
  }

  /// Both the proof and the worker preserve repetitions and the order of a list member.
  static List<String> digestNames(JsonValue value) {
    List<JsonValue> names = value instanceof JsonArray array ? array.elements() : List.of(value);
    return names.stream().map(item -> ((JsonString) item).value()).toList();
  }

  /// How each data file member that is not read as supplied is read.
  private static Map<String, Member.DataFileKind> dataFileKinds(EditorResult.Kind kind) {
    var kinds = new TreeMap<String, Member.DataFileKind>(CodePointOrder.INSTANCE);
    kind.solved().orElse(Set.of()).forEach(member -> kinds.put(member, Member.DataFileKind.SOLVED));
    kind.kits().forEach(member -> kinds.put(member, Member.DataFileKind.KIT));
    return kinds;
  }

  /// Rebuilds declarations without losing their declared order.
  private static List<Member> members(
      Map<String, String> types,
      Set<String> optional,
      Map<String, List<String>> choices,
      Map<String, List<EditorResult.Field>> fields,
      EditorResult.Presentation presentation,
      Map<String, Member.DataFileKind> dataFiles,
      Map<String, EditorResult.LocalNames> names,
      Map<String, EditorResult.NameRule> rules) {
    return types.entrySet().stream()
        .map(entry -> {
          var rule = rules.getOrDefault(entry.getKey(), EditorResult.NameRule.NONE);
          var socket = SocketFacts.from(presentation.member(entry.getKey()).facts());
          return new Member(
              new Name(entry.getKey()),
              Member.Type.valueOf(entry.getValue()),
              optional.contains(entry.getKey())
                  ? Member.Presence.OPTIONAL
                  : Member.Presence.REQUIRED,
              socket.isPresent() ? List.of() : choices.getOrDefault(entry.getKey(), List.of()),
              fields.getOrDefault(entry.getKey(), List.of()).stream()
                  .map(WorkerBinding::field)
                  .toList(),
              dataFiles.getOrDefault(entry.getKey(), Member.DataFileKind.RAW),
              false,
              Optional.ofNullable(names.get(entry.getKey())).map(WorkerBinding::localNames),
              rule.kinds().map(words -> words.stream().map(Name::new).toList()),
              rule.warn(),
              rule.aspects(), socket.map(WorkerBinding::identity));
        })
        .toList();
  }

  /// Rebuilds the declaration of a record field.
  private static Member field(EditorResult.Field field) {
    return new Member(
        new Name(field.name()),
        Member.Type.valueOf(field.type()),
        field.optional() ? Member.Presence.OPTIONAL : Member.Presence.REQUIRED,
        field.socket().isPresent() ? List.of() : field.choices(),
        List.of(),
        Member.DataFileKind.RAW,
        false,
        field.names().map(WorkerBinding::localNames),
        field.rule().kinds().map(words -> words.stream().map(Name::new).toList()),
        field.rule().warn(),
        field.rule().aspects(), field.socket().map(WorkerBinding::identity));
  }

  /// Only the checked identity crosses the loader boundary. Declaration equality does not use
  /// the interface, which can be different in the worker.
  private static Socket<?> identity(SocketFacts facts) {
    return new Socket<>(facts.owner(), facts.name(), Object.class);
  }

  /// The captured scope and use as the API declares them.
  private static Member.LocalNames localNames(EditorResult.LocalNames names) {
    return new Member.LocalNames(
        new Name(names.scope()), Member.LocalNames.Use.valueOf(names.use().name()));
  }

  /// Rebuilds settings declarations and the blocks the binding captured.
  static SiteSettings settings(
      EditorResult.Metadata metadata,
      EditorResult.RegisteredLoad load,
      List<EditorResult.Setting> settings) {
    return settings(metadata, load, settings, null);
  }

  /// Shares fallback evidence across the solve's target and named elements.
  static SiteSettings settings(
      EditorResult.Metadata metadata,
      EditorResult.RegisteredLoad load,
      List<EditorResult.Setting> settings,
      @Nullable MemberDefaultObservations memberDefaults) {
    var components =
        load.fingerprints().keySet().stream()
            .map(id -> {
              var group =
                  metadata.groups().stream()
                      .filter(candidate -> candidate.component().equals(id))
                      .findFirst()
                      .map(WorkerBinding::settingsDeclaration);
              return new SiteSettings.Component(id, load.uses().contains(id), group);
            })
            .toList();
    var blocks = new TreeMap<String, Map<String, JsonValue>>(CodePointOrder.INSTANCE);
    settings.forEach(setting -> {
      var values = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
      setting.members().forEach((name, value) -> values.put(name, value.value()));
      blocks.put(setting.group(), values);
    });
    return memberDefaults == null
        ? new SiteSettings(components, blocks)
        : new SiteSettings(components, blocks, memberDefaults);
  }

  /// Restores the typed settings and their defaults for the authoring reader.
  private static SettingsDeclaration settingsDeclaration(EditorResult.Group group) {
    var declared =
        members(
            group.members(),
            group.optional(),
            group.choices(),
            group.fields(),
            group.presentation(),
            Map.of(),
            Map.of(),
            Map.of());
    var defaults =
        declared.stream()
            .flatMap(member -> {
              var facts = group.presentation().member(member.name().text()).facts();
              return Optional.ofNullable(facts.members().get("default")).stream()
                  .map(value -> settingDefault(member, value));
            })
            .toList();
    return new SettingsDeclaration(
        new Name(group.name()), declared, new MemberPresentation.Kind(defaults, List.of()));
  }

  /// Converts the captured default using the setting's declaration to distinguish strings.
  private static MemberPresentation.Declaration settingDefault(Member member, JsonValue value) {
    var facts = MemberPresentation.builder();
    switch (value) {
      case JsonInteger(long number) -> facts.defaultValue(number);
      case JsonString(String text) when member.type() == Member.Type.NUMBER -> {
        int slash = text.indexOf('/');
        long numerator = Long.parseLong(slash < 0 ? text : text.substring(0, slash));
        long denominator = slash < 0 ? 1 : Long.parseLong(text.substring(slash + 1));
        facts.defaultValue(new Rational(numerator, denominator));
      }
      case JsonString(String word) -> facts.defaultValue(word);
      case JsonArray _, JsonBoolean _, JsonNull _, JsonObject _ ->
          throw new IllegalStateException("invalid captured setting default");
    }
    return new MemberPresentation.Declaration(member, facts.build(), List.of());
  }

  private static ByteBuffer bytes(EditorResult.Source source) {
    return ByteBuffer.wrap(source.bytes());
  }
}
