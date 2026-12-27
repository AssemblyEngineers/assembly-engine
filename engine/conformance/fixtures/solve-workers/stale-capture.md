# One checked capture per stale run (ASS-622)

R-CAPTURE-1. Extend R-SOLVE-38 only for the private conversation between
`ae solve --stale` and its worker. A listing can supply the complete checkpoint
once. Within the same command, a job can name that checked capture instead of
repeating its bytes. The physical site, command and current capture must all
match. The digest is the Engine fingerprint of the entire canonical checkpoint,
including the component bytes and the captured world. A label, site path or
model digest alone is insufficient. Check the digest against the bytes and
validate the whole checkpoint, sources and solver inputs before using it.
The worker must refuse a missing, wrong or expired reference before registering
parts or creating an offer. Never fall back to a previous capture.

R-CAPTURE-2. The first job on a new worker must supply and check the full
capture, even if another worker already listed it. A design edit that causes
the host to compile again replaces the capture and requires a full check.
Its old reference is invalid. Preserve the job order, registration and ledger.
Do not retry a job already dispatched. A crash, full heap, cancellation or
timeout still ends the affected request under R-SOLVE-40. A later command
starts with no retained capture, even if it uses the same worker, site and
unchanged content. A standalone solve still supplies its own complete capture.
Discard the old capture at command end, on replacement and on every failure.

R-CAPTURE-3. Share only the checked immutable inputs. Build an independent
binding for each job's overlay. Always use the current staged proposals and
designs, load fresh authoring classes and register the parts anew. A part must
have no way through its inputs to alter what another part or later job reads.
Copy mutable values at the boundary, including arrays and mutable views.
Keep the per-job store reads, input proofs, guards, acceptance and staleness
checks. The listing is not authority to bypass any of them. Keep the memory
limit, settings, event order, errors, plans and saved bytes. No new public
command, extension API or file format is needed.

## Checks

Compare a stale run with the same jobs receiving complete checkpoints. Use
the worker and batch cases including the static counter, two component versions,
different sites, failed jobs, timeouts and cancellation. Compare status, output,
error and all saved bytes, including staged edits and accepted files. Repeat
the same command on a current site and check that it starts no jobs.

Count full capture transfers and validations. Three jobs on one unchanged
capture need one full transfer and one validation, with three fresh job
registrations. Change a design between the first and second jobs. The latter
two must use the new capture. Make the second job read the previous proposal
and store, then check that an unproposed mutation cannot affect the third.
Exercise the same sequence when a worker is replaced before the second job.
Try a digest for a different capture, changed bytes with the old digest, a
reference from the preceding command and a reference without a full capture.
Each refusal leaves no new proposal. Check that the following command starts
cleanly. Include a part trying to mutate its returned collections and bytes.

On the same machine compare the 90-element grid before and after, using one
move and the same 29 jobs. Record bytes sent, full validations, time by phase
and peak memory for the host and worker, including a fresh run with no reused
worker. Compare the actual starts, plans and files. Repeat with a larger site
and a job with the same local inputs to distinguish a fixed cost from work
that still scales with unrelated elements. Report remaining costs separately.
The current-site compile is ASS-627.
