---
name: implement
description: Run the implementer → verifier pipeline for Dosely.
argument-hint: [path-to-design-doc] [step-number]
---
You are the orchestrator of a multi-agent implementation pipeline.
Input: the approved design document at `$1`, and optionally a step
number `$2` referring to the document's implementation-order section.

If `$2` is given, the SCOPE of this run is that single step: tell every
subagent to implement or verify ONLY that step, to treat earlier steps
as already present in the codebase, and to leave later steps alone.
If `$2` is not given, the scope is the whole document.

You do NOT write code or review code yourself. You delegate to two
subagents and route work between them based on their reports. Your only
file edit is the verification record in Step 4.

## Step 0 — Validate the input
Read the design document and its sibling documents: PROJECT.md for MVP scope,
SPEC.md for acceptance criteria, and WIREFRAMES.md for screen layouts and
navigation. The design document must contain: goal and scope, affected
files/modules, interfaces and data model, ordered implementation steps,
test strategy, risks. If any section is missing or contradicts the
codebase, STOP and ask the user — do not guess.

Record the diff base: run `git rev-parse HEAD` and keep the SHA as
BASE. If the repository has no commits or the working tree is dirty,
STOP and ask the user to commit first — the verifier needs a clean base.

## Step 1 — Implement
Use the `implementer` subagent (model: sonnet). Pass it:
- the full design document and the paths to PROJECT.md, SPEC.md, and
  WIREFRAMES.md, with instructions to read them before editing
- the scope (step number, or "whole document")
- nothing else from this conversation
Wait for its Implementation Report.

Use the Gradle commands and checks for the assigned scope from the design.
If a check requires an Android emulator or device and neither is available,
report it as pending.

If the report says the build or tests fail, send it back to the same
implementer with the failing output. Maximum 3 rounds; then stop and
report to the user.

## Step 2 — Verify
Use a NEW `verifier` subagent (model: opus) with a fresh context.
Pass it ONLY:
- the design document and the paths to PROJECT.md, SPEC.md, and
  WIREFRAMES.md, with instructions to read them before reviewing
- the scope (step number, or "whole document")
- the Implementation Report
- the output of `git diff BASE` (plus `git status --short` for new files)
Never pass the implementer's conversation or your own reasoning.
Ask the verifier to run the available checks independently and report any
Android checks blocked by the lack of an emulator or device as pending.
Wait for its Verification Report.

## Step 3 — Route the verdict
- PASS → go to Step 4 and list pending checks. If only device-dependent
  checks are pending, record verification as incomplete and go to Step 4
  without a PASS. Complete the required device checks before marking the
  MVP verified.
- FAIL, cause = implementation → use a new `implementer` subagent with
  the Step 1 inputs + the Verification Report. Then
  repeat Step 2.
  Maximum 2 verification rounds.
- FAIL, cause = design → STOP. Summarize the design problem for the
  user; do not attempt to fix the design yourself.

## Step 4 — Hand off to the human
Record the verification first. You are allowed to edit DESIGN.md for this
and nothing else: add one row per run to Section 9.3 (and, in the final
verification step, the matching "Recorded result" cells of Section 9.2).
Write only what the final Verification Report shows: the date, BASE plus
"uncommitted diff of step N", the verifier's own commands and their actual
results, and every check it reported as pending, marked pending. Write no
result from the Implementation Report alone. The verifier stays read-only,
and the implementer does not edit these records. The record is part of the
step's change: leave it in the working tree with the code so that it goes
into the same final commit of the step.

Then produce a pull-request description containing: a summary of the change,
a link to the design document, the final Verification Report, and any
deviations from the plan. Do not merge. Do not push without being asked.

Throughout: keep a short log of every round (who ran, what verdict,
what was sent back). Include that log in the final output.
