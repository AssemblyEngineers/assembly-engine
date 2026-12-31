package org.assemblyengine.engine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// Assigns every member presentation case to exactly one runtime replay.
public final class MemberPresentationCases {
  private static final Path ROOT =
      Path.of(System.getProperty("assembly.fixtureRoot"), "member-presentation");
  private static final Map<String, Owner> OWNERS =
      Map.ofEntries(
          Map.entry("attachments", Owner.REGISTRATION),
          Map.entry("condition-registration", Owner.REGISTRATION),
          Map.entry("defaults", Owner.REGISTRATION),
          Map.entry("footprint-registration", Owner.REGISTRATION),
          Map.entry("order", Owner.REGISTRATION),
          Map.entry("text", Owner.REGISTRATION),
          Map.entry("condition-neutrality", Owner.LOWERING),
          Map.entry("lowering", Owner.LOWERING),
          Map.entry("checkpoint", Owner.LSP),
          Map.entry("completion", Owner.LSP),
          Map.entry("condition-inspector", Owner.LSP),
          Map.entry("editor", Owner.LSP),
          Map.entry("footprint", Owner.LSP),
          Map.entry("kernel", Owner.LSP),
          Map.entry("unbound", Owner.LSP),
          Map.entry("wire", Owner.LSP));

  /// The runtime boundary that supplies the fixture's observations.
  public enum Owner {
    REGISTRATION,
    LOWERING,
    LSP
  }

  private MemberPresentationCases() {}

  /// The input files shared by several member presentation fixtures.
  public static Path base() {
    return ROOT.resolve("base");
  }

  /// Discovers the corpus before selecting cases; no directory may escape the replay.
  public static List<Path> discover(Owner owner) throws IOException {
    var remaining = new LinkedHashMap<>(OWNERS);
    var owned = new ArrayList<Path>();
    try (var children = Files.list(ROOT)) {
      for (Path directory : children.filter(Files::isDirectory).sorted().toList()) {
        String name = directory.getFileName().toString();
        if (name.equals("base")) continue;
        Owner assigned = remaining.remove(name);
        if (assigned == null)
          throw new AssertionError("No runtime replay for member presentation case " + name);
        if (assigned == owner) owned.add(directory);
      }
    }

    if (owned.isEmpty()) throw new AssertionError("No member presentation cases for " + owner);
    if (!remaining.isEmpty())
      throw new AssertionError(
          "Missing member presentation cases: " + remaining.keySet().stream().sorted().toList());
    return List.copyOf(owned);
  }
}
