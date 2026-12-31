# Separate assemblies and shared claims

ASS-736 proposal for agreement after ASS-593. Read with [world files and shared
history](worlds.md) and the [synthetic cases](../engine/conformance/fixtures/shared-claims/README.md).
The rules below are proposed, including the ownership decision in ASS-760.

## Scope

Require the proposed feature `shared-claims` in `.ae-world/format.json` before
admitting siblings or yields. Keep format 2, one world lock, one receipt sequence
and one ownership index. Key a cell by dimension and position. Each assembly
compiles, solves, plans, applies and rolls back separately. Keep local names,
bindings, data paths and releases local. A receipt identifies the acting assembly
even when the result restores a foreign owner.

Check required features at open and in the client handshake before reading
feature records, starting work or changing files. A reader or client missing
support must refuse with the feature and upgrade advice. Require the feature
on new plans and history evidence too. Preserve the existing rules for worlds
without it. Agree on the wire fields and client support before activation.

## Planning

Compare the selected assembly's finished contributions with finished foreign
designs at the same cells, including unbuilt ones. An unfinished element offers
no design claim. Check the latest relevant results against their inputs. If
coverage or freshness is uncertain, require the named assembly to refresh its
results before planning. Never start a foreign solve or give a solver access
to another assembly's claims.

Use both the new footprint and the acting assembly's previous contributions,
including hidden ones. Include affected units and supports. Reuse checked
spatial coverage to exclude distant work. Bind only relevant foreign evidence
to the plan, in canonical order. A change outside this set leaves the plan
bytes and ID identical with otherwise identical inputs. Recheck coverage,
claims, yields and the affected history under the world lock before apply.
Refuse stale evidence before any transaction, including for index-only work.

Use the existing composition rules across assembly boundaries. From weakest to
strongest the standings are yielding earth, air, firm earth, envelope and
structure. Keep existing name ties, equal content, merge and overlay rules.
Use full names in code point order. File order can settle a tie only within
one design file. A remaining conflict blocks the plan and names every
contender and cell in either build order.

The parent may settle a cross-assembly conflict in `world.ae`.

```ae
yields amber { to = [blue] }
```

At a conflict, set aside a contender only for a directly named rival at
that cell, then compose again. Warn each losing element with its cells and
the winner. Preserve ordinary ranking and local conflicts. Reject unknown,
repeated or self references and cycles before planning. A missing direct
yield leaves an unresolved conflict blocking.

## Applying and removing

Separate design comparison from the built result. For an apply, replace only
the acting assembly's contributions in the affected scope and compose with
surviving applied contributions. A finished foreign design can block a plan
but cannot place a block. Show the proposed built result and any difference
from the design winner in the review. Check both compositions for conflicts.

Keep the original content from before the first claim and every applied
contribution, including hidden and empty placements. Preserve full claimant,
role, standing, content, unit, support and receipt evidence. Record the
effective owner and shares separately. A gap contributes nothing. A clear
claims air. A hidden claimant can update or release its contribution even
when the visible cell stays unchanged. Record that change in history.

On release, recompute from remaining applied contributions. Restore the
winning content and ownership, or the exact original when none remain.
Never infer a contribution from the original or a current design. For an
equal block with a different winner, confirm ownership without a block write
and preserve the original (ASS-760). Validate foreign winners against checked
history. A foreign name alone never authorizes a placement or release.

Use built supports and the ordered changes in this plan. A missing support
blocks the dependent and identifies the required apply when known. Preserve
unit, protection, drift and live checks. Refuse a change that strands an
existing dependent. Record support positions even when the request leaves
them untouched. Commit the contribution changes with the existing transaction
and recovery rules, including offline index-only changes.

## Rolling back

Use recorded before and after evidence, including hidden claims, shares and
supports. Restore the exact preceding contribution set, visible content and
ownership. Check later surviving applies in the whole world for writes,
claim-only changes and dependencies on affected cells. Include local and
foreign receipts even if the visible state matches. Report the blocking
receipts, assemblies, cells and causes in history order and identify the
one to undo first. A refusal creates no receipt or transaction.

Keep existing settlement, reversal order and partial reversal rules. Require
complete evidence for the affected units. A later failed or fully undone
apply does not block. A rollback never recompiles or edits either design.

## Decisions before implementation

Agree on the two compositions, direct yields, equal handover and the rule
against undo past later claim-only changes. Settle with ASS-726 how to admit
old history whose hidden contributions cannot be proved. Refuse ambiguous
restoration until then. Specify the feature handshake, checked coverage,
plan and history records, recovery and finding codes with their readers.
