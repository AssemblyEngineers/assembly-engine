package org.assemblyengine.workspace;

import java.util.Optional;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;

/// The stored snapshot and registry dump an editor session compiles against, where each choice came
/// from, and a generation that every accepted change advances.
///
/// The command line gives the starting selection, the client's initialization options may replace
/// either input, and the client may replace or clear either input later. The latest accepted choice
/// for an input wins. Nothing here picks a stored file on its own.
public final class EditorContext {
  private EditorContext() {}

  /// Where a selection came from.
  public enum Origin {
    COMMAND_LINE,
    INITIALIZATION,
    CLIENT
  }

  /// One input's selection: nothing, or a selector and where it came from.
  public sealed interface Slot {
    /// The selector, when one is chosen.
    default Optional<DigestPrefix> chosen() {
      return this instanceof Chosen chosen ? Optional.of(chosen.selector()) : Optional.empty();
    }
  }

  /// No stored file is selected for the input.
  public record Empty() implements Slot {}

  /// A selected stored file: its selector as accepted and where it came from.
  public record Chosen(DigestPrefix selector, Origin origin) implements Slot {}

  /// The current selection of both inputs and its generation.
  ///
  /// @param snapshot the snapshot slot
  /// @param registry the registry dump slot
  /// @param generation zero at startup, advanced by each accepted change
  public record Selection(Slot snapshot, Slot registry, int generation) {
    /// The engine's view of the selection.
    EditorInputs inputs() {
      return new EditorInputs(snapshot.chosen(), registry.chosen());
    }

    /// A selection with a request applied, advancing the generation only when a selector changed.
    public Selection with(Request request, Origin origin) {
      Slot nextSnapshot = request.snapshot().apply(snapshot, origin);
      Slot nextRegistry = request.registry().apply(registry, origin);
      boolean changed =
          !nextSnapshot.chosen().equals(snapshot.chosen())
              || !nextRegistry.chosen().equals(registry.chosen());
      return new Selection(nextSnapshot, nextRegistry, changed ? generation + 1 : generation);
    }

    /// The same selection at another generation.
    public Selection atGeneration(int value) {
      return new Selection(snapshot, registry, value);
    }
  }

  /// The selection given on the command line, at generation zero.
  public static Selection start(EditorInputs commandLine) {
    Slot snapshot =
        commandLine
            .snapshot()
            .<Slot>map(selector -> new Chosen(selector, Origin.COMMAND_LINE))
            .orElseGet(Empty::new);
    Slot registry =
        commandLine
            .registry()
            .<Slot>map(selector -> new Chosen(selector, Origin.COMMAND_LINE))
            .orElseGet(Empty::new);
    return new Selection(snapshot, registry, 0);
  }

  /// What a request asks of one input.
  public sealed interface Change {
    /// Applies the change to an input's current slot.
    Slot apply(Slot current, Origin origin);
  }

  /// The input keeps its slot.
  public record Keep() implements Change {
    @Override
    public Slot apply(Slot current, Origin origin) {
      return current;
    }
  }

  /// The input is cleared.
  public record Clear() implements Change {
    @Override
    public Slot apply(Slot current, Origin origin) {
      return new Empty();
    }
  }

  /// The input takes a selector.
  public record Select(DigestPrefix selector) implements Change {
    @Override
    public Slot apply(Slot current, Origin origin) {
      return new Chosen(selector, origin);
    }
  }

  /// A requested change of both inputs.
  public record Request(Change snapshot, Change registry) {
    /// Whether the request changes nothing at all.
    public boolean empty() {
      return snapshot instanceof Keep && registry instanceof Keep;
    }
  }
}
