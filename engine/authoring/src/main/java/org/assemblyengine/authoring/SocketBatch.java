package org.assemblyengine.authoring;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.SocketFacts;
import org.assemblyengine.engine.solve.LockedComponent;
import org.assemblyengine.engine.solve.Sockets;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Offers;
import org.assemblyengine.extension.api.Socket;

/// The authoring half of a registration. Only checked, value-only Engine facts cross this boundary.
final class SocketBatch {
  private final Sockets batch = new Sockets();

  /// Open in the registering part's name.
  <T> Offers<T> open(String component, Socket<T> socket) {
    return batch.open(component, socket);
  }

  /// Retain the implementation until all the openings are known.
  void offer(String component, Socket<?> socket, Name word, Object implementation) {
    batch.offer(component, socket, word, implementation);
  }

  /// The batch recorded the early access even when the part caught it.
  static boolean earlyRead(Throwable failure) {
    return failure instanceof Sockets.EarlyRead;
  }

  /// Validate the authoring declarations first. A bad declaration cannot cause a second, misleading
  /// mismatch. Publish only after both registrations agree.
  List<Finding> finish(
      List<LockedComponent> components,
      Map<String, ? extends ClassLoader> loaders,
      SocketFacts.Batch captured) {
    if (batch.isEmpty()) return List.of();
    var sources = new TreeMap<String, Sockets.Source>(CodePointOrder.INSTANCE);
    for (var component : components) {
      if (component.source().isEmpty()) {
        return List.of(
            new Finding.Named(
                Code.AUTHORING_PART,
                Cause.SOCKET_MISMATCH,
                new Place.WholeFile(component.path()),
                component.id(),
                FindingCells.NONE,
                "Rebuild the capture of " + component.id() + " to check its sockets."));
      }
      var source = component.source().orElseThrow();
      sources.put(
          component.id(),
          new Sockets.Source(
              component.id(),
              component.path(),
              source.requires(),
              component.authoring().map(LockedComponent.AuthoringPart::exports).orElse(List.of()),
              loaders.containsKey(component.id())
                  ? loaders.get(component.id())
                  : component.engine(),
              source.fingerprint(),
              source.version(),
              true));
    }
    var findings = batch.check(sources);
    if (!findings.isEmpty()) return findings;
    var engine = captured.openings().or(() -> rebuilt(components));
    if (engine.isEmpty()) {
      var owner = batch.facts().getFirst().owner();
      return List.of(
          mismatch(sources, owner, "Rebuild the capture of " + owner + " to check its sockets."));
    }
    compare(engine.orElseThrow(), sources, findings);
    if (findings.isEmpty()) batch.publish();
    return findings;
  }

  /// A retained registration already replayed its checked archives. Use that generation when the
  /// checkpoint predates socket facts. A bare archive read supplies no evidence of an opening.
  private static Optional<List<SocketFacts>> rebuilt(List<LockedComponent> components) {
    var facts = new ArrayList<SocketFacts>();
    for (var component : components) {
      if (component.sockets().openings().isEmpty()) return Optional.empty();
      facts.addAll(component.sockets().openings().orElseThrow());
    }
    return Optional.of(facts);
  }

  /// The batch supplies owner and name order. Only openings shared by both sides need agreement.
  private void compare(
      List<SocketFacts> engine, Map<String, Sockets.Source> sources, List<Finding> findings) {
    var openings = new TreeMap<String, SocketFacts>(CodePointOrder.INSTANCE);
    for (var socket : engine) openings.put(key(socket), socket);
    for (var tools : batch.facts()) {
      var lowerer = openings.get(key(tools));
      if (lowerer == null) continue;
      var words = new TreeSet<Name>(Comparator.comparing(Name::text, CodePointOrder.INSTANCE));
      words.addAll(lowerer.providers().keySet());
      words.addAll(tools.providers().keySet());
      for (var word : words) {
        String first = lowerer.providers().get(word);
        String second = tools.providers().get(word);
        if (Objects.equals(first, second)) continue;
        String provider = first == null ? Objects.requireNonNull(second) : first;
        if (!sources.containsKey(provider)) {
          findings.add(
              mismatch(
                  sources,
                  tools.owner(),
                  "The capture names an unknown socket provider "
                      + provider
                      + ". Rebuild the capture of "
                      + tools.owner()
                      + "."));
          continue;
        }
        String subject =
            provider
                + " offers "
                + word.text()
                + " to "
                + tools.owner()
                + "'s "
                + tools.name().text()
                + " socket";
        String detail;
        if (first == null) {
          detail = subject + " in its authoring part, but not in the Engine.";
        } else if (second == null) {
          detail = subject + " in the Engine, but not in its authoring part.";
        } else {
          detail = subject + " in the Engine, but " + second + " offers it in its authoring part.";
        }
        findings.add(
            mismatch(
                sources,
                provider,
                detail
                    + " Add the corresponding offer or remove the first one. "
                    + "Update "
                    + provider
                    + " and lock the corrected jar, or remove "
                    + provider
                    + "."));
      }
    }
  }

  /// A component id cannot contain the separator.
  private static String key(SocketFacts socket) {
    return socket.owner() + ":" + socket.name().text();
  }

  /// Place the refusal at the provider's jar even when it has no authoring entry.
  private static Finding mismatch(Map<String, Sockets.Source> sources, String id, String detail) {
    return new Finding.Named(
        Code.AUTHORING_PART,
        Cause.SOCKET_MISMATCH,
        new Place.WholeFile(Objects.requireNonNull(sources.get(id)).path()),
        id,
        FindingCells.NONE,
        detail);
  }
}
