package org.assemblyengine.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.DataFile;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolvedMember;
import org.assemblyengine.authoring.api.Solver;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.authoring.api.SurveyDeclaration;
import org.assemblyengine.authoring.api.SurveyProposal;
import org.assemblyengine.authoring.api.Surveyor;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.PartClasses;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Pins a job where the job cases of the fixtures do not reach: the outcome given whole, the data
/// file members a solution may name among several, a job that runs twice, and the summaries of a
/// throw.
class SolveJobTest {
  private static final Name ROUTE = new Name("route3");
  private static final Name SOLVED = new Name("solved");
  private static final Name PREVIEW = new Name("preview");
  private static final Box CELL = new Box(new Position(0, 0, 0), new Position(0, 0, 0));

  private static JobEnd run(Solver solver, List<Name> dataFiles) {
    return job(new ArrayList<>()).run(offered(solver), null, ROUTE, dataFiles);
  }

  private static OfferedSolver offered(Solver solver) {
    return new OfferedSolver(
        "fixture.roads",
        new SolverDeclaration(new Name("solve"), List.of(new Name("route")), solver));
  }

  private static SolveJob job(List<String> sent) {
    var loader =
        new PartClassLoader(
            "fixture.roads",
            new PartClasses.Read(new TreeMap<>()),
            SolveJobTest.class.getClassLoader());
    var catalog =
        new Catalog(
            List.of("fixture.roads"),
            List.of(),
            List.of(),
            List.of(),
            new TreeMap<>(Map.of("fixture.roads", loader)),
            new Calls());
    return new SolveJob(
        catalog,
        (done, total) -> sent.add(done + " " + (total.isPresent() ? total.getAsLong() : "-")));
  }

  @Test
  void aSolutionIsGivenWhole() {
    var solution =
        new Solution(
            PREVIEW,
            ByteBuffer.wrap(new byte[] {4, 2}),
            "solved twice",
            List.of(new Stop("steep", CELL)));

    var done =
        assertInstanceOf(
            JobEnd.Done.class, run((problem, job) -> solution, List.of(SOLVED, PREVIEW)));
    assertSame(solution, done.solution());
  }

  @Test
  void aStoppedSolveIsGivenWhole() {
    var stopped = new Stopped("no ground", List.of(new Stop("b", CELL), new Stop("a", CELL)));

    var given =
        assertInstanceOf(JobEnd.Stopped.class, run((problem, job) -> stopped, List.of(SOLVED)));
    assertSame(stopped, given.outcome());
  }

  @Test
  void aSolutionNamingAMemberThatIsNoDataFileMemberFailsAsAnIllegalArgumentWould() {
    Outcome outcome = new Solution(SOLVED, ByteBuffer.allocate(0), "", List.of());

    assertEquals(
        new JobEnd.Failed(
            "java.lang.IllegalArgumentException: solved is not a data file member of route3"),
        run((problem, job) -> outcome, List.of(PREVIEW)));
    assertInstanceOf(JobEnd.Done.class, run((problem, job) -> outcome, List.of(PREVIEW, SOLVED)));
  }

  @Test
  void anOtherMemberThatIsNoDataFileMemberFailsTheJobAsTheFirstDoes() {
    var other = new SolvedMember(PREVIEW, ByteBuffer.allocate(0));
    Outcome outcome =
        new Solution(
            SOLVED, ByteBuffer.allocate(0), "", List.of(), List.of(), List.of(), List.of(other));

    assertEquals(
        new JobEnd.Failed(
            "java.lang.IllegalArgumentException: preview is not a data file member of route3"),
        run((problem, job) -> outcome, List.of(SOLVED)));
    assertInstanceOf(JobEnd.Done.class, run((problem, job) -> outcome, List.of(PREVIEW, SOLVED)));
  }

  /// The solver's own order decides which of several unknown members the failure names.
  @Test
  void theFirstOfSeveralUnknownMembersIsTheOneNamed() {
    var other = new SolvedMember(new Name("unknown"), ByteBuffer.allocate(0));
    Outcome outcome =
        new Solution(
            PREVIEW, ByteBuffer.allocate(0), "", List.of(), List.of(), List.of(), List.of(other));

    assertEquals(
        new JobEnd.Failed(
            "java.lang.IllegalArgumentException: preview is not a data file member of route3"),
        run((problem, job) -> outcome, List.of(SOLVED)));
  }

  @Test
  void aThrowIsSummarizedByItsBinaryClassNameAndItsMessageWhenItHasOne() {
    assertEquals(
        "java.lang.IllegalStateException: no ground",
        SolveJob.summary(new IllegalStateException("no ground")));
    assertEquals("java.lang.IllegalStateException", SolveJob.summary(new IllegalStateException()));
    assertEquals(
        "java.lang.IllegalStateException: ", SolveJob.summary(new IllegalStateException("")));
    assertEquals(
        "org.assemblyengine.authoring.SolveJobTest$Nested: deep",
        SolveJob.summary(new Nested("deep")));
  }

