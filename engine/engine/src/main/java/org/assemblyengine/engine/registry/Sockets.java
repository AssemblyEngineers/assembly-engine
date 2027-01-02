package org.assemblyengine.engine.registry;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.registry.isolation.ComponentClassLoader;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Offers;
import org.assemblyengine.extension.api.Socket;
import org.jspecify.annotations.Nullable;

/// One load's declarations. Identity excludes the type so a disagreement cannot create a second
/// socket. Only the immutable handover, never this batch, belongs to the opener's view.
final class Sockets {
  /// Two owners can use the same local name.
  private record Id(String owner, Name name) {
    String label() {
      return owner + "." + name.text();
    }

    String description() {
      return owner + "'s " + name.text() + " socket";
    }
  }

  private static final Comparator<Id> IDS =
      Comparator.comparing(Id::owner, CodePointOrder.INSTANCE)
          .thenComparing(id -> id.name().text(), CodePointOrder.INSTANCE);
  private static final Comparator<Name> WORDS =
      Comparator.comparing(Name::text, CodePointOrder.INSTANCE);

  private final Map<Id, Batch> batches = new TreeMap<>(IDS);

  private Batch batch(Socket<?> socket) {
    return batches.computeIfAbsent(new Id(socket.component(), socket.name()), Batch::new);
  }

  <T> Offers<T> open(String component, Socket<T> socket) {
    var view = new View<>(socket.type());
    batch(socket).openings.add(new Opening(component, view));
    return view;
  }

  /// Retain all candidates until the owner and every competing offer are known.
  void offer(String component, Socket<?> socket, Name word, Object implementation) {
    batch(socket)
        .offers
        .computeIfAbsent(word, _ -> new ArrayList<>())
        .add(new Offer(component, socket.type(), implementation));
  }

  boolean isEmpty() {
    return batches.isEmpty();
  }

  /// Check every socket before exposing even the first one's words.
  List<Finding> check(
      Map<String, Jar.Held> held,
      Map<String, ComponentClassLoader> loaders,
      Map<String, Fingerprint> fingerprints) {
    var findings = new ArrayList<Finding>();
    batches.values().forEach(batch -> batch.check(held, loaders, fingerprints, findings));
    return findings;
  }

  /// Called only after all registration and site checks have passed.
  void publish() {
    for (var batch : batches.values()) {
      var published = new Published(List.copyOf(batch.entries.keySet()), Map.copyOf(batch.entries));
      batch.openings.getFirst().view().published = published;
    }
    batches.clear();
  }

  /// An opening also retains the view that the component received.
  private record Opening(String component, View<?> view) {}

  /// The declared type and the actual value are checked independently.
  private record Offer(String component, Class<?> type, Object implementation) {}

  /// Keep the locked archive identity even for a jar with no implementation version.
  private record Entry(
      String provider, Fingerprint fingerprint, Optional<String> version, Object implementation) {}

  /// The ordered list supplies iteration, the map supplies exact lookup.
  private record Published(List<Name> words, Map<Name, Entry> entries) {}

