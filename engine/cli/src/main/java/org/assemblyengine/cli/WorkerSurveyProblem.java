package org.assemblyengine.cli;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.authoring.OfferedSurvey;
import org.assemblyengine.authoring.SiteSettings;
import org.assemblyengine.authoring.SurveySettings;
import org.assemblyengine.authoring.api.SnapshotWorld;
import org.assemblyengine.authoring.api.SurveyProblem;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.BlockDefaultObservations;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.serve.SurveyParams;

/// The inputs of one survey, from a retained capture. Nothing read through it is recorded.
final class WorkerSurveyProblem implements SurveyProblem {
  private final Path site;
  private final List<Box> boxes;
  private final RecordValue settings;
  private final SnapshotWorld world;
  private final BlockDefaultObservations blockDefaults;
  private final CapturedWorld captured;
  private final Box bounds;
  private final List<Box> protections;
  private final SiteSettings siteSettings;
  private final Set<String> names;
  private final Set<String> open;

  /// Holds what one survey reads.
  ///
  /// @param capture a capture that [WorkerSolve#validate] accepted
  /// @param params parameters whose settings the survey accepts
  /// @param open the paths of the documents open when the job started
  WorkerSurveyProblem(
      Path site,
      WorkerSolve.Capture capture,
      OfferedSurvey survey,
      SurveyParams params,
      Set<String> open) {
    var binding = capture.binding();
    var constraints = binding.facts().authoring().orElseThrow().constraints().orElseThrow();
    var byName = new TreeMap<String, EditorResult.Box>(CodePointOrder.INSTANCE);
    byName.putAll(constraints.protections());

    this.site = site;
    this.boxes = params.boxes().stream().map(WorkerProblem::box).toList();
    this.settings = SurveySettings.record(survey, params.settings());
    this.captured = capture.inputs().world();
    this.world = new WorkerSnapshot(captured, WorkerSnapshot.Reads.UNRECORDED);
    this.blockDefaults = new BlockDefaultObservations(captured);
    this.bounds = WorkerProblem.box(constraints.bounds());
    this.protections = byName.values().stream().map(WorkerProblem::box).toList();
    this.siteSettings =
        WorkerBinding.settings(
            binding.metadata().orElseThrow(),
            binding.facts().load().orElseThrow(),
            binding.facts().settings());
    this.names = Engine.blockNames(binding.sources());
    this.open = Set.copyOf(open);
  }

  @Override
  public List<Box> boxes() {
    return boxes;
  }

  @Override
  public RecordValue settings() {
    return settings;
  }

  @Override
  public SnapshotWorld world() {
    return world;
  }

  @Override
  public Optional<BlockState> defaultBlockState(String block) {
    return blockDefaults
        .observe(block)
        .map(state -> new BlockState(state.block(), state.properties()));
  }

  @Override
  public boolean kitTakes(BlockState state) {
    Objects.requireNonNull(state, "a kit needs a block state");
    return captured
        .kitBlocks()
        .orElseThrow(() -> new IllegalStateException("No stored block registry"))
        .takes(state);
  }

  @Override
  public Box bounds() {
    return bounds;
  }

  @Override
  public List<Box> protections() {
    return protections;
  }

  @Override
  public Setting setting(Name group, Name setting) {
    return siteSettings.setting(group, setting);
  }

  @Override
  public boolean hasElement(Name name) {
    return names.contains(name.text());
  }

  @Override
  public boolean hasDataFile(String path) {
    // Joined to `data/`, a null would be asked about as a file of that name.
    Objects.requireNonNull(path, "a data file needs its path");
    try {
      return Engine.hasDataFile(site, open, path);
    } catch (IOException unreadable) {
      throw new UncheckedIOException(unreadable);
    }
  }
}