  @Test
  void aTextThatIsNotUnicodeFailsTheJob() {
    String half = "half " + (char) 0xD83D;
    var stops = List.of(new Stop(half, CELL));
    var file = List.of(new DataFile("a", ByteBuffer.allocate(0)));
    List<Outcome> solved =
        List.of(
            new Solution(SOLVED, ByteBuffer.allocate(0), half, List.of()),
            new Solution(SOLVED, ByteBuffer.allocate(0), "", stops),
            new Stopped(half, List.of()),
            new Stopped("", stops));
    var failed =
        new JobEnd.Failed(
            "java.lang.IllegalArgumentException: a text of the report is not valid Unicode");

    for (Outcome outcome : solved) {
      assertEquals(failed, run((problem, job) -> outcome, List.of(SOLVED)));
    }
    assertEquals(
        failed, survey((problem, job) -> new SurveyProposal(file, List.of(), half, List.of())));
    assertEquals(failed, survey((problem, job) -> new SurveyProposal(file, List.of(), "", stops)));
    assertEquals(failed, survey((problem, job) -> new Stopped("", stops)));
    // A pair is one character, which both can hold.
    var whole = new Stopped("😀", List.of(new Stop("😀", CELL)));
    assertInstanceOf(JobEnd.Stopped.class, run((problem, job) -> whole, List.of()));
    assertEquals(
        "java.lang.IllegalStateException: its message is not valid Unicode",
        SolveJob.summary(new IllegalStateException(half)));
  }

  @Test
  void keepsWhatTheCallbackThrewAndNothingElse() {
    var broken = new IllegalStateException("broken");
    var failing = job(new ArrayList<>());
    assertEquals(Optional.empty(), failing.thrown());
    failing.run(
        offered((problem, job) -> {
          throw broken;
        }),
        null,
        ROUTE,
        List.of());
    assertSame(broken, failing.thrown().orElseThrow());

    var surveying = job(new ArrayList<>());
    surveying.run(
        offeredSurvey((problem, job) -> {
          throw broken;
        }),
        null);
    assertSame(broken, surveying.thrown().orElseThrow());

    // It failed, but for what it returned.
    var empty = job(new ArrayList<>());
    assertInstanceOf(
        JobEnd.Failed.class, empty.run(offered((problem, job) -> null), null, ROUTE, List.of()));
    assertEquals(Optional.empty(), empty.thrown());
  }

  /// A throwable whose binary name differs from its canonical name.
  static final class Nested extends RuntimeException {
    private static final long serialVersionUID = 1L;

    Nested(String message) {
      super(message);
    }
  }

  private static JobEnd survey(Surveyor surveyor) {
    return job(new ArrayList<>()).run(offeredSurvey(surveyor), null);
  }

  private static OfferedSurvey offeredSurvey(Surveyor surveyor) {
    return new OfferedSurvey(
        "fixture.roads",
        new SurveyDeclaration(new Name("copy"), List.of(), surveyor),
        EditorResult.Presentation.EMPTY);
  }

  @Test
  void aSurveyGivesItsProposalOrStopWholeAndFailsForNeither() {
    var proposal =
        new SurveyProposal(
            List.of(new DataFile("kits/stone.aekit", ByteBuffer.allocate(0))),
            List.of(),
            "one kit",
            List.of());
    var stopped = new Stopped("nothing there", List.of());

    var proposed = assertInstanceOf(JobEnd.Proposed.class, survey((problem, job) -> proposal));
    assertSame(proposal, proposed.proposal());
    assertSame(
        stopped,
        assertInstanceOf(JobEnd.Stopped.class, survey((problem, job) -> stopped)).outcome());
    assertEquals(new JobEnd.Failed("survey returned no outcome"), survey((problem, job) -> null));
    assertEquals(
        new JobEnd.Failed("java.lang.IllegalStateException: no ground"),
        survey((problem, job) -> {
          throw new IllegalStateException("no ground");
        }));
  }

  @Test
  void aCancelledSurveyGivesNothing() {
    var job = job(new ArrayList<>());
    job.cancel();
    var offered =
        new OfferedSurvey(
            "fixture.roads",
            new SurveyDeclaration(
                new Name("copy"), List.of(), (problem, given) -> new Stopped("", List.of())),
            EditorResult.Presentation.EMPTY);

    assertInstanceOf(JobEnd.Ended.class, job.run(offered, null));
  }

  @Test
  void aJobRunsOneSolve() {
    SolveJob job = job(new ArrayList<>());
    Solver solver = (problem, given) -> new Stopped("", List.of());
    job.run(offered(solver), null, ROUTE, List.of());

    assertThrows(
        IllegalStateException.class, () -> job.run(offered(solver), null, ROUTE, List.of()));
  }

  @Test
  void aProgressBelowZeroOrPastItsTotalThrowsAndAProgressOfItsTotalIsSent() {
    var sent = new ArrayList<String>();
    var thrown = new ArrayList<String>();
    job(sent)
        .run(
            offered((problem, job) -> {
              job.progress(0, 0);
              job.progress(5, 5);
              for (long[] call : new long[][] {{-1, 3}, {4, 3}}) {
                try {
                  job.progress(call[0], call[1]);
                } catch (IllegalArgumentException refused) {
                  thrown.add(call[0] + " " + call[1]);
                }
              }
              try {
                job.progress(-1);
              } catch (IllegalArgumentException refused) {
                thrown.add("-1 -");
              }
              job.progress(0);
              return new Stopped("", List.of());
            }),
            null,
            ROUTE,
            List.of());

    assertEquals(List.of("0 0", "5 5", "0 -"), sent);
    assertEquals(List.of("-1 3", "4 3", "-1 -"), thrown);
  }

  @Test
  void aCancelTakenBeforeTheSolveStartsIsSeenFromItsFirstStep() {
    var sent = new ArrayList<String>();
    SolveJob job = job(sent);
    job.cancel();
    var seen = new ArrayList<Boolean>();

    JobEnd end =
        job.run(
            offered((problem, given) -> {
              seen.add(given.cancelled());
              given.progress(1, 2);
              return new Stopped("", List.of());
            }),
            null,
            ROUTE,
            List.of());

    assertEquals(List.of(true), seen);
    assertEquals(List.of(), sent);
    assertInstanceOf(JobEnd.Ended.class, end);
  }
}
