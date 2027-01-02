package org.assemblyengine.engine.solve;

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
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.SocketFacts;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Offers;
import org.assemblyengine.extension.api.Socket;
import org.jspecify.annotations.Nullable;

/// One load's declarations. Identity excludes the type so a disagreement cannot create a second
/// socket. Only the immutable handover, never this batch, belongs to the opener's view.
public final class Sockets {
  /// The checked authority for one side of registration, independent of class loader reach.
  public record Source(
      String component,
      String path,
      List<String> requires,
      List<String> exports,
      ClassLoader loader,
      Fingerprint fingerprint,
      Optional<String> version,
      boolean authoring) {
    /// Keep the declaration's direct authority independent of later changes.
    public Source {
      requires = List.copyOf(requires);
      exports = List.copyOf(exports);
    }
  }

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

  /// Start one unpublished batch for this registration.
  public Sockets() {}

  private Batch batch(Socket<?> socket) {
    return batches.computeIfAbsent(new Id(socket.component(), socket.name()), Batch::new);
  }

  /// Keep the opener's view unpublished until the complete batch succeeds.
  public <T> Offers<T> open(String component, Socket<T> socket) {
    var view = new View<>(socket.type());
    batch(socket).openings.add(new Opening(component, view));
    return view;
  }

  /// Retain all candidates until the owner and every competing offer are known.
  public void offer(String component, Socket<?> socket, Name word, Object implementation) {
    batch(socket)
        .offers
        .computeIfAbsent(word, _ -> new ArrayList<>())
        .add(new Offer(component, socket.type(), implementation));
  }

  /// No part declared a socket or an offer.
  public boolean isEmpty() {
    return batches.isEmpty();
  }

  /// Check every socket before exposing even the first one's words.
  public List<Finding> check(Map<String, Source> sources) {
    var findings = new ArrayList<Finding>();
    batches.values().forEach(batch -> batch.check(sources, findings));
    return findings;
  }

  /// Read only after validation and before discarding the batch.
  public List<SocketFacts> facts() {
    return batches.values().stream().map(Batch::facts).toList();
  }

  /// Resolve words only after the batch's providers have been checked.
  public List<String> words(Member member) {
    return member.choiceSocket().map(socket -> {
      var batch = batches.get(new Id(socket.component(), socket.name()));
      return batch == null ? List.<String>of() : batch.entries.keySet().stream().map(Name::text).toList();
    }).orElseGet(member::choices);
  }

  /// A choice declaration needs its own authority, even when its interface is visible through
  /// another dependency. Only an explicit selection can use an unrelated provider.
  public Optional<Finding> choice(Source jar, Member member, Optional<MemberPresentation> facts) {
    if (member.choiceSocket().isEmpty()) return Optional.empty();
    var socket = member.choiceSocket().orElseThrow();
    var id = new Id(socket.component(), socket.name());
    var batch = batches.get(id);
    var subject = jar.component() + " declares " + member.name().text() + " from " + id.description();
    if (!jar.component().equals(id.owner()) && !jar.requires().contains(id.owner())) {
      return Optional.of(choiceProblem(jar, id, Cause.SOCKET_REQUIREMENT,
          subject + ". Require " + id.owner() + " directly."));
    }
    if (batch == null || batch.openings.isEmpty()) {
      return Optional.of(choiceProblem(jar, id, Cause.SOCKET_MISSING,
          subject + ", but the socket is unopened. Check the socket name and owner."));
    }
    if (batch.openings.getFirst().view().type != socket.type()) {
      return Optional.of(choiceProblem(jar, id, Cause.SOCKET_TYPE,
          subject + " with a different interface. Use the interface exported by " + id.owner() + "."));
    }
    if (facts.flatMap(MemberPresentation::defaultValue).orElse(null)
        instanceof MemberPresentation.ChoiceValue(String word)) {
      return defaultProblem(jar, batch, word);
    }
    return Optional.empty();
  }

