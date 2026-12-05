# ADR-0011: Public demo on shared accounts, guarded by annotations and a read-only admin

**Status:** Accepted
**Date:** 2026-12-05

## Context

A visitor must be able to try BCM in one click, without registering. The demo credentials
are printed on the site, so every visitor shares the same accounts. A single visitor could
otherwise change the password or turn on two-factor login and lock everyone else out, send
invitations to any email address, change bank details, or delete the organization, until
the nightly reset restores the data.

## Decision

Two demo accounts, both checked by one interceptor, `PublicDemoGuard`:

- **`demo` (responsabile).** Works as a real manager would, except the endpoints marked
  `@DisabledInPublicDemo` (password, two-factor, paying invoices, bank details): a
  **deny-list**, because a manager's normal actions are the demo.
- **`demo-admin` (amministratore, read-only).** Every request that is not a GET is refused,
  except the few marked `@AllowedInReadOnlyDemo` (refreshing and ending the session, a
  search sent as POST): an **allow-list**, because an administrator reaches users,
  invitations and deletion, and a new admin endpoint must be safe by default.

Both accounts are never locked out by wrong passwords. The guard is a no-op unless the
demo usernames are configured, so it does nothing outside production. A nightly script
(`ops/demo/demo-reset.sh` in `bcm-v2-docker`) restores the demo data and has the internal admin
run the AI readings of the example contracts (ADR-0010), so visitors see AI results
without being able to start the model.

## Alternatives considered

- **A fresh sandbox organization per visitor.** Rejected for now: it needs cleanup of
  abandoned organizations, a per-IP creation limit and more database space, for a site that
  sees few visitors a day.
- **Checks inside each service.** Rejected: easy to forget on a new endpoint. An
  annotation on the controller method is visible in review, and one interceptor enforces it.
- **A deny-list for the admin too.** Rejected: a forgotten annotation on a new admin
  endpoint would let any visitor use it.

## Consequences

- **Positive:** visitors see both roles of the real product with real data, and nothing
  they do survives the night or affects another visitor's session.
- **Negative:** the responsabile's deny-list must be kept up to date when an endpoint that
  locks users out is added; `PublicDemoGuardTest` covers the current list.
- **Negative:** visitors can still change ordinary demo data during the day, which the
  next visitor sees until the reset. Accepted: that is what "trying the product" means.
