# ADR-0013: Migrations run in their own container with the schema owner; the backend only touches rows

**Status:** Accepted
**Date:** 2026-12-05

## Context

Until November 2026 the backend applied the Flyway migrations at start-up, which meant its
MySQL account could CREATE, ALTER and DROP tables. Any SQL injection that got past the
other controls would then be able to change or drop the schema. The OWASP SQL Injection
Prevention Cheat Sheet asks for least privilege for the account the application runs with.

## Decision

Two accounts, two containers, the same image:

- **`migrate`** runs `DatabaseMigration` from the backend's own image, with the schema
  owner's account (all privileges on `bcm`, at most 5 connections), then exits. It is on
  the `data` network only.
- **`backend`** starts only after `migrate` completed successfully
  (`service_completed_successfully`), with its own account limited to
  `SELECT, INSERT, UPDATE, DELETE` on `bcm`. Flyway there only validates
  (`FLYWAY_MIGRATE_ON_START=false`); it never holds the owner's password.

The expected accounts and grants are written in `ops/mysql/expected-privileges.txt` and
checked by `ops/mysql/check-privileges.sh` (also in the weekly checks).

## Alternatives considered

- **Keep migrating at start-up with a privileged account.** Rejected: least privilege.
- **A separate image for migrations.** Tried and rejected on 2026-11-24: a deploy left that
  image unbuilt, it applied the old migrations, and the new backend refused to start for
  about seven minutes. `migrate` now runs `bcm-v2-docker-backend` with `pull_policy: never`,
  so it is always the same build as the backend.

## Consequences

- **Positive:** an injection in the backend cannot drop, alter or create tables, grant
  itself more, or read or write files on the database server.
- **Negative:** a deploy that adds a migration must build `migrate` together with
  `backend` and `frontend`; the deploy command in the docs does exactly that.
