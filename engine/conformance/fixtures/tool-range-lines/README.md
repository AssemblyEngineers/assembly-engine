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
  cell can have several stations. [R-RANGELINE-3]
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
  and a newer preview without them takes the place of an unsent one without them. [R-RANGELINE-11]
- After `Response too large` to a request of the session, a client has to take the lines as unknown
  until it gets `lines` again. [R-RANGELINE-12]
- No request asks for the station of a cell. The client finds the nearest cell of the line and sends
  its station with `ae/tool/range`. How it measures, and which it takes of several stations equally
  near, is its own choice. [R-RANGELINE-13]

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

The case files and the tests that read them are listed here when they are added. They show at least a
line of a rounded path, laid by `Path.Laying.WALKED`; one of a segmented path that touches only at
edges; one that starts at a station other than 0 and one at a negative station; a line that appears
with a pick, stays through a range, changes with another pick and goes with an empty one; one that
changes in a move while previews wait unsent; and each malformed line.