  /// The recorder catches only this exception. The view records the attempt before throwing so a
  /// component that catches it cannot make the load succeed.
  static final class EarlyRead extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    EarlyRead() {
      super("offers are available only after registration succeeds");
    }
  }

  /// A view outlives the registration batch but belongs to just one load.
  private static final class View<T> implements Offers<T> {
    private final Class<T> type;
    private boolean early;
    private volatile @Nullable Published published;

    View(Class<T> type) {
      this.type = type;
    }

    /// Record the attempt even if the component catches the exception.
    private Published read() {
      var ready = published;
      if (ready == null) {
        early = true;
        throw new EarlyRead();
      }
      return ready;
    }

    @Override
    public List<Name> words() {
      return read().words();
    }

    @Override
    public Optional<T> find(Name word) {
      Objects.requireNonNull(word, "a lookup needs a word");
      return Optional.ofNullable(read().entries().get(word))
          .map(entry -> type.cast(entry.implementation()));
    }
  }

  /// All declarations sharing one socket identity, in registration order within a word.
  private static final class Batch {
    private final Id id;
    private final List<Opening> openings = new ArrayList<>();
    private final Map<Name, List<Offer>> offers = new TreeMap<>(WORDS);
    private final Map<Name, Entry> entries = new TreeMap<>(WORDS);

    Batch(Id id) {
      this.id = id;
    }

    /// Resolve the owner's declaration before checking the providers in word order.
    void check(
        Map<String, Jar.Held> held,
        Map<String, ComponentClassLoader> loaders,
        Map<String, Fingerprint> fingerprints,
        List<Finding> findings) {
      var owners = new ArrayList<Class<?>>();
      for (var opening : openings) {
        String component = opening.component();
        var jar = ComponentRegistry.known(held, component);
        if (opening.view().early) {
          findings.add(
              problem(
                  jar,
                  Cause.SOCKET_EARLY,
                  component
                      + " reads "
                      + id.name().text()
                      + " before registration is complete. "
                      + "Read the offers when lowering an element."));
        }
        if (component.equals(id.owner())) {
          owners.add(opening.view().type);
        } else {
          findings.add(
              problem(
                  jar,
                  Cause.SOCKET_OWNER,
                  component
                      + " opened "
                      + id.description()
                      + ". Only "
                      + id.owner()
                      + " can open it. Open it in "
                      + id.owner()
                      + "."));
        }
      }
      var type = declaration(owners, held, loaders, findings);
      if (type == null && !owners.isEmpty()) return;
      for (var word : offers.entrySet()) {
        checkWord(word.getKey(), word.getValue(), type, held, fingerprints, findings);
      }
    }

    /// Only the owner's loader and exported packages can establish the interface.
    private @Nullable Class<?> declaration(
        List<Class<?>> owners,
        Map<String, Jar.Held> held,
        Map<String, ComponentClassLoader> loaders,
        List<Finding> findings) {
      if (owners.isEmpty()) return null;
      var jar = ComponentRegistry.known(held, id.owner());
      var type = owners.getFirst();
      if (owners.stream().anyMatch(other -> other != type)) {
        findings.add(
            problem(
                jar,
                Cause.SOCKET_TYPE,
                id.owner()
                    + " opens "
                    + id.name().text()
                    + " with different interfaces. "
                    + "Keep one declaration with one exported interface."));
      } else if (owners.size() > 1) {
        findings.add(
            problem(
                jar,
                Cause.SOCKET_DUPLICATE,
                id.owner() + " opens " + id.name().text() + " twice. Keep one declaration."));
      } else if (!type.isInterface()
          || !Modifier.isPublic(type.getModifiers())
          || type.isSealed()
          || type.getClassLoader() != ComponentRegistry.known(loaders, id.owner())
          || !jar.descriptor().exports().contains(type.getPackageName())) {
        findings.add(
            problem(
                jar,
                Cause.SOCKET_TYPE,
                id.owner()
                    + " opens "
                    + id.name().text()
                    + " with "
                    + type.getName()
                    + ". Use a public, non-sealed interface defined and exported by "
                    + id.owner()
                    + "."));
      } else {
        return type;
      }
      return null;
    }

    /// Refuse competing valid offers together. A single valid offer gets a guarded proxy.
    private void checkWord(
        Name word,
        List<Offer> declarations,
        @Nullable Class<?> type,
        Map<String, Jar.Held> held,
        Map<String, Fingerprint> fingerprints,
        List<Finding> findings) {
      var accepted = new ArrayList<Offer>();
      for (var offer : declarations) {
        var jar = ComponentRegistry.known(held, offer.component());
        if (valid(jar, word, offer, type, findings)) accepted.add(offer);
      }
      if (accepted.isEmpty()) return;
      if (accepted.size() > 1) {
        var providers = new TreeSet<String>(CodePointOrder.INSTANCE);
        accepted.forEach(offer -> providers.add(offer.component()));
        String target =
            providers.size() == 1 && providers.contains(id.owner())
                ? "its " + id.name().text() + " socket"
                : id.description();
        String message =
            providers.size() == 1
                ? providers.first() + " offers " + word.text() + " twice to " + target
                : String.join(", ", providers) + " offer " + word.text() + " to " + target;
        findings.add(
            new Finding.Named(
                Code.REGISTRATION,
                Cause.SOCKET_WORD,
                new Place.WholeFile(ComponentRegistry.known(held, providers.first()).path()),
                id.name().text(),
                FindingCells.NONE,
                message + ". Give the offers different words or remove one."));
        return;
      }
      var offer = accepted.getFirst();
      var jar = ComponentRegistry.known(held, offer.component());
      String attribution =
          offer.component()
              + " failed while providing "
              + word.text()
              + " to "
              + id.description()
              + ".";
      Object proxy;
      try {
        proxy = Guarded.offered(offer.type(), offer.implementation(), attribution);
      } catch (LinkageError _) {
        // The proxy resolves the owner's method signatures, including checked exceptions.
        findings.add(
            problem(
                ComponentRegistry.known(held, id.owner()),
                Cause.SOCKET_TYPE,
                offer.component()
                    + " offers "
                    + word.text()
                    + " to "
                    + id.description()
                    + " through "
                    + offer.type().getName()
                    + ", but the owner cannot link that interface for the proxy. "
                    + "Make every type in its method signatures available to "
                    + id.owner()
                    + " and lock the corrected jar."));
        return;
      } catch (IllegalArgumentException _) {
        findings.add(
            problem(
                jar,
                Cause.SOCKET_TYPE,
                offer.component()
                    + " offers "
                    + word.text()
                    + " to "
                    + id.description()
                    + " through "
                    + offer.type().getName()
                    + ". Export an interface whose methods can be proxied by the owner."));
        return;
      }
      entries.put(
          word,
          new Entry(
              offer.component(),
              ComponentRegistry.known(fingerprints, offer.component()),
              jar.compatibility().release(),
              proxy));
    }

    /// Direct requirements grant permission. Class loader reach alone does not.
    private boolean valid(
        Jar.Held jar, Name word, Offer offer, @Nullable Class<?> type, List<Finding> findings) {
      String provider = offer.component();
      String subject = provider + " offers " + word.text();
      if (!provider.equals(id.owner()) && !jar.descriptor().requires().contains(id.owner())) {
        findings.add(
            problem(
                jar,
                Cause.SOCKET_REQUIREMENT,
                subject
                    + " to "
                    + id.description()
                    + " but does not require "
                    + id.owner()
                    + " directly. Add "
                    + id.owner()
                    + " to requires or remove this offer."));
      } else if (type == null) {
        findings.add(
            problem(
                jar,
                Cause.SOCKET_MISSING,
                subject
                    + ", but "
                    + id.owner()
                    + " opens no socket named "
                    + id.name().text()
                    + ". Check the socket name and the installed version of "
                    + id.owner()
                    + "."));
      } else if (offer.type() != type || !type.isInstance(offer.implementation())) {
        findings.add(
            problem(
                jar,
                Cause.SOCKET_TYPE,
                subject
                    + " to "
                    + id.description()
                    + " with "
                    + (offer.type() != type ? "a different interface" : "an incompatible value")
                    + ". Use the exported interface "
                    + type.getName()
                    + " and an implementation of it."));
      } else {
        return true;
      }
      return false;
    }

    /// Place the problem at the jar that made the declaration.
    private Finding problem(Jar.Held jar, Cause cause, String detail) {
      return new Finding.Named(
          Code.REGISTRATION,
          cause,
          new Place.WholeFile(jar.path()),
          id.label(),
          FindingCells.NONE,
          detail);
    }
  }
}
