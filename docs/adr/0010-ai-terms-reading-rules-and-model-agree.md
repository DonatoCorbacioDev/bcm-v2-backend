# ADR-0010: AI reading of renewal terms — rules and a local model must agree, a person confirms

**Status:** Accepted
**Date:** 2026-12-05

## Context

The value BCM promises is the last day to cancel a contract before it renews by itself. That
date comes from three facts buried in the PDF: whether the contract renews tacitly, the
notice period and the renewal length. Typing them in by hand is where users give up, so
reading them from the document is the most useful AI feature BCM could have.

It is also the most dangerous one. A wrong notice period moves a deadline: the user trusts
the date, misses the real one and is locked in for another year. A missed value costs a
minute of typing; a wrong value costs a year of contract. So the design optimises for
**no wrong values**, and accepts proposing nothing when unsure.

Fixed rules (`ContractTermsExtractor`, regular expressions over Italian contract wording)
already existed. Measured on real public contracts in `bcm-v2-ml/research/contract-terms`,
they were precise but missed wording they had never seen; a small local model
(`qwen3:4b` through Ollama, see ADR-0005) read more wording but sometimes invented values.

## Decision

A value is **proposed** only when it passes every guard in `ContractTermsGuards`:

1. the model quotes the sentence it read the value from, and the quote is in the contract
   word for word, with the number in it (otherwise the model invented it);
2. a notice from a clause about prices, changes or early withdrawal is not taken as the
   notice that stops a renewal;
3. a field the contract states with different values has no single answer;
4. **agreement:** the rules and the model give the same value;
5. a template not filled in yet (boxes to tick, blanks) proposes nothing.

A proposal is shown with its source sentence and labelled "Proposto dall'AI, da confermare":
nothing reaches the contract until the user applies it.

The reading runs **asynchronously**: a `ContractTermsAnalysis` row (PENDING → RUNNING →
DONE/FAILED) is the queue, a `@Scheduled` worker takes one at a time (about a minute on the
server's ARM CPU; two at once would slow every other request), rows stuck in RUNNING for 15
minutes are retried, and each organization may have at most 10 readings waiting. The model
runs with temperature 0, a fixed seed and a JSON schema, and only reads the passages that
talk about duration, renewal and notice (`ContractTermsPassages`), the same selection the
research measured.

The whole feature is off unless `bcm.ai.contract-terms.enabled=true`; off, BCM reads terms
with the rules alone. The public demo never starts a reading (ADR-0011): it shows three
example contracts read at night by the demo's internal admin.

## Alternatives considered

- **Model alone.** Rejected: on the development sets it proposed values that were not in
  the contract. Any invented notice period is a critical error by the definition above.
- **Rules alone.** Kept as the fallback (feature off), but recall on unseen wording is low.
- **Cloud LLM.** Rejected for the reasons in ADR-0005: contracts are confidential and the
  data must stay in Italy.
- **Synchronous reading in the request.** Rejected: a minute-long request ties up a Tomcat
  thread and a proxy timeout, and two users at once would compete for the same CPU.

## Consequences

- **Positive:** on the blind sets, the agreement system made **0 critical errors with
  precision 1.00** (README of the research folder, fixed decision rule written before the
  blind run). The user always sees why a value is proposed.
- **Positive:** the AI Act transparency duties are easy to meet honestly: a person decides,
  the source is quoted, and `/trasparenza-ai` describes exactly this.
- **Negative:** recall is modest (0.74-0.84 on the first blind set, 0.17-0.33 on the second):
  BCM often proposes nothing and the user types the value. That is the intended trade-off.
- **Negative:** the blind sets have now been looked at; a fresh blind set is needed before
  claiming the error rate again.
