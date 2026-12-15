package org.assemblyengine.engine.plan.directory;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.plan.core.PlanCell;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;

/// The values a reader makes from a plan directory.
public final class PlanReading {
  private PlanReading() {}

  /// A verified whole plan. Its stage offsets are relative to the complete list of write units.
  ///
  /// @param planId the plan id, which names the directory
  /// @param dimension the dimension every cell is in
  /// @param origin the model and snapshot the plan was compiled from
  /// @param blocking whether the compile raised an error finding, so that apply refuses the plan
  /// @param cells the write, confirm and conflict cells and their owners
  /// @param declared the elements and roles declared by the manifest
  /// @param supports the supports of the whole plan and each stage
  /// @param staging what the plan's `stages.json` holds, empty for a plan made without `--stage`,
  ///   which has none
  /// @param releases the elements to retire from the index and the receipt they were released from
  /// @param metadata the immutable registry, input paths and views shared by all stages
  public record Accepted(
      String planId,
      String dimension,
      Origin origin,
      boolean blocking,
      Cells cells,
      Declared declared,
      Supports supports,
      Optional<Staging> staging,
      Releases releases,
      PlanMetadata metadata) {
    private static final Releases NO_RELEASES = new Releases(List.of(), 0);

    /// A stage carries the same registry and input set as its whole plan.
    public Accepted {
      Objects.requireNonNull(metadata);
    }

    /// Block identities listed in the plan's registry, by block id.
    public SortedMap<String, BlockFamily> families() {
      return metadata.families();
    }

    /// The data files covered by the model hash, relative to the site in code point order.
    public List<String> dataFiles() {
      return metadata.dataFiles();
    }

    /// The plan's declared views in code point order by name.
    public List<View> views() {
      return metadata.views();
    }

    /// Selects the request for an apply or its receipt. An absent stage number selects all cells
    /// only when the plan has no stages. This includes an index-only plan made with `--stage` whose
    /// stage list is empty.
    ///
    /// @return empty when the given stage number does not address a request of this plan
    /// @throws IllegalArgumentException when the stage number is negative
    public Optional<Request> request(OptionalInt stageNumber) {
      int count = staging.map(each -> each.stages().size()).orElse(0);
      if (stageNumber.isPresent()) {
        int index = stageNumber.getAsInt();
        return index < count ? Optional.of(stage(index)) : Optional.empty();
      }
      return count == 0
          ? Optional.of(
              new Request(
                  planId,
                  dimension,
                  origin,
                  declared,
                  metadata,
                  stageNumber,
                  cells,
                  supports.whole(),
                  releases))
          : Optional.empty();
    }

    /// Selects one stage's cells and external supports. Confirmations and releases travel with
    /// stage 0 so they are merged once, even across a resumed apply.
    ///
    /// @throws IllegalArgumentException when the plan has no such stage
    public Request stage(int index) {
      List<List<Cell>> units = stageUnits(index);
      List<Confirm> adopted = index == 0 ? cells.confirms() : List.of();
      return new Request(
          planId,
          dimension,
          origin,
          declared,
          metadata,
          OptionalInt.of(index),
          PlanCellLayout.stageCells(units, adopted, cells.owners(), cells.coOwners()),
          supports.stages().get(index),
          index == 0 ? releases : NO_RELEASES);
    }

    /// The write units of a stage. Resume can match past requests and track earlier writes without
    /// projecting their ownership again.
    ///
    /// @throws IllegalArgumentException when the plan has no such stage
    public List<List<Cell>> stageUnits(int index) {
      Staging stages =
          staging.orElseThrow(() -> new IllegalArgumentException(planId + " has no stages"));
      if (index < 0 || index >= stages.stages().size()) {
        throw new IllegalArgumentException(planId + " has no stage " + index);
      }
      return stages.offsets().units(cells.units(), index);
    }

    /// The view of the plan's `views.json` of a name, and none when it holds no view of that name
    /// or the plan has no `views.json`.
    public Optional<View> view(String name) {
      return views().stream().filter(view -> view.name().equals(name)).findFirst();
    }

    /// The blocks of the plan: each block id that the `from` or the `to` of a cell names, in code
    /// point order.
    public SortedSet<String> blocks() {
      return blocksOf(cells.units(), cells.confirms());
    }

    /// The block ids that the `expect` or the `write` of a cell of the units, or the `from` of a
    /// confirm cell, names.
    static SortedSet<String> blocksOf(List<List<Cell>> units, List<Confirm> confirms) {
      var blocks = new TreeSet<String>(CodePointOrder.INSTANCE);
      for (List<Cell> unit : units) {
        for (Cell cell : unit) {
          blocks.add(cell.expect().block());
          blocks.add(cell.write().block());
        }
      }

      for (Confirm confirm : confirms) {
        blocks.add(confirm.from().block());
      }

      return Collections.unmodifiableSortedSet(blocks);
    }
  }

  /// The cells, supports and releases for one apply request and its index merge. Plan identity,
  /// declarations and metadata are shared across requests. Only the whole plan can select a stage.
  ///
  /// @param stageNumber the zero-based stage number, or empty for an unstaged or index-only request
  public record Request(
      String planId,
      String dimension,
      Origin origin,
      Declared declared,
      PlanMetadata metadata,
      OptionalInt stageNumber,
      Cells cells,
      List<Position> supports,
      Releases releases) {
    /// Keeps the selected supports in their existing order.
    public Request {
      supports = List.copyOf(supports);
    }
  }

