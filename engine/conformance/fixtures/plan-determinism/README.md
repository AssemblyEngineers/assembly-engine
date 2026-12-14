# Plan determinism fixture

One site and the component it uses, which `ExtensionPlanDeterminismTest` in `cli` plans in
separate JVMs and expects to give the same plan directory byte for byte. The test reads its design
files, and the sessions of the `ae serve`
fixtures take its lock, stored files and jars as their base, so `serveFixtures` reads those and a
new jar changes the snapshot identities their server lines hold. Every file here is exact bytes,
so `.gitattributes` turns off line-ending conversion for the directory.

## Layout

| Entry | Holds |
|---|---|
| `site/` | The site: five design files, laid out badly on purpose so that `ae fmt` rewrites every one, a data file under `data/`, the lock, the stored snapshot `bda5...` and registry dump `4b69...`, and four jars |
| `sources/<component id>/` | The Java source of the classes in that component's jar, which a plan never reads |
| `stubs/<component id>/` | The Java source of a class that component's classes name and another component's jar holds, which they are compiled against and no jar gets |

The jars are made as the jars of the components fixtures are: stored entries dated 1980-01-01 00:00
and class entries that are the output of `javac --release 25 -g:none`. `engine/tools/FixtureJars.java`
rebuilds the class entries from `sources/` and renames a jar to its new digest, so a change to a
source is a run of `java tools/FixtureJars.java` from `engine/` with Java 25, which also rewrites the
lock. The site also locks the vanilla block pack, whose families give sand the role of a falling
block.

## The pinned plan id

The test pins the plan id, because the runs of one test agree on what a machine, a clock and a
file system give them, and only a pin carries the check from one machine to another. The plan id
leaves out the jars, so a source change that moves no cell leaves it as it was. A change to the
sources, the design files or the engine that moves this plan's bytes fails the first run, the
english one, with a message that prints the new `planned:` line. Put that id in `PLAN_ID`. Then
read the new plan: `STEEP_CELLS` and `FALLING_CELLS` name the cells of the findings, `CODES` their
codes and their order, and `WATER` and `SAND` the units of `order.json` that the test expects the
water to come before the sand in. Any of them may have moved with the plan.

## The components

The chain is `fixture.gate`, which requires `fixture.gate_link`, which requires
`fixture.gate_ground`. The lowerer of `fixture.gate` calls a class of each, so it reaches the second
only through the closure of its `requires`. `fixture.gate` is built against API level 0.5.9 and
declares:

| Addition | Where |
|---|---|
| Optional members, choices, numbers, lists of records and of elements | the members of `deck`, `abutment` and `tail`; the data file `profile` and the element `after` of `deck` |
| Settings | the group `corridor`, read by the lowerers of `deck` and `abutment` and the rule of `deck` |
| Digest reads | `Read.OfDigest` through the list `arms` and the member `after`, with `digest`, `digestOf(arms, index)` and `digestOf(after)` in `Deck`; the digest of `crossing` covers the bytes of `data/crossing.bin` |
| Reads through a list of elements | the feature `top` and the facet of `arms` in `Deck`, which give the height of two markers |
| A read-time refusal | `tail`, which counts its optional list without testing for it |
| A seam terminal | `Form.Terminal` at the east end of `deck`, met by the seam condition for `abutment` |
| A positioned rule | `level`, which names the cells of a deck that is too steep |
| The allow-list additions | what the jars name: `StrictMath.min`, `max` and `sqrt`; `Long.valueOf` and `longValue`; `String.equals` and `length`; `ByteBuffer.get(int)`; the constructors of `ArrayList`, `ArrayDeque` and `TreeMap`; `ArrayList` (`add`, `iterator`); `ArrayDeque` (`addLast`, `pollFirst`, `isEmpty`); `TreeMap` with `Position` keys (`put`, `size`, `keySet`) and `TreeMap` with `Long` keys (`put`, `entrySet`), walked through `Set.iterator` with `Iterator.hasNext` and `next`; `List.add`, `get` and `size`; `Map.Entry.getKey` and `getValue` |
| Water order and falling blocks | `pool`, which lowers water between stone banks with sand on the water, so the plan holds the sand back for the water; the caps of `abutment` and the markers of `deck` are sand on stone |

A met terminal is silent by design: the plan reports a finding only for a seam that is open or
missing, so the seam condition shows in the plan only when `Form.Terminal` is dropped (AE4172) or a
seam goes unmet, and a site that met it gives the same bytes with or without the condition. So the
terminal is pinned, because dropping it gives AE4172, and the condition is not.

Every value a deck reads reaches a block or a cell of the plan, which `Deck` lists. The cases that
show it: `lift` adds a layer that `clearance` does not cap; `mode` is `viaduct` on `crossing`, which
doubles its pier heights, and `tunnel` on `steep`, which widens it by a cell; `owner` makes the
deck of logs; the setting `trim` makes the caps of the abutments sand; the later of the two piers
at one x decides the height, and a short pier stops above the ground; and the digests, the data
file and the order of `arms` place the markers. The two arms differ in height (the east one is one
cell taller than the deck), so a feature or a facet served for the wrong arm moves a marker, and
the markers of the taller arm stand over nothing, which is the first two findings of `crossing`.
`crossing` has fourteen waypoints and the cap is twice the reach of its grade and clearance, which
is twelve, so the cap decides how many it keeps.

The design files give `deck` and `abutment` elements, a `pool`, a `tail` with no list, and a
`settings` block for `corridor`. They hold a list of positions long enough for `ae fmt` to wrap,
decimals with trailing zeros, a fraction that is not reduced, and records on one line.
