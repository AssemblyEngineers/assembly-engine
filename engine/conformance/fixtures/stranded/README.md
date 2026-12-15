# Stranded fixtures

Engine cases run with `:engine:conformance` through `StrandedConformanceTest`; captured-start
refusal cases run with `:cli:test` through `JobsRuntimeConformanceTest`. Both use this fixture
inventory.

Each case is a hand-authored world. `box` gives inclusive known coverage, with unspecified cells
in it known air. Several boxes model tiled coverage. `floor`
is the snapshot minimum y. `cell` assigns a role (`stone`, `falls`, `leaf`, `kept`, `log`, or
`free`) to a known cell; `free` stands for a registry-replaceable block. The `remove` lines are
the supplied clears, in input order. A `replace` line gives the final state at an edited
position and takes precedence over a clear at that position. `crosswise-log` is a log with
its axis explicitly set to x. `expect` lines are the exact result in y, z, x order.
`absent` denotes a captured selection with no snapshot. `error` is the exact exception message.
`missing-registry` and `missing-pack` identify absent required binding material; `start-error` is
the start refusal before the solver is called.
`null-list` and `null-element` supply a null list or a null list member; their error denotes the
exception type, with no specified message.
Coordinates are x, y, z. Each case cites the requirements it exercises.

| Case | Requirements |
|---|---|
| bridge | R-STRAND-4, R-STRAND-5, R-STRAND-8, R-STRAND-13, R-STRAND-20 |
| full-component | R-STRAND-5, R-STRAND-8 |
| already-floating | R-STRAND-5 |
| boundary-16 | R-STRAND-5 |
| boundary-17 | R-STRAND-5 |
| falling | R-STRAND-4, R-STRAND-6, R-STRAND-8, R-STRAND-14, R-STRAND-22 |
| falling-permuted | R-STRAND-4, R-STRAND-6, R-STRAND-8, R-STRAND-15 |
| falling-unknown | R-STRAND-6, R-STRAND-8, R-STRAND-21 |
| leaves | R-STRAND-7, R-STRAND-8 |
| replacement-keeps-support | Two simultaneous replacements take precedence over clears |
| replacement-loses-support | A replacement alone can strand a leaf while keeping its component grounded |
| tiled | R-STRAND-1, R-STRAND-4, R-STRAND-5, R-STRAND-12 |
| empty | R-STRAND-4, R-STRAND-16 |
| absent | R-STRAND-2 |
| unknown-removal | R-STRAND-3 |
| long-neighbor | R-STRAND-6, R-STRAND-9, R-STRAND-19 |
| long-component | R-STRAND-5, R-STRAND-9, R-STRAND-17, R-STRAND-18 |
| long-unknown | R-STRAND-3, R-STRAND-9 |
| incomplete-capture | R-STRAND-1, R-STRAND-11 |
| missing-pack | R-STRAND-11 |
| null-list | R-STRAND-10 |
| null-element | R-STRAND-10 |

The fixture gate is independent of production physics; `StrandedConformanceTest` verifies the
runtime implementation against these cases.
