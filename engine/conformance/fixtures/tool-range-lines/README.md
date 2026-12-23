# Lines of tool ranges

A tool's range is a name with two numbers. When the numbers are stations along something, such as a
road, the session can say where each station lies. A client then lets a person click two places and
sends the stations found there. The tool lays the line with the API's `Path`, as the element that it
follows does, so the stations are the Engine's walk and not the client's guess.

## What a session gives

- A `State` has `lines`, a list of `RangeLine`, beside its points, proposal and marks. The
  constructors of before give an empty list. [R-RANGELINE-1]
- A `RangeLine` has the name of a declared range, the station of its first cell, and the cell of each
  station in order. The station of cell `i`, counted from 0, is `start + i`. It has at least one cell,
  and the station of the last one fits a signed 64-bit integer. [R-RANGELINE-2]
- Each coordinate lies between -30,000,000 and 30,000,000. Two cells in a row differ, and by at most 1
  in x and in z. Their heights may differ by any amount, since a road can step by more than a block
  and the client looks for a place on the line, not for a way along it. A line may cross itself, so a
  cell can have several stations. A tool takes the cells from the path itself, at offset 0. The cells
  of a line beside it can jump at a corner of a segmented path: at offset 3, the segmented path
  (0, 0), (10, 0), (10, 10) at y 64 goes from (10, 64, 3) to (7, 64, 0), and such a line is refused.
  [R-RANGELINE-3]
- The lines of one state have at most 65,536 cells together, `RangeLine.MAX_CELLS`. A tool that
  follows something longer leaves the line out, and the range is then typed as before. A line cut
  short would make the far end look like the end of the road. [R-RANGELINE-4]
- A state has at most one line for each range. A declared range needs none, and works without one as
  it always has. [R-RANGELINE-5]
- `RangeLine` and `State` refuse what these rules forbid with an `IllegalArgumentException` where they
  are made, except a range that the tool does not declare, which they cannot know. An exception that
  leaves the session's call ends the session with `tool_failure`, as any other does. [R-RANGELINE-6]
- The Engine does not compare a range request with the line. A station past an end, or between two
  stations, reaches the session, which accepts or refuses it. [R-RANGELINE-7]

## What a client gets

- The result of a request that gives a state, and the parameters of a preview, have `lines` when the
  lines differ from the ones that the session gave last. A session starts with none, so the result of
  `ae/tool/begin` and `ae/tool/scratch` has `lines` only when there is one. See
  `serve-tool-session.schema.json`. [R-RANGELINE-8]
- `lines` always holds every line there is now, in the order in which the tool declares the ranges,
  and replaces what the client had. An empty array says that there is none any more. Without the field
  the lines are the ones of before. [R-RANGELINE-9]
- A refused input leaves the lines as they were and gives none. A refused begin opens no session.
  [R-RANGELINE-10]
- A preview that has `lines` is never dropped for a newer one that has none, since the client would
  then keep an old line. A newer preview with `lines` takes the place of an unsent one that has them,
  and a newer preview without them takes the place of an unsent one without them. When a preview with
  `lines` has taken the place of an unsent one, a message without `lines` that was queued between the
  two is read before it, so for that message the client still holds the older lines. The preview that
  follows corrects them. [R-RANGELINE-11]
- After `Response too large` to a request of the session, a client has to take the lines as unknown
  until it gets `lines` again. The Engine counts the lines of the reply that was too large as given,
  so they come again only when they change. A client that needs them before that cancels the session
  and begins again. [R-RANGELINE-12]
- No request asks for the station of a cell. The client finds the nearest cell of the line and sends
  its station with `ae/tool/range`. How it measures, and which it takes of several stations equally
  near, is its own choice. The client sends the lower of the two stations as `from`, whichever was
  clicked first, since the other order is refused as a reversed range. [R-RANGELINE-13]

## What the Engine checks

- A line for a range that the tool does not declare is `tool_failure`, as a point of an undeclared
  handle is. The worker checks it before anything of the state is sent. [R-RANGELINE-14]
- The front checks `lines` in each message of the worker that has `handles`, as it checks the
  overlay: an array whose entries have exactly `range`, `start` and `cells`, no range twice, and the
  limits of `R-RANGELINE-2` to `R-RANGELINE-4`. A message without `lines` passes. A bad one is
  `tool_failure` and reaches no client. [R-RANGELINE-15]
- An authoring part that was built for an older API keeps working, and its sessions give no `lines`.
  [R-RANGELINE-16]

## Cases

From `engine/`, run `./gradlew :cli:conformance --tests '*ToolRangeLinesConformanceTest'`. Each row of
`cases.jsonl` has `id`, `requirements`, `kind`, `input` and `expected`, and the test matches the row
IDs to the table below before it replays them. `R-RANGELINE-12` and `R-RANGELINE-13` are rules for a
client, so no row shows them.

The kinds of rows are these:

- `value` gives the same lines to the API's records (`api`) and, as a worker's message, to the
  front (`front`). A line with a `row` has `count` cells that go along x from `from`.
- `wire` gives the front a shape in a worker's reply, or in a preview when `preview` is set.
- `session` opens a tool of the `fixture.lines` component in a real worker, scratch when `scratch`
  is set, and runs its steps. `expected` has one entry for each request: its `lines` when the reply
  has them, the message of a refusal, or how many messages a request that failed the worker had
  written. The entry of a cancel, whose reply has no state, is empty. A line of more than 32 cells is
  given by `count`, `first` and `last`. Every reply that has a state also passes the front's check.
- `bytes` runs a component that gives no lines and compares every message as canonical text, with
  the site's root written as `file:///site/`. The expected texts were recorded from a worker that
  did not know of lines.
