# ADR-0014: Per-user budgets for costly work, charged where the work really runs

**Status:** Accepted
**Date:** 2026-12-05

## Context

BCM runs on one VM with a shared CPU. A few operations cost far more than an ordinary
request: a question to the language model, an embedding, an export of a whole organization,
parsing an uploaded file or OCR of a scanned PDF. Without a limit, one account (the public
demo's included, ADR-0011) could use up the CPU everyone shares (OWASP API4, unrestricted
resource consumption).

## Decision

- Endpoints that always do costly work carry `@CostlyOperation(LLM | HEAVY)`.
  `CostlyOperationLimiter` takes one call from the signed-in user's Redis bucket before the
  method runs: **5 a minute for LLM, 20 for HEAVY**, keyed by username, not IP, so
  colleagues behind one office address do not share a budget and changing network does not
  reset it. Over the budget, the answer is 429 and a security event is recorded.
- Endpoints that are **cheap on the usual path but sometimes do costly work** call
  `CostlyOperationLimiter.charge(...)` at the point where that work starts. The first case
  (security review 4, 2026-12-05) is reading a document's text that was never stored:
  `GET .../terms` and the version diff read the stored text, but extract it again (OCR
  included) when it is missing, and only then charge HEAVY.
- Every request that changes something also counts against a separate write budget
  (`WriteBudgetLimiter`, 60 a minute), and the terms reading has its own queue cap per
  organization (ADR-0010).

## Alternatives considered

- **Per-IP limits only.** Rejected: an office shares one address, and an attacker changes
  it for free. Per-IP limits remain only where there is no account (sign-in, registration).
- **Annotating the cheap endpoints as HEAVY.** Rejected: opening a contract's terms panel
  or polling the AI reading every few seconds would use up the budget for nothing.

## Consequences

- **Positive:** the worst one account can do to the shared CPU is bounded and visible in
  the audit log.
- **Negative:** a heavy user can hit a 429 in normal use (for example, many old scanned
  documents opened in one minute); the interface says to try again in a minute,
  and the next minute works again.
