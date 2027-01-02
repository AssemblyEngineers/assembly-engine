# Offers used by a solve

Keep the saved answer current when an unrelated component changes version.
The solver's own component and unrelated components inside or outside the
assembly's uses can change release without invalidating the answer.

Record what a particular answer uses. Identify the socket by owner and name,
then the selected word, offering component and its locked release. For a
provider without a release use the locked archive fingerprint instead.
Use the checked generation of the solve. Never record an index or the
complete ordered list as the answer to a socket choice. A choice inherited
from a setting or obtained from a registered default uses the same word.
Retain the existing evidence for fixed choices. Sort distinct records by
owner, name and word. A read through another element must identify the
answer that made the read. A list of available words alone establishes no
use of every offer. Count a bound socket choice and a successful lookup
of an implementation by the solver, including one used through another
element. Keep the use with the answer even when the solver returns the
same payload. Never use a component-wide list as evidence.

## Checking the provider

Use the existing socket and offer declarations. Read the release from the
checked descriptor of the provider in the selected lock. The lock identifies
the archive by its fingerprint. Compare the exact release, including a
downgrade, for a versioned provider. For an unversioned provider compare the
complete archive fingerprint from the lock. A change between a release and
an archive fingerprint also makes the answer stale. Never use an archive
change alone to invalidate a versioned offer. Check the provider even for a
solver-only offer, using the locked component without loading authoring code.
For an Engine socket also check the current word and provider in the registry.
For a solver-only socket, the checked authoring registration supplies the
word when solving. Planning can verify its provider and release from the
lock. A removal in a changed release is caught by that comparison. Do not
assume that a solver-only word occurs in the Engine registry.

If the socket owner, provider and solved kind's component are all the same,
keep the existing rule for the component's own solver. Record the use, but
ignore a change to that component's release or archive alone. Determine this
from checked identities, never a flag supplied by the solver. A missing
offer or a different provider still matters. For a read through another
element, use the component of the kind being solved, not the one being read.

Inserting an earlier word from another provider leaves the answer current.
If a provider disappears, changes release or loses the word, or another
provider takes its place, mark only the answers that used it stale. Name the
word and provider and say what changed. For example, say “The offer soft
from sample.voices changed from 1.0.0 to 1.0.1. Solve note again.” A word
still written in the design but no longer offered fails the ordinary choice
check at that word before planning.

## Solved format

Preserve every byte of AEJOBDAT versions 1 and 2 for solves with no offer
use. Continue to write version 1 without published values and version 2
with them. Use version 3 exactly when the solve uses at least one offer.
Keep the magic, length checks, canonical encoding and opaque payload.
The canonical object contains `context`, a nonempty `offers` array and,
when present, the same `values` object as version 2. Each offer records
`owner`, `name`, `word`, `provider` and exactly one of `release` or
`archive` in the lock's fingerprint notation. Use the existing component
ID and Name rules. The release is a canonical
three-part component version. The archive is `sha256:` followed by 64
lowercase hexadecimal digits. Sort the records by owner, name and word
in code point order. Refuse duplicate identities even when a provider
or release differs. Require the exact keys and string values. Keep the
existing observation records. For a socket choice, keep the socket and selected word
in the base context without the other choices or an ordinal.
Bind the evidence to the same solved file and input generation. Require
the complete record for an opted-in solve and refuse unknown versions,
missing or duplicated evidence, impossible combinations and a changed
binding. Never infer a previous provider from the current lock. A recognized
header with a newer version asks for a newer ae. A malformed known format
remains invalid. The 0.7.0 reader accepts version 1 only and reports
AE3005 invalid for version 3. Update ae before using a world with such
answers. Keep the original file and its binding.

## Proof

Use one solved fixture with two offers from different providers and an
independent answer. Change one provider from 1.0.0 to 1.0.1 without changing
the implementation. Only its users go stale. Keep the version-only upgrade
of the solver's own component as a control, including an offer to its own
socket for its own kind. In separate copies insert a word before the selected
word, remove the selected offer and replace its provider. Check the exact
stale elements and reason in planning, the editor and stale solve
selection. Check the unchanged answer bytes and compare old versions
byte for byte. Cover both a
direct choice and an inherited setting. Include a version 3 fixture that
publishes a value and uses an offer in the same solve. Check both records
after reading it back, then change each dependency separately. Cover a
solver-only offer, a lookup through another element, a changed archive with
no declared release, a repack at the same release, and a switch between the
two forms. Check that all users of a changed external provider are stale
even when they chose different words from that provider.
