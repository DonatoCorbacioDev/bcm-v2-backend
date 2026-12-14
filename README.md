# BCM — Business Contracts Manager

> Never miss the last day to cancel a contract, and know whether your suppliers invoice what was agreed.
> Multi-tenant SaaS for Italian small and medium companies. This repository is the REST API.

[![CI](https://github.com/DonatoCorbacioDev/bcm-v2-backend/actions/workflows/ci.yml/badge.svg)](https://github.com/DonatoCorbacioDev/bcm-v2-backend/actions/workflows/ci.yml)
[![Java](https://img.shields.io/badge/Java-21-orange?logo=openjdk)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.1-brightgreen?logo=spring)](https://spring.io/projects/spring-boot)
[![Tests](https://img.shields.io/badge/Tests-3%2C100%2B%20unit%20%2B%20190%20MySQL%20integration-success)](#-quality)
[![Security](https://img.shields.io/badge/OWASP-ASVS%205.0%20L2-informational)](#-security-and-data)
[![License](https://img.shields.io/badge/License-Custom-blue)](./LICENSE)

**Live demo:** [bcm.donatocorbacio.dev](https://bcm.donatocorbacio.dev) — click **Prova la demo**, no sign-up (or log in with `demo` / `BcmDemo#2026`).
The demo company, *Nortiva Solutions S.r.l.*, holds invented data only and is rebuilt every night: click around freely. From the demo banner you can also look at it as the administrator, read-only.

**Author:** Donato Corbacio · donatocorbacio92@gmail.com · [LinkedIn](https://www.linkedin.com/in/donato-corbacio/)

![BCM home page: what needs attention in the next 30 days](https://github.com/DonatoCorbacioDev/bcm-v2-frontend/raw/main/docs/screenshots/home.png)

---

## 🧭 What it does

Companies lose money on contracts nobody is watching: a contract that renews itself because nobody cancelled it in time, a supplier invoice that doesn't match what was agreed, a payment sent to a bank account a fraudster slipped into an invoice. BCM puts each contract together with what happens around it, and the home page says what to do now.

| | |
|---|---|
| **Tacit renewals** | Notice period and renewal length per contract; BCM computes the last day to give notice and reminds you before it, not on the end date |
| **Supplier invoices** | Italian e-invoices (FatturaPA XML) validated against the official schema, matched to the contract's expected amounts on the taxable amount, credit notes included |
| **Changed-IBAN check** | Each supplier has a verified IBAN: an invoice asking to be paid elsewhere is flagged and can't go into a SEPA file until someone confirms the change (BCM can't stop a transfer made by hand in the bank) |
| **Payments** | SEPA credit-transfer files (pain.001) for invoices paid by bank transfer; RiBa and direct debits are recognised and never paid twice |
| **Counterparties** | Customers and suppliers, with the supplier's address filled in from its own invoices |
| **One company, one space** | Every query is scoped to the organization; tested by one organization trying to read and change another's data |
| **Data rights** | Full export of an organization's data (GDPR art. 20); deleting the organization takes the password, its name and a code sent by email, and leaves 30 days to change your mind |
| **Two-factor login** | TOTP with an authenticator app, required for administrators, with recovery codes |
| **Renewal terms read from the PDF** | Tacit renewal, notice period and renewal length proposed from the contract's PDF, each next to the sentence it was read from; nothing reaches the contract until a person confirms it |

### Reading renewal terms with AI, and what is switched off

```mermaid
flowchart LR
    pdf["Contract PDF<br/>text, or OCR when scanned"] --> rules["Fixed rules<br/>regular expressions"]
    pdf --> model["qwen3:4b on the server<br/>answer + the sentence quoted"]
    model --> guards{"Quote really in the PDF?<br/>Value in the quote?<br/>Not a price or early-exit notice?<br/>One value only in the text?"}
    rules --> agree{"Rules and model<br/>give the same value?"}
    guards -->|yes| agree
    guards -->|no| none["Nothing proposed:<br/>the user types it"]
    agree -->|no| none
    agree -->|yes| propose["Proposed with its sentence"]
    propose --> confirm{"User confirms?"}
    confirm -->|yes| saved["Saved on the contract"]
    confirm -->|no| none
```

**Live:** fixed rules and a small language model running on BCM's own server (`qwen3:4b` through Ollama, no external AI service) read the PDF separately. A value is proposed only if both give the same answer and the model quotes a sentence that is really in the contract; otherwise BCM proposes nothing and the user types it. In the runs recorded when this rule was chosen, on contracts it had never been tuned on, it made **0 critical errors, precision 1.00**, with a modest recall: proposing nothing is preferred to proposing something wrong. The small model is not fully deterministic, so the numbers are ranges: a later repetition (December 2026) gave one critical error on the first blind set (precision 0.93). Those blind sets have now been looked at; a new, never-used set is needed before claiming an error rate again. Why and how: [ADR 0010](./docs/adr/0010-ai-terms-reading-rules-and-model-agree.md); the research and the blind sets: [bcm-v2-ml/research/contract-terms](https://github.com/DonatoCorbacioDev/bcm-v2-ml/tree/main/research/contract-terms). The readings run one at a time in a queue, within a per-user budget ([ADR 0014](./docs/adr/0014-per-user-budgets-for-costly-work.md)). A live test on a new contract (December 2026) found two guards too strict, a heading with "disdetta" read as a second notice and dates written in words; both were fixed and measured on the same 29 labelled contracts first, with identical results.

**Off:** semantic document search, the ML risk score, forecasts and the AI assistant. They run, but they aren't reliable enough to show a customer, so the server answers 404 to them unless switched on ([ADR 0012](./docs/adr/0012-hidden-ai-off-on-the-server.md)); the risk model is being redone.

---

## 🏗️ Architecture

### How the pieces fit

```mermaid
flowchart LR
    user(["Browser"]) --> caddy["Caddy<br/>HTTPS reverse proxy"]
    caddy --> fe["Frontend<br/>Next.js"]
    caddy --> api["Backend API<br/>Spring Boot"]
    api --> db[("MySQL<br/>Flyway migrations")]
    api --> redis[("Redis<br/>rate limiting")]
    api --> files[("File storage<br/>PDFs, invoices, SEPA files")]
    api --> mail["SMTP<br/>reminders, codes"]
    api --> llm["Local LLM<br/>Ollama, same server"]
    api -.->|switched off| ml["ML service<br/>FastAPI"]
    ml -.->|read only| db
```

One API, one database, one container per service, on a single cloud VM with Docker Compose. A modular monolith on purpose: see [ADR 0001](./docs/adr/0001-modular-monolith.md).

### How a request stays inside its own company

```mermaid
sequenceDiagram
    participant B as Browser
    participant F as JWT filter
    participant S as Service
    participant R as Repository
    B->>F: GET /contracts/42 (access token)
    F->>F: verify token, read user and organization
    F->>S: TenantContext = organization 7
    S->>R: findByIdAndOrganizationId(42, 7)
    R-->>S: contract, or nothing if it belongs to another company
    S-->>B: 200 with the contract, or 404
```

The organization never comes from the request body or URL: it comes from the signed token, and every lookup carries it. An id from another company simply isn't found. See [ADR 0002](./docs/adr/0002-multi-tenancy-strategy.md).

### From a supplier invoice to a payment

```mermaid
flowchart TD
    up["Invoice XML uploaded<br/>on a contract"] --> xsd{"Valid FatturaPA?<br/>official XSD"}
    xsd -->|no| reject["Rejected with the reason"]
    xsd -->|yes| parse["Read supplier, VAT number, amounts,<br/>payment method, address"]
    parse --> match["Match to the contract's expected amount<br/>taxable amount, same month"]
    match --> how{"How is it paid?"}
    how -->|RiBa or direct debit| collected["The supplier collects it:<br/>no transfer to make"]
    how -->|bank transfer| iban{"IBAN = the supplier's<br/>verified IBAN?"}
    iban -->|no| alert["Flagged: verify before paying<br/>SEPA blocked"]
    iban -->|yes| sepa["SEPA file for the bank"]
```

### Deleting an organization

```mermaid
stateDiagram-v2
    [*] --> Active
    Active --> Requested: administrator gives password and organization name
    Requested --> Scheduled: code from the email
    Requested --> Active: code unused, expires in 15 minutes
    Scheduled --> Active: cancelled within 30 days
    Scheduled --> Purged: after 30 days, nightly job at 02:00
    Purged --> [*]
```

During the 30 days everything keeps working, so the data can still be exported, and every administrator is told by email. The purge removes every row and file of the organization, users included, and keeps only what the law asks for: the record of the terms accepted and one audit line saying the organization was deleted.

### Design decisions

Fourteen short records of why things are the way they are, in [docs/adr](./docs/adr/README.md): modular monolith, multi-tenancy, refresh-token rotation, a separate ML service, a local LLM, vector search in MySQL, the two-tier test strategy, signed internal claims, UUID identifiers, the AI reading of renewal terms, the shared public demo accounts, hidden AI switched off on the server, migrations in their own container, per-user budgets for costly work.

### Stack

Java 21 · Spring Boot 4.1 · Spring Security (JWT, TOTP two-factor) · JPA/Hibernate 7 · MySQL 8 · Flyway (69 migrations, run by their own container before the API starts) · Redis · Jackson 3 · Apache PDFBox + Tesseract OCR · JUnit 5, Mockito, Testcontainers · SpotBugs + FindSecBugs · SonarCloud

---

## ✅ Quality

| | |
|---|---|
| **Unit and web tests** | 3,000+ (`mvn test`) |
| **Integration tests** | 190 in 25 classes on a real MySQL with Testcontainers, every migration included (`mvn verify`) |
| **Coverage gate** | JaCoCo minimum enforced on every build |
| **Mutation testing** | PIT on the code where a quiet mistake costs money: IBAN check and masking, invoice-to-contract matching, notice deadlines (`Contracts`). 129/129 mutants killed; run by hand, not on every build (`mvn test-compile org.pitest:pitest-maven:mutationCoverage`, report in `target/pit-reports/`) |
| **Static analysis** | SpotBugs + FindSecBugs at zero findings; every exclusion is written down with its reason in [`spotbugs-exclude.xml`](./spotbugs-exclude.xml) |
| **CI** | Build, tests, SonarCloud and secret scanning on every push |

Numbers change with every commit: the commands are the source of truth. High coverage shows the tests run the code, not that every assertion is meaningful: that is what the mutation run checks, on the parts listed above.

**Where to look first:**

- **Tenant isolation** — [`CrossTenantAccessTest`](./src/test/java/com/donatodev/bcm_backend/controller/CrossTenantAccessTest.java) and [`CrossTenantIsolationIT`](./src/test/java/com/donatodev/bcm_backend/integration/CrossTenantIsolationIT.java)
- **What needs attention** — [`HomeAttentionService`](./src/main/java/com/donatodev/bcm_backend/service/HomeAttentionService.java): deadlines, notice periods, invoices to match, changed IBANs
- **Payments** — [`SepaPaymentService`](./src/main/java/com/donatodev/bcm_backend/service/SepaPaymentService.java) and [`PaymentMethods`](./src/main/java/com/donatodev/bcm_backend/entity/PaymentMethods.java)
- **Data rights** — [`OrganizationExportService`](./src/main/java/com/donatodev/bcm_backend/service/OrganizationExportService.java) and [`OrganizationPurgeService`](./src/main/java/com/donatodev/bcm_backend/service/OrganizationPurgeService.java)
- **Migrations** — [`FlywayMigrationIT`](./src/test/java/com/donatodev/bcm_backend/integration/FlywayMigrationIT.java)

---

## ▶️ Run it

The whole stack (database, Redis, backend, frontend) starts with one `docker compose up`: see the [Quick Start in bcm-v2-docker](https://github.com/DonatoCorbacioDev/bcm-v2-docker#-quick-start).

The backend alone, against a local MySQL and Redis:

```bash
cp .env.example .env      # database, JWT secret, mail; see the comments in the file
mvn spring-boot:run       # dev profile; API on http://localhost:8090/api/v1
mvn test                  # unit tests, in-memory H2, no Docker needed
mvn verify                # + integration tests on real MySQL (needs Docker)
```

API documentation: `http://localhost:8090/api/v1/swagger-ui.html` (dev profile).

---

## 🔐 Security and data

Checked against **OWASP ASVS 5.0 level 2** and the **OWASP API Security Top 10**, with passive and active **OWASP ZAP** scans of a local copy of the stack (never of production). What that means in practice:

| | |
|---|---|
| **Accounts** | Passwords hashed with BCrypt, two-factor login required for administrators, short-lived access tokens and rotated refresh tokens in an HttpOnly cookie, rate limits on login, registration and codes |
| **Between companies** | Every query carries the organization from the signed token; one company trying to read and change another's data is a test, on H2 and on real MySQL |
| **Uploads** | Size and type checked, then every file scanned by ClamAV before it is read or stored |
| **Database** | TLS 1.3 only, with the server's name checked; the API runs with an account that can only read and write rows, the migrations with another; the ML service reads three tables only |
| **Secrets** | Docker secrets, one file each, never in the environment or in Git; secret scanning on every push |
| **Recovery** | Nightly encrypted backups, copied off-site and outside the cloud provider, restore tested; a written [disaster recovery plan](https://github.com/DonatoCorbacioDev/bcm-v2-docker/blob/main/DISASTER_RECOVERY.md) |

- [docs/SECURITY.md](./docs/SECURITY.md) — threat model, what's done and what's still open
- [docs/GDPR.md](./docs/GDPR.md) — personal data, export, deletion, retention
- [docs/BOLA_TEST_MATRIX.md](./docs/BOLA_TEST_MATRIX.md) — every endpoint against every role and every other company

---

## 🗂️ The four repositories

| Repository | What it is |
|---|---|
| **bcm-v2-backend** (this one) | REST API |
| [bcm-v2-frontend](https://github.com/DonatoCorbacioDev/bcm-v2-frontend) | Web app — Next.js, TypeScript, Tailwind, shadcn/ui |
| [bcm-v2-ml](https://github.com/DonatoCorbacioDev/bcm-v2-ml) | ML service — Python, FastAPI (switched off, being redone) and the research behind the AI reading of renewal terms |
| [bcm-v2-docker](https://github.com/DonatoCorbacioDev/bcm-v2-docker) | Docker Compose, production setup, demo reset, backups |

## 🗺️ Roadmap

- **Now:** free use for the first companies (up to 15 contracts); a fresh blind test set for the AI reading, before claiming its error rate again
- **Next:** the ML service redone on BCM's real problems
- **Later:** invoices received directly from the Italian exchange system (SdI) instead of uploaded by hand

---

**Donato Corbacio** — full-stack developer (Java, Spring Boot, Next.js, Python), freelance as DonatoLayer, based in Puglia, Italy.
📧 donatocorbacio92@gmail.com · 💼 [LinkedIn](https://www.linkedin.com/in/donato-corbacio/) · 🐱 [GitHub](https://github.com/DonatoCorbacioDev)

The author retains all commercial rights — see [LICENSE](./LICENSE).