  private static Optional<Finding> defaultProblem(Source jar, Batch batch, String word) {
    var subject = jar.component() + " defaults to " + word + " in " + batch.id.description();
    var entry = batch.entries.entrySet().stream()
        .filter(offer -> offer.getKey().text().equals(word)).findFirst();
    if (entry.isEmpty()) {
      return Optional.of(choiceProblem(jar, batch.id, Cause.SOCKET_WORD,
          subject + ", but no component offers it. Choose an offered word or remove the default."));
    }
    var provider = entry.orElseThrow().getValue().provider();
    if (provider.equals(jar.component()) || jar.requires().contains(provider)) return Optional.empty();
    return Optional.of(choiceProblem(jar, batch.id, Cause.SOCKET_REQUIREMENT,
        subject + ". Require its provider " + provider + " directly or remove the default."));
  }

  private static Finding choiceProblem(Source jar, Id id, Cause cause, String detail) {
    return new Finding.Named(Code.REGISTRATION, cause, new Place.WholeFile(jar.path()),
        id.label(), FindingCells.NONE, detail);
  }

  /// Called only after all registration and site checks have passed.
  public void publish() {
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
  public static final class EarlyRead extends IllegalStateException {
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

    SocketFacts facts() {
      var providers = new TreeMap<Name, String>(WORDS);
      entries.forEach((word, entry) -> providers.put(word, entry.provider()));
      return new SocketFacts(id.owner(), id.name(), providers);
    }

    /// Resolve the owner's declaration before checking the providers in word order.
    void check(Map<String, Source> held, List<Finding> findings) {
      var owners = new ArrayList<Class<?>>();
      for (var opening : openings) {
        String component = opening.component();
        var jar = known(held, component);
        if (opening.view().early) {
          findings.add(
              problem(
                  jar,
                  Cause.SOCKET_EARLY,
                  component
                      + " reads "
                      + id.name().text()
                      + " before registration is complete. "
                      + (jar.authoring()
                          ? "Read the offers when a tool or solver runs."
                          : "Read the offers when lowering an element.")));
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
      var type = declaration(owners, held, findings);
      if (type == null && !owners.isEmpty()) return;
      for (var word : offers.entrySet()) {
        checkWord(word.getKey(), word.getValue(), type, held, findings);
      }
    }

    /// Only the owner's loader and exported packages can establish the interface.
    private @Nullable Class<?> declaration(
        List<Class<?>> owners, Map<String, Source> held, List<Finding> findings) {
      if (owners.isEmpty()) return null;
      var jar = known(held, id.owner());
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
          || !jar.loader().equals(type.getClassLoader())
          || !jar.exports().contains(type.getPackageName())) {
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
        Map<String, Source> held,
        List<Finding> findings) {
      var accepted = new ArrayList<Offer>();
      for (var offer : declarations) {
        var jar = known(held, offer.component());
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
            problem(
                known(held, providers.first()),
                Cause.SOCKET_WORD,
                id.name().text(),
                message + ". Give the offers different words or remove one."));
        return;
      }
      var offer = accepted.getFirst();
      var jar = known(held, offer.component());
      String attribution =
          offer.component()
              + " failed while providing "
              + word.text()
              + " to "
              + id.description()
              + ".";
      Object proxy;
      try {
        proxy =
            Guarded.offered(
                offer.type(),
                offer.implementation(),
                attribution,
                jar.authoring() ? jar.loader() : null);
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
      entries.put(word, new Entry(offer.component(), jar.fingerprint(), jar.version(), proxy));
    }

    /// Direct requirements grant permission. Class loader reach alone does not.
    private boolean valid(
        Source jar, Name word, Offer offer, @Nullable Class<?> type, List<Finding> findings) {
      String provider = offer.component();
      String subject = provider + " offers " + word.text();
      if (!provider.equals(id.owner()) && !jar.requires().contains(id.owner())) {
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

    /// Only a registered component can record an opening or an offer.
    private static Source known(Map<String, Source> held, String component) {
      var source = held.get(component);
      if (source == null) throw new EngineFault("component-known", component);
      return source;
    }

    /// Place the problem at the jar that made the declaration.
    private Finding problem(Source jar, Cause cause, String detail) {
      return problem(jar, cause, id.label(), detail);
    }

    /// Engine findings name the socket, authoring findings name the component.
    private Finding problem(Source jar, Cause cause, String name, String detail) {
      return new Finding.Named(
          jar.authoring() ? Code.AUTHORING_PART : Code.REGISTRATION,
          cause,
          new Place.WholeFile(jar.path()),
          jar.authoring() ? jar.component() : name,
          FindingCells.NONE,
          detail);
    }
  }
}
