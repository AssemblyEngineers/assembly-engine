# Template fixtures

Each directory is an independent case. Use the common declarations in
`kinds.txt` and the nested registrations below. The text files hold design
buffers for a future runner. Use `world.txt` as `world.ae` and
`assembly.txt` as `main/assembly.ae`. Lock the synthetic component
in the world. Load each `written.txt` as `main/design.ae` unless
the case names other files. Run `ordinary.txt` separately as `main/design.ae`
with the same declarations. Compare all bound members in order, including
absent fields, and the solver inputs. For successful cases, format the
written buffers twice and compare the two results, retaining the source
spelling and comments.

Register `pulse` on `chime` for `beats`, inferring `key` under a chime
or another pulse and inferring `parent` under a pulse. Register `tap`
on `chime` for `taps`, directly under the element only, with a repeatable
name only for the reserved cases under `repeatable`.
For planning, lower each `glint` to its solid box with the block
given by `shade`, using one common role and equal rank.

Only `diagnostics`, `boxes` and `named/errors` use one independent
design per input line. Each line in `findings.txt` gives the code and cause, then the
primary and related sites in order, separated by vertical bars. A site
gives a one-based line and an exact substring, separated by a space.
An optional number before the substring selects its occurrence from the
left, starting at one. Match whole tokens, including the dollar sign
on a substitution. Match the complete range of each substring.
The files under `named` compare explicit rows with their written-out blocks.
Check AE2709 at `each` in an ordinary block. The reserved repeatable case
applies once a kind can declare a repeatable name. Until then `tap` uses
unique paths, so the named instance produces `dawn_rim_west`.
