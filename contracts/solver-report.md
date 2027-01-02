# Time and counts of each solver for ASS-1096

This contract covers what `ae` says about the work of each solver: how long it ran, what it asked and how many blocks came of it. A solver whose time grows faster than what it reads is then visible in ordinary use. The examples and cases are in `engine/conformance/fixtures/solver-report/`.

## What is measured

Each solve that reaches its solver has one time and three counts.

| Value | Meaning |
| --- | --- |
| Time | From the call of the solver until it returns or throws, in whole milliseconds, rounded down. Loading the component, compiling, checking the offer and writing files are not part of it. |
| Queries | The calls that the problem, or a view of the proposed design, answered with a value. A repeated question counts again, since it is work again. A call that throws does not count. Taking the view of the world is no query. |
| Blocks read | The distinct cells the solver asked the world about. A cell counts once, whether the solver asked for its state, its biome, its entity or all of them, and however often. |
| Blocks made | The cells of the element in the compile that checks the offer. Unknown when no such compile took place, or when it did not get as far as the cells. |

One call counts as one query, also when the problem answers it by asking itself something else. The counts depend only on the inputs of the solve. They are the same on every computer, in a fresh worker and in one that served another job.

A solve that stops or fails has its time and its counts, with the blocks made unknown. A solve that is cancelled, or whose worker ends without a result, has none.

## The report

`ae solve` takes the option `--times`, with one element and with `--stale`. It has no value. Its line in the help is:

```text
      --times            Also print the time and the counts of each solver.
```

With `--times` the command prints a report on standard error, after everything else it prints. Without it nothing changes.

```text
Solver times: 3 solves, 1412 ms
  time ms  queries  blocks read  blocks made  element
      900       12         4096          310  bay.melody
      500        3          128            -  bay.chord
       12        3          128           40  bay.rest
```

- The first line has the number of solves measured and the sum of their times. One solve is `1 solve`.
- The rows name the slowest solves, at most ten, the slowest first. Solves with the same time stay in solve order.
- When there are more than ten, the last line is `  and 4 more`, with the number left out.
- An unknown count is `-`.
- Numbers are plain decimal digits in every locale. Each number column is as wide as the wider of its heading and its longest value, and aligned to the right. Two spaces stand before each column.
- An element has the name that the other output of the command gives it, escaped as `terminal-findings.md` says.

A run that measured nothing prints no report. That covers a refused command line, a run with nothing to solve and a run that was cancelled during its first solve. A run that ends early reports the solves that had ended.

With `--json` the report is the same text on standard error. Standard output holds the events alone, and no event has a time. The text is for people and may change in any release.

`--times` changes neither the exit status nor which solves run. When the report cannot be written, the command still ends with the status it has.

## The log

Each measured solve has one line in the log file at the level `INFO`, with and without `--times`. Solves that `ae serve` runs have one too.

```text
solve 2 took 500 ms: 3 queries, 128 blocks read, unknown blocks made
```

The number is the place of the solve among those the command or the session started, from 1. The line never names the element, the component or the solver, because a log line never holds what a design says or what was typed.

## Where the time may go

The time reaches the report and the log, and nothing else. It is never part of a plan, a receipt, a finding, an event, a job's result or its log, a saved solution, a review, a checkpoint, a fingerprint or any other file, and no decision depends on it. The worker hands it to the command beside the result, never in it.

The counts follow the same rule for now. They are deterministic, but a saved result with counts would change its bytes whenever the way of counting changes.

Exactly one method reads the clock for this. It takes no parameters, returns a reading that only means something as a difference, and has its own entry with its reason in the list of the forbidden-API check.

## Checks

1. The cases of `counts.txt` and `reports.txt`.
2. A run with a clock that stands still and one with a clock that jumps by an hour at each reading give the same standard output, the same status and the same bytes in every file outside the log folder. Cover one solve and a stale run, accepted and planned afterwards, and a solve that stops.
3. The same run with and without `--times` gives the same standard output, status and files, and without it the same standard error as before this contract.
4. The log lines of a run whose element, component and solver have distinctive names contain none of them.
5. The forbidden-API check refuses a second method that reads the clock in the same class.
