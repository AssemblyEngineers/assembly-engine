package org.assemblyengine.workspace;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.DesignRecipe;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.Bound;
import org.assemblyengine.engine.editor.EditorResult.Element;
import org.assemblyengine.engine.editor.EditorResult.Input;
import org.assemblyengine.engine.editor.EditorResult.Metadata;
import org.assemblyengine.engine.editor.EditorResult.Setting;
import org.assemblyengine.engine.editor.EditorResult.Source;
import org.jspecify.annotations.Nullable;

/// An immutable binding checkpoint and the versions of the buffers that produced it.
public record BoundSnapshot(
    String id,
    Map<String, Integer> versions,
    Map<String, Source> sources,
    List<Entry> elements,
    Optional<Integer> compile,
    Optional<Metadata> metadata,
    List<Setting> settings,
    Optional<List<Input>> inputs,
    Availability availability,
    Optional<EditorResult.RegisteredLoad> registeredLoad,
    Optional<EditorResult.AuthoringCapture> authoring,
    Optional<EditorResult.Blocking> blocking) {
  /// Copies the checkpoint's collections.
  public BoundSnapshot {
    versions = Map.copyOf(versions);
    sources = Map.copyOf(sources);
    elements = List.copyOf(elements);
    settings = List.copyOf(settings);
    inputs = inputs.map(List::copyOf);
    if (registeredLoad.isPresent()) {
      List<Input> captured =
          inputs.orElseThrow(
              () -> new IllegalArgumentException("registered load needs captured inputs"));
      EditorResult.RegisteredLoad load = registeredLoad.orElseThrow();
      Optional<byte[]> lock = load.lockBytes();
      Optional<String> lockDigest = lock.map(bytes -> Fingerprint.of(bytes).digits());
      String lockPath = sources.containsKey("world.ae") ? "world.lock" : "ae.lock";
      if (captured.stream()
          .noneMatch(input ->
              input.kind().equals("lock")
                  && input.path().equals(lockPath)
                  && input.digest().equals(lockDigest))) {
        throw new IllegalArgumentException("registered load does not match captured lock");
      }
      for (String fingerprint : registeredLoad.orElseThrow().fingerprints().values()) {
        String digest = fingerprint.substring("sha256:".length());
        String store = sources.containsKey("world.ae") ? ".ae-world" : ".ae";
        String path = store + "/components/" + digest + ".jar";
        if (captured.stream()
            .noneMatch(input ->
                input.kind().equals("jar")
                    && input.path().equals(path)
                    && input.digest().equals(Optional.of(digest)))) {
          throw new IllegalArgumentException("registered load does not match captured jars");
        }
      }
      load.jars().ifPresent(jars -> checkJars(captured, load, jars));
    }
    if (authoring.isPresent()) {
      List<Input> captured =
          inputs.orElseThrow(() -> new IllegalArgumentException("authoring capture needs inputs"));
      authoring
          .orElseThrow()
          .data()
          .forEach((path, bytes) -> {
            String digest = Fingerprint.of(bytes.bytes()).digits();
            if (captured.stream()
                .noneMatch(input ->
                    input.kind().equals("data")
                        && input.path().equals(path)
                        && input.digest().equals(Optional.of(digest)))) {
              throw new IllegalArgumentException("authoring data does not match captured input");
            }
          });
      authoring
          .orElseThrow()
          .constraints()
          .flatMap(EditorResult.SiteConstraints::world)
          .ifPresent(world -> checkWorld(captured, world));
      authoring
          .orElseThrow()
          .constraints()
          .flatMap(EditorResult.SiteConstraints::registry)
          .ifPresent(registry -> checkRegistry(captured, registry));
    }
  }

  /// A retained registry selection must match the binding's captured input.
  private static void checkRegistry(List<Input> captured, EditorResult.RegistrySelection registry) {
    List<Input> inputs =
        captured.stream().filter(input -> input.kind().equals("registry")).toList();
    switch (registry) {
      case EditorResult.RegistrySelection.Absent _ -> {
        if (!inputs.isEmpty()) throw new IllegalArgumentException("absent registry has an input");
      }
      case EditorResult.RegistrySelection.Selected selected -> {
        String digest = Fingerprint.of(selected.bytes().bytes()).digits();
        if (inputs.size() != 1
            || !inputs.getFirst().path().equals(selected.path())
            || !inputs.getFirst().digest().equals(Optional.of(digest)))
          throw new IllegalArgumentException("registry capture does not match input");
      }
    }
  }

  /// Checked jar bytes must match the captured inputs and every locked component fingerprint.
  private static void checkJars(
      List<Input> inputs, EditorResult.RegisteredLoad load, Map<String, Source> jars) {
    Set<String> digests =
        jars.entrySet().stream()
            .map(entry -> {
              String digest = Fingerprint.of(entry.getValue().bytes()).digits();
              boolean matches =
                  inputs.stream()
                      .anyMatch(input ->
                          input.kind().equals("jar")
                              && input.path().equals(entry.getKey())
                              && input.digest().equals(Optional.of(digest)));
              if (!matches) throw new IllegalArgumentException("jar capture does not match input");
              return "sha256:" + digest;
            })
            .collect(Collectors.toCollection(TreeSet::new));
    if (!digests.equals(Set.copyOf(load.fingerprints().values())))
      throw new IllegalArgumentException("jar capture does not match registered load");
  }

  /// A retained selection must agree with the binding's selected input and checked snapshot bytes.
  private static void checkWorld(List<Input> captured, EditorResult.WorldSelection world) {
    List<Input> snapshots =
        captured.stream().filter(input -> input.kind().equals("snapshot")).toList();
    switch (world) {
      case EditorResult.WorldSelection.Absent _ -> {
        if (!snapshots.isEmpty())
          throw new IllegalArgumentException("absent world has a snapshot input");
      }
      case EditorResult.WorldSelection.Selected selected -> {
        Source source = selected.files().get(selected.path());
        if (source == null
            || snapshots.size() != 1
            || !snapshots.getFirst().path().equals(selected.path())
            || !snapshots
                .getFirst()
                .digest()
                .equals(Optional.of(Fingerprint.of(source.bytes()).digits()))
            || !Engine.validCapturedSnapshot(selected.path(), selected.files()))
          throw new IllegalArgumentException("world capture does not match snapshot input");
      }
    }
  }

  /// A checkpoint that did not retain what its compile found.
  public BoundSnapshot(
      String id,
      Map<String, Integer> versions,
      Map<String, Source> sources,
      List<Entry> elements,
      Optional<Integer> compile,
      Optional<Metadata> metadata,
      List<Setting> settings,
      Optional<List<Input>> inputs,
      Availability availability,
      Optional<EditorResult.RegisteredLoad> registeredLoad,
      Optional<EditorResult.AuthoringCapture> authoring) {
    this(
        id,
        versions,
        sources,
        elements,
        compile,
        metadata,
        settings,
        inputs,
        availability,
        registeredLoad,
        authoring,
        Optional.empty());
  }

  /// A checkpoint without captured authoring inputs.
  public BoundSnapshot(
      String id,
      Map<String, Integer> versions,
      Map<String, Source> sources,
      List<Entry> elements,
      Optional<Integer> compile,
      Optional<Metadata> metadata,
      List<Setting> settings,
      Optional<List<Input>> inputs,
      Availability availability,
      Optional<EditorResult.RegisteredLoad> registeredLoad) {
    this(
        id,
        versions,
        sources,
        elements,
        compile,
        metadata,
        settings,
        inputs,
        availability,
        registeredLoad,
        Optional.empty(),
        Optional.empty());
  }

  /// A checkpoint without a captured registered load.
  public BoundSnapshot(
      String id,
      Map<String, Integer> versions,
      Map<String, Source> sources,
      List<Entry> elements,
      Optional<Integer> compile,
      Optional<Metadata> metadata,
      List<Setting> settings,
      Optional<List<Input>> inputs,
      Availability availability) {
    this(
        id,
        versions,
        sources,
        elements,
        compile,
        metadata,
        settings,
        inputs,
        availability,
        Optional.empty(),
        Optional.empty(),
        Optional.empty());
  }

  /// A checkpoint without retained design availability.
  public BoundSnapshot(
      String id,
      Map<String, Integer> versions,
      Map<String, Source> sources,
      List<Entry> elements,
      Optional<Integer> compile,
      Optional<Metadata> metadata,
      List<Setting> settings,
      Optional<List<Input>> inputs) {
    this(
        id,
        versions,
        sources,
        elements,
        compile,
        metadata,
        settings,
        inputs,
        new Unknown(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty());
  }

  /// A checkpoint from an older process, which did not retain the binding number.
  public BoundSnapshot(
      String id, Map<String, Integer> versions, Map<String, Source> sources, List<Entry> elements) {
    this(
        id,
        versions,
        sources,
        elements,
        Optional.empty(),
        Optional.empty(),
        List.of(),
        Optional.empty());
  }

  /// Attaches the number assigned when the binding is handed on.
  BoundSnapshot numbered(int number) {
    return new BoundSnapshot(
        id,
        versions,
        sources,
        elements,
        Optional.of(number),
        metadata,
        settings,
        inputs,
        availability,
        registeredLoad,
        authoring,
        blocking);
  }

  /// Keeps what the binding compile found with the checkpoint, so that a later listing of the
  /// pending solves is of that compile even after another one fails to bind.
  BoundSnapshot reporting(EditorResult.Blocking found) {
    return new BoundSnapshot(
        id,
        versions,
        sources,
        elements,
        compile,
        metadata,
        settings,
        inputs,
        availability,
        registeredLoad,
        authoring,
        Optional.of(found));
  }

  /// Captures runs before any later compile can replace the retained checkpoint.
  static BoundSnapshot capture(
      Bound bound, Map<String, Integer> versions, Map<String, Source> sources, Metadata metadata) {
    return capture(bound, versions, sources, metadata, null);
  }

  /// Retains the findings in the same validated checkpoint as the inputs that produced them.
  static BoundSnapshot capture(
      Bound bound,
      Map<String, Integer> versions,
      Map<String, Source> sources,
      Metadata metadata,
      EditorResult.@Nullable Blocking blocking) {
    String id = SnapshotId.of(bound.inputs(), versions);
    List<Entry> elements = bound.elements().stream().map(Entry::of).toList();
    return new BoundSnapshot(
        id,
        versions,
        sources,
        elements,
        Optional.empty(),
        Optional.of(withCells(metadata)),
        bound.settings(),
        Optional.of(bound.inputs()),
        availability(bound),
        bound.registeredLoad(),
        bound.authoring(),
        Optional.ofNullable(blocking));
  }

  /// Whether the retained effective design bytes and versions match the captured input identity.
  public boolean hasCapturedIdentity() {
    if (inputs.isEmpty()) return false;
    List<Input> captured = inputs.orElseThrow();
    if (!id.equals(SnapshotId.of(captured, versions))) return false;
    List<Input> designs = captured.stream().filter(input -> input.kind().equals("design")).toList();
    if (designs.size() != sources.size()
        || designs.stream().map(Input::path).distinct().count() != sources.size()) return false;
    return designs.stream()
        .allMatch(input -> {
          Source source = sources.get(input.path());
          return source != null
              && input.digest().equals(Optional.of(Fingerprint.of(source.bytes()).digits()));
        });
  }

  /// The kernel's own element has a declaration alongside component kinds.
  private static Metadata withCells(Metadata metadata) {
    var members = new java.util.LinkedHashMap<String, String>();
    members.put("box", "BOX");
    members.put("block", "RESOURCE_ID");
    members.put("adopt", "CHOICE");
    members.put("properties", "PROPERTIES");
    var cells =
        new EditorResult.Kind(
            "kernel",
            "cells",
            members,
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of("adopt", "properties"),
            Map.of("adopt", List.of("in_place")),
            Map.of(),
            Optional.empty(),
            Map.of(),
            EditorResult.Presentation.CELLS);
    var kinds = new java.util.ArrayList<>(metadata.kinds());
    kinds.add(cells);
    return new Metadata(
        kinds,
        metadata.libraries(),
        metadata.blockIds(),
        metadata.groups(),
        metadata.blockStates(),
        metadata.libraryIds(),
        metadata.aspects(),
        metadata.kitNames(),
        metadata.sockets());
  }

  /// Captures a binding without declaration metadata.
  static BoundSnapshot capture(
      Bound bound, Map<String, Integer> versions, Map<String, Source> sources) {
    String id = SnapshotId.of(bound.inputs(), versions);
    List<Entry> elements = bound.elements().stream().map(Entry::of).toList();
    return new BoundSnapshot(
        id,
        versions,
        sources,
        elements,
        Optional.empty(),
        Optional.empty(),
        bound.settings(),
        Optional.of(bound.inputs()),
        availability(bound),
        bound.registeredLoad(),
        bound.authoring());
  }

  /// Keeps a missing recipe distinct from a refused lowering.
  private static Availability availability(Bound bound) {
    if (bound.design().isEmpty()) {
      return new Unlowered();
    }
    return bound.recipe().<Availability>map(Ready::new).orElseGet(Unknown::new);
  }

  /// Whether a checkpoint retained a design recipe.
  public sealed interface Availability permits Unknown, Unlowered, Ready {}

  /// The checkpoint does not establish design availability.
  public record Unknown() implements Availability {}

  /// Lowering did not produce a design.
  public record Unlowered() implements Availability {}

  /// A captured recipe can reproduce the composed design.
  public record Ready(DesignRecipe recipe) implements Availability {}

  /// Finds an element by its source identity in this checkpoint.
  Optional<Entry> find(Place.Position start) {
    return elements.stream().filter(entry -> entry.element().start().equals(start)).findFirst();
  }

  /// An element and its runs, absent when lowering was refused.
  public record Entry(Element element, Optional<List<CellRuns.Run>> runs) {
    public Entry {
      runs = runs.map(List::copyOf);
    }

    private static Entry of(Element element) {
      return new Entry(element, element.cells().map(CellRuns::of));
    }
  }
}