- `queue` sends the previews of a real worker's moves to the front while the client reads nothing,
  and gives what then waits for it.

The `fixture.lines` tools lay their lines with `Path`. A pick of `a` gives a rounded path, laid by
`Path.Laying.WALKED`, from station 100, and a pick of `b` a segmented one from station -3. The height
of the first handle point is the lines' y, and each further point lengthens their last leg by a cell.
The tool `still` lays three cells whose ends stay where they are: the first point's x, in cells, is
their first station, and its z moves the middle one.

The expected cells were worked out by hand, not copied from what `Path` prints. In x and z, the
rounded path goes from (0, 0) to (10, 0) to (10, 10), with a radius of 4 at the middle corner. Its
arc has its center at (6, 4), leaves the first leg at (6, 0) and meets the second at (10, 4), so the
legs give the cells (0, 0) to (6, 0) and (10, 4) to (10, 10). On the arc each step goes east or
south. Take the point halfway between the two candidates, which is the current cell's center moved
half a cell in x and in z: when it lies inside the circle, the walk takes the candidate farther from
the center, and otherwise the nearer one. From (6, 0) that gives (7, 0), (8, 0), (8, 1), (9, 1),
(9, 2) and (10, 2), after which only z remains. The 21 cells are one more than the distance in x plus
the distance in z, as cells that share faces must be, and mirror each other across the line
x + z = 10. The segmented path goes from (0, 0) to (4, 4) to (4, 7), so each cell of its first leg is
one more in x and in z than the one before, and those cells touch only at edges.

| Case | What it verifies |
|---|---|
| `pick-range-pick-empty` | A line appears with a pick, stays through ranges, one of them past both ends, changes with another pick and goes with an empty one. |
| `line-at-begin-through-insert-and-remove` | A first state's line is given with the session, and an insert and a remove give the lines they change. |
| `line-at-scratch` | A scratch session gives its first line. |
| `move-changes-the-line` | A preview has `lines` only when the move changed them. |
| `gesture-draws-a-line` | A gesture's reply has the line, and the same line again is left out. |
| `refused-pick-after-a-line` | A refused input gives no lines and leaves the ones given. |
| `lines-in-declaration-order` | Two lines are given in the order of the ranges, not the order of the state. |
| `longest-line-through-a-worker` | A line of 65,536 cells reaches the client. |
| `undeclared-range` | A line of an undeclared range fails the worker before anything is sent. |
| `undeclared-range-at-begin` | So does one in a first state, and no session opens. |
| `bad-line-leaves-the-call` | A line its record refuses fails the worker. |
| `state-refuses-its-lines-in-a-call` | So do lines that only their state refuses. |
| `line-again-in-a-second-session` | A session that starts on the line of the one before it gives it too. |
| `renumbered-line` | A line with the same cells and another first station is given again. |
| `middle-of-a-line-changes` | So is a line of the same length and ends with another cell between them. |
| `coordinate-limits` | Cells may lie at the limits of each axis. |
| `past-the-coordinate-limit-in-x` | A cell one past the limit in x is refused. |
| `past-the-coordinate-limit-in-y` | A cell one past the limit in y is refused. |
| `past-the-coordinate-limit-in-z` | A cell one past the limit in z is refused. |
| `most-cells-in-one-line` | One line may have 65,536 cells. |
| `one-cell-too-many-in-one-line` | One line may not have 65,537. |
| `most-cells-over-two-lines` | Two lines may have 65,536 cells together. |
| `one-cell-too-many-over-two-lines` | Two lines may not have 65,537 together. |
| `no-cells` | A line has at least one cell. |
| `two-lines-of-one-range` | A range has at most one line. |
| `repeated-cell` | A cell cannot follow itself. |
| `cell-that-comes-back` | A line may cross itself and go back. |
| `step-of-two-in-x` | A step of 2 in x is refused. |
| `step-of-two-in-z` | A step of 2 in z is refused. |
| `step-of-five-in-y` | Heights differ by any amount, and two cells may differ in height alone. |
| `last-station-at-the-64-bit-limit` | The last station may be the greatest 64-bit integer, and the first the least. |
| `last-station-past-the-64-bit-limit` | The last station may not be past the greatest. |
| `message-without-lines` | A worker's message needs no `lines`. |
| `no-line-any-more` | An empty array passes the front. |
| `lines-that-are-not-an-array` | `lines` is an array. |
| `extra-field` | A line has no fourth field. |
| `missing-range` | A line needs its range. |
| `missing-start` | A line needs its first station. |
| `missing-cells` | A line needs its cells. |
| `range-that-is-not-a-name` | The range of a line is a name. |
| `cell-of-two-coordinates` | A cell has three coordinates. |
| `decimal-coordinate` | A decimal coordinate fails the worker. |
| `integral-decimal-start` | So does a decimal that is a whole number. |
| `preview-with-a-line` | A preview's line passes the front. |
| `preview-with-a-bad-line` | A preview's line is checked as a reply's is. |
| `replies-of-a-part-without-lines` | The replies, the preview and the commit of a part that gives no lines. |
| `remove-reply-of-a-part-without-lines` | The remove reply of such a part. |
| `gesture-reply-of-a-part-without-lines` | The gesture reply of such a part. |
| `unsent-line-outlives-a-preview-without-one` | A preview with a line is kept when newer previews have none, and those replace each other. |
| `newer-line-replaces-the-unsent-one` | A newer preview with a line takes the place of the unsent one that has one. |
| `previews-without-a-line-replace-each-other` | A preview without a line takes the place of the unsent one without, past a preview with one. |
