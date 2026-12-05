# ADR-0012: AI features the interface hides are switched off on the server too

**Status:** Accepted
**Date:** 2026-12-05

## Context

The ML service (ADR-0004) offers forecasts, risk scores, anomaly detection, clause risk and
an LLM agent. They are experimental and not described to users, so the interface hides them
behind build flags. The AI Act review of 2026-12-04 (finding EUAI-003) noted that hiding a
button does not switch a feature off: anyone who knows the address could still call the
endpoints, and BCM would then run AI it does not disclose on `/trasparenza-ai`.

## Decision

Endpoints of features not in production carry `@ExperimentalAi` (on a method or a whole
controller). An interceptor, `ExperimentalAiGate`, registered first in `WebMvcConfig`,
answers **404 "Funzione non disponibile"** for them unless
`bcm.ai.experimental.enabled=true`. The default is **off**; the test profile turns it on so
the features keep their own tests. The only AI in production is the terms reading
(ADR-0010), which has its own switch and is described publicly.

## Alternatives considered

- **Delete the experimental code.** Rejected: it is part of the portfolio and of the ML
  research, and may return once it meets the same bar as the terms reading.
- **403 instead of 404.** Rejected: 404 says the feature is not there, which is the truth
  for users, and does not confirm the endpoint exists.
- **Flags inside each service.** Rejected for the same reason as in ADR-0011: one
  annotation per endpoint is visible in review and enforced in one place.

## Consequences

- **Positive:** what BCM runs and what `/trasparenza-ai` says match, on the server, not
  only in the interface.
- **Negative:** turning a feature back on needs two flags (the interface's and the
  server's), on purpose.