  /// The registry families, data file paths and views shared by a plan and its requests.
  public record PlanMetadata(
      SortedMap<String, BlockFamily> families, List<String> dataFiles, List<View> views) {
    /// Snapshots these collections before any stage can share them.
    public PlanMetadata {
      dataFiles = List.copyOf(dataFiles);
      views = List.copyOf(views);
      var sorted = new TreeMap<String, BlockFamily>(CodePointOrder.INSTANCE);
      sorted.putAll(families);
      families = Collections.unmodifiableSortedMap(sorted);
    }
  }

  /// Write units, confirm cells, conflict positions and owners of write or confirm cells.
  ///
  /// @param units transaction cells in write order, with the plan cell's `from` as `expect` and its
  ///   `to` as `write`
  /// @param confirms confirm cells in cell-file path order and then in each file's order
  /// @param conflicts conflict positions in cell-file path order and then in each file's order
  /// @param owners the owner of each cell that has one, by position
  /// @param coOwners the names of the elements that co-own a cell beside its owner, by position; a
  ///   cell with no co-owner has no entry
  public record Cells(
      List<List<Cell>> units,
      List<Confirm> confirms,
      List<Position> conflicts,
      Map<Position, PlanCell.Owner> owners,
      Map<Position, List<String>> coOwners) {
    /// Copies the cells, including each unit, and the owners and co-owners.
    public Cells {
      units = units.stream().map(List::copyOf).toList();
      confirms = List.copyOf(confirms);
      conflicts = List.copyOf(conflicts);
      owners = Map.copyOf(owners);
      coOwners = Map.copyOf(coOwners);
    }

    /// The scoped roles of write cells by position. Confirmations adopt cells in place and
    /// therefore do not establish scoped claims.
    public Map<Position, String> claims() {
      var adopted = new LinkedHashSet<Position>();
      confirms.forEach(confirm -> adopted.add(confirm.at()));

      var claims = new LinkedHashMap<Position, String>();
      owners.forEach((at, owner) -> {
        if (owner.role().scoped() && !adopted.contains(at)) {
          claims.put(at, owner.role().name());
        }
      });
      return Collections.unmodifiableMap(claims);
    }
  }

  /// Supports of the whole request and of each stage's request, in stage order.
  ///
  /// @param whole supports of write cells that are no write cell's position, once each, ascending
  ///   by y, then z, then x
  /// @param stages supports of each stage's request, empty for a plan without stages
  public record Supports(List<Position> whole, List<List<Position>> stages) {
    /// Copies the supports, including each stage.
    public Supports {
      whole = List.copyOf(whole);
      stages = stages.stream().map(List::copyOf).toList();
    }
  }

  /// The model hash and stored snapshot fingerprint the plan was compiled from.
  public record Origin(String model, String snapshot) {}

  /// The site elements and owner roles the manifest declares, in code point order.
  ///
  /// @param elements the elements' names
  /// @param roles each role by its name
  public record Declared(SortedSet<String> elements, SortedMap<String, PlanCell.Role> roles) {
    /// Copies both declarations in code point order.
    public Declared {
      var names = new TreeSet<String>(CodePointOrder.INSTANCE);
      names.addAll(elements);
      elements = Collections.unmodifiableSortedSet(names);

      var copy = new TreeMap<String, PlanCell.Role>(CodePointOrder.INSTANCE);
      copy.putAll(roles);
      roles = Collections.unmodifiableSortedMap(copy);
    }
  }

  /// Element names to retire, in code point order, and the receipt number they were released from.
  public record Releases(List<String> names, long through) {
    /// Copies the element names.
    public Releases {
      names = List.copyOf(names);
    }
  }

  /// A cell the plan adopts in place, which apply reads again before it writes anything.
  ///
  /// @param at the cell
  /// @param from the content the plan confirms the cell holds
  /// @param element the name of the element that adopts the cell
  public record Confirm(Position at, Content from, String element) {}

  /// A view a `view` block of the site declares, as `views.json` holds it.
  ///
  /// @param name the view's name, neither `top` nor `iso`
  /// @param look the direction `ae render` looks from, `top` or `iso`
  /// @param min the least corner of its box
  /// @param max the greatest corner of its box
  public record View(String name, String look, Position min, Position max) {}

  /// The stages a plan passes in turn.
  public enum Stage {
    /// The site has no directory of this plan.
    UNKNOWN,
    /// The directory holds a file a plan does not outside `reports/`, or a file outside it is not
    /// canonical JSON.
    FILES,
    /// A file under `reports/` is misnamed or is not a canonical JSON object.
    REPORTS,
    /// A fingerprint in the manifest does not match its file.
    FINGERPRINTS,
    /// The directory is not named by the manifest's plan id, or the plan id is not computed from
    /// the manifest.
    IDENTITY,
    /// A file does not match its schema, or the manifest's elements or releases are out of order or
    /// a release is an element of the site.
    SCHEMA,
    /// A cell is outside its file's chunk or out of order, an owner, a co-owner or a conflict's
    /// contender names an element the manifest does not list, an owner names a role it does not
    /// list, the manifest lists a role no owner names, the units do not hold each write cell once,
    /// or the stages do not add up to the units or one holds more than `max_cells` cells.
    CELLS;

    /// The cause kind of a finding that a command which reads plans raises when the reader refuses
    /// a plan at this stage, whichever command it is.
    public Cause cause() {
      return switch (this) {
        case UNKNOWN -> Cause.UNKNOWN;
        case FILES -> Cause.WRONG_FILES;
        case REPORTS -> Cause.INVALID_REPORTS;
        case FINGERPRINTS -> Cause.FINGERPRINT_MISMATCH;
        case IDENTITY -> Cause.MISNAMED;
        case SCHEMA -> Cause.INVALID_MEMBERS;
        case CELLS -> Cause.INVALID_CELLS;
      };
    }
  }
}
