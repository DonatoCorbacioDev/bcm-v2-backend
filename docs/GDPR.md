# GDPR — registro dei trattamenti e valutazione d'impatto

Questo documento formalizza il ragionamento GDPR applicato a BCM finora sparso
tra varie sessioni di sviluppo. Riflette lo stato del codice come verificato il
2026-07-16, con un controllo di dettaglio aggiuntivo su log, email ed export
il 2026-09-30 (sezioni 2 e 5, gap in fondo alla sezione 9), e con due di quei
gap chiusi il 2026-10-01 (controllo IBAN verificato + retention file SEPA,
sezioni 5 e 9), e riallineato al codice e all'Informativa pubblica il
2026-12-04 (mascheramento IBAN, export ZIP, cancellazione self-service,
contratto art. 28 nei Termini, conservazione di log e backup) — non è una dichiarazione aspirazionale, va aggiornato ogni
volta che cambia un controllo. Non sostituisce una consulenza legale: è la
base tecnica su cui un legale può lavorare, non il documento finale.

## 1. Titolare e finalità del trattamento

BCM (Business Contracts Manager) è un software multi-tenant per la gestione
del ciclo di vita dei contratti aziendali (scadenze, valori finanziari,
documenti, fatture, pagamenti SEPA, analisi del rischio contrattuale).

Ogni organizzazione che usa BCM è **titolare autonoma** dei propri dati
(contratti, controparti, dipendenti). Il fornitore, Donato Corbacio, è
**responsabile del trattamento** (data processor) per conto delle
organizzazioni clienti: la nomina e le clausole dell'art. 28.3 sono nella
sezione 7 dei Termini di servizio (`/termini`), accettati alla registrazione.

Per i dati che BCM tratta per conto proprio — registrazioni in attesa,
prova di accettazione dei Termini, log di sicurezza, registro tecnico delle
richieste e segnalazioni di attacchi — il fornitore è **titolare**, e
l'Informativa (`/privacy`, sez. 1) lo indica con nome e contatto.

Come responsabile, questo documento fa anche da registro delle categorie di
attività trattate per conto dei clienti (art. 30.2).

## 2. Categorie di dati personali trattati

| Categoria | Dove | Esempi di campi |
|---|---|---|
| Dati identificativi di dipendenti/responsabili (`managers`) | DB `bcm` | nome, cognome, email, telefono, reparto |
| Credenziali utente (`users`) | DB `bcm` | username (email), hash bcrypt della password, secret TOTP cifrato AES-GCM |
| Dati di controparti contrattuali | DB `bcm`, colonna `customer_name` su `contracts` | ragione sociale (raramente persona fisica) |
| Coordinate bancarie | DB `bcm` (`organizations.iban`/`bic`, `electronic_invoices.supplier_iban`/`bic`) | IBAN/BIC dell'organizzazione titolare **e** del fornitore indicato in ogni fattura elettronica caricata — quest'ultimo può coincidere con una persona fisica se il fornitore è una ditta individuale, non è quindi sempre "dato di sola organizzazione" come indicato in precedenza. **Mascherato in ogni risposta dell'API** (`IbanValidator.mask`, es. `IT...3456`): `OrganizationDTO`, `CounterpartyDTO` (`verifiedIban`, via `CounterpartyMapper`/`ContractMapper`), `ElectronicInvoiceDTO`; il registro attività ne riporta solo la forma mascherata. Per intero solo dove serve: file SEPA generati, export completo dell'organizzazione (copia dei dati del cliente) e il file XML originale della fattura |
| Contenuto documenti contrattuali | Filesystem (`uploads/`), mai nel DB | testo libero nei PDF caricati dall'utente — può contenere qualunque dato personale il contratto stesso contenga |
| File di pagamento SEPA generati | Filesystem, via `LocalStorageService.storeSepaPayment` (`SepaPaymentService`) | XML `pain.001.001.03` con IBAN/BIC del titolare e del fornitore incorporati in chiaro — vedi retention in sezione 5 |
| Log applicativi | Tabella `audit_logs` (pulita) + log applicativo testuale (non filtrato) | `audit_logs`: azione, tipo entità, id entità, username, org id — **mai il corpo del documento o i valori modificati**. Il log applicativo testuale invece riporta in chiaro email/nome del responsabile in alcuni punti (`ContractSchedulerService`, `DummyEmailService`, `MonthlyReporter`) — non è un dato strutturato consultabile dall'interessato, ma resta un'esposizione da considerare per la retention dei log di sistema (oggi non coperta da `AuditLogRetentionService`, che riguarda solo `audit_logs`) |
| Registrazioni in attesa di conferma | Tabella `pending_registrations` (`OrganizationRegistrationService`, dal 2026-10-28) | Nome organizzazione, nome/cognome/email/username dell'amministratore, password **già hashata**, hash SHA-256 del codice inviato via email (mai il codice in chiaro), IP e User-Agent della richiesta. Vive al massimo 15 minuti per codice (fino a 5 codici) e viene cancellata alla conferma o dal purge orario |
| Prova di accettazione dei Termini | Tabella `terms_acceptances` (dal 2026-10-28) | Versione dei Termini, clausole approvate ex artt. 1341-1342 c.c., email del firmatario, username, metodo di firma (`EMAIL_OTP`), orari di invio codice e di conferma, IP e User-Agent sia della richiesta sia della conferma. Nessuna FK: deve sopravvivere alla cancellazione di organizzazione e utente |
| Notifiche email (scadenze, digest settimanale) | Corpo email inviata via SMTP | Nome e cognome del responsabile destinatario, nomi di contratti/controparti — uso previsto e proporzionato alla finalità (notificare la persona giusta), non richiede azione |

BCM non è pensato per categorie particolari di dati (art. 9 GDPR — salute,
origine etnica, orientamento, ecc.) e nessuna funzione le richiede. Possono
comparire per caso nel testo libero di un contratto caricato dall'utente: in
quel caso è l'organizzazione cliente, titolare, a dover disporre di una delle
condizioni dell'art. 9, par. 2; l'informativa (/privacy, sez. 2) chiede di non
caricare documenti con questi dati se non servono alla gestione del contratto.
BCM, responsabile ex art. 28, non sceglie la base giuridica di questi dati.

## 3. Base giuridica

Allineata all'informativa pubblica (/privacy, sez. 3, dal 2026-12-07, dopo la
revisione Codex): la base va distinta per ruolo e finalità, non un 6.1.b
generico per tutti.

Dati trattati per conto dei clienti (BCM responsabile, art. 28): la base la
stabilisce l'organizzazione titolare. Di norma:

- utenti e responsabili, dipendenti o collaboratori: gestione del rapporto di
  lavoro o di collaborazione (art. 6.1.b) o legittimo interesse
  dell'organizzazione a organizzare il proprio lavoro (art. 6.1.f);
- controparte persona fisica (ditta individuale, professionista): esecuzione
  del contratto di cui è parte (art. 6.1.b);
- persone di riferimento delle controparti e nomi nei documenti: legittimo
  interesse dell'organizzazione a gestire i propri contratti (art. 6.1.f);
- fatture e documenti da conservare per legge: obbligo di legge (art. 6.1.c).

Dati trattati da BCM come titolare:

- registrazione dell'organizzazione e account dei suoi amministratori:
  legittimo interesse a concludere e gestire il contratto di servizio
  (art. 6.1.f); se il cliente è una persona fisica, art. 6.1.b;
- log di audit e di sicurezza: legittimo interesse alla sicurezza e
  tracciabilità (art. 6.1.f).
- Prova di accettazione dei Termini (`terms_acceptances`): legittimo interesse
  a dimostrare il contratto concluso e a difendersi in giudizio (art. 6.1.f).
  Dopo Cass. ord. 20945/2026 la sola spunta non vale come approvazione
  specifica delle clausole vessatorie: il codice via email fa da firma
  elettronica semplice, e IP/User-Agent/orari ne sono il riscontro.

## 4. Sotto-responsabili (sub-processor) e trasferimenti extra-UE

| Servizio | Ruolo | Dati che riceve | Extra-UE? |
|---|---|---|---|
| Ollama (LLM per estrazione clausole a rischio e agente di analisi) | Self-hosted, container `bcm-ml`/locale | Testo del documento, inviato solo per la singola richiesta | **No** — gira nell'infrastruttura del titolare/responsabile, nessun dato lascia il perimetro. Nessun sub-processor terzo coinvolto. |
| Tesseract OCR | Self-hosted, stesso container backend | Immagine della pagina scansionata | **No** — locale, nessuna chiamata esterna |
| SMTP (invio email: inviti, notifiche, digest settimanale) | Provider configurato da `MAIL_HOST`/`MAIL_PORT` (Gmail SMTP di default in `.env.example`, sostituibile) | Indirizzo email destinatario, contenuto della notifica | Dipende dal provider scelto in produzione — **da specificare per ogni deployment**, non è un valore fisso di BCM |

**Deployment di produzione (bcm.donatocorbacio.dev), dal 2026-10-21** — gli
stessi sotto-responsabili elencati nell'Informativa pubblica (`/privacy`) e
autorizzati dai Termini di servizio (`/termini`, sez. 7):

| Servizio | Ruolo | Dati che riceve | Extra-UE? |
|---|---|---|---|
| Oracle Cloud Infrastructure, regione `eu-milan-1` | Hosting VM, database, upload, backup off-site (bucket `bcm-backups`, cancellazione automatica entro 10/35 giorni) | Tutti | **No** — Italia |
| Brevo (Sendinblue SAS, Francia) | SMTP transazionale (`smtp-relay.brevo.com`), dominio `donatocorbacio.dev` autenticato DKIM/DMARC | Indirizzo destinatario, contenuto della notifica | **No** — UE |
| Stripe (Stripe Payments Europe Ltd, Irlanda) | Abbonamenti e pagamenti, solo piani a pagamento (oggi solo sandbox) | Dati di fatturazione dell'organizzazione; carta gestita solo da Stripe | Possibile verso USA, con DPF/SCC di Stripe |
| CrowdSec (CrowdSec SAS, Francia) | Titolare autonomo, non sotto-responsabile: rete di reputazione degli IP | Solo IP, tipo di attacco e ora degli indirizzi che attaccano; mai dati dei clienti | Possibile, con SCC di CrowdSec |

Non ci sono chiamate a servizi SaaS terzi (nessun Textract, nessun Bedrock,
nessuna AI di terze parti) — è stata una decisione esplicita del progetto
(vedi cronologia commit "AWS removed, PDFBox + Ollama integrated").

## 5. Conservazione e cancellazione

- **Documenti**: nessuna scadenza automatica; cancellati esplicitamente
  tramite `DELETE /contracts/{id}/documents/{docId}` (cascata su riga DB +
  file fisico via `LocalStorageService`).
- **File di pagamento SEPA** (`SepaPaymentService`, contengono IBAN/BIC in
  chiaro del titolare e del fornitore): purge automatico giornaliero (job
  schedulato alle 3:30, `SepaPaymentRetentionService`, dal 2026-10-01) delle
  righe/file più vecchi di `SEPA_PAYMENT_RETENTION_DAYS` (default 730 giorni
  / 2 anni, in linea con la conservazione fiscale italiana dei documenti di
  pagamento — più lungo dei 180 giorni degli audit log perché è un dato di
  natura diversa). Prima di questa data non c'era alcuna scadenza.
- **Utenti/responsabili**: cancellabili tramite `DELETE /users/{id}` e
  `DELETE /managers/{id}`. Lo storico contratti (`contract_history`) resta
  per obblighi fiscali/contrattuali: dalla V34, cancellare l'utente
  anonimizza il riferimento (`modified_by` → `NULL`) invece di bloccare la
  cancellazione, la riga di storico (cosa è cambiato, quando) resta intatta.
  Gli `audit_logs` storici mantengono lo `username` come testo libero (non
  è un riferimento FK, quindi non blocca né si anonimizza automaticamente
  alla cancellazione) — coperti comunque dal purge a tempo sotto.
- **Log di audit**: purge automatico giornaliero (job schedulato alle 3:00,
  `AuditLogRetentionService`) delle righe più vecchie di
  `AUDIT_LOG_RETENTION_DAYS` (default 180 giorni / 6 mesi, configurabile).
- **Registrazioni non confermate** (`pending_registrations`): purge orario
  (`OrganizationRegistrationService.purgeExpired`, minuto 15 di ogni ora)
  delle righe con codice scaduto; cancellate subito alla conferma.
- **Prova di accettazione dei Termini** (`terms_acceptances`): 10 anni dalla
  fine del rapporto (prescrizione ordinaria, art. 2946 c.c.), anche dopo la
  cancellazione dell'account — è il motivo per cui non sta in `audit_logs`
  (purgata a 180 giorni). Il purge a 10 anni non è ancora implementato:
  nessuna riga lo raggiungerà prima del 2036, ma va aggiunto insieme alla
  cancellazione self-service dell'organizzazione.
- **Refresh token**: rotazione con rilevamento riuso, TTL configurato via
  JWT — vedi `docs/SECURITY.md`.
- **Organizzazione chiusa**: dati esportabili per 30 giorni, poi cancellati
  da `OrganizationPurgeService` (job giornaliero alle 2:00).
- **Registro tecnico delle richieste e segnalazioni di attacchi** (server):
  cancellati dopo 14 giorni. Copia cifrata off-site (`ops/backup/logs-offsite.sh`)
  nel bucket `bcm-backups`, prefisso `logs/`, cancellata dopo 180 giorni dalla
  regola di ciclo di vita del bucket (impostata dalla console OCI, non dal codice).
- **Backup**: bucket `bcm-backups` (Oracle, Milano), `daily/` 10 giorni,
  `weekly/` 35 giorni. Copia cifrata fuori Oracle sul computer del fornitore
  (`ops/backup/fetch-copy.sh`, mensile, `KEEP=3`): un dato cancellato sparisce
  anche da lì entro circa 3 mesi. Tutte le durate sono dichiarate nell'Informativa, sez. 5.

## 6. Diritti dell'interessato — cosa è già supportato

| Diritto | Supporto attuale |
|---|---|
| Accesso | I dati sono consultabili dall'organizzazione titolare via UI/API; il singolo interessato passa dalla propria organizzazione (o scrive al fornitore, che inoltra e assiste) |
| Rettifica | Sì, via UI (profilo utente, dati responsabile) |
| Cancellazione | Sì per utenti/responsabili (vedi sopra) e per l'intera organizzazione, self-service dalla pagina Organizzazione (cancellazione dopo 30 giorni); audit log a 180 giorni |
| Portabilità | Export ZIP completo dell'organizzazione (`GET /organizations/me/export`, solo ADMIN, Termini sez. 13, art. 20) |
| Opposizione/limitazione | Non applicabile in modo specifico — da gestire manualmente lato titolare |
| Reclamo | L'Informativa indica il diritto di reclamo al Garante (art. 77) |

## 7. Decisioni automatizzate (art. 22)

Il punteggio di rischio contrattuale e l'analisi delle clausole a rischio
**non sono decisioni automatizzate con effetti giuridici**: sono segnalazioni
a un revisore umano (manager/admin), mai un'azione automatica sul contratto.
Nessun contratto viene approvato, rifiutato o modificato senza intervento
umano — vedi il workflow di approvazione (`ContractWorkflowService`), che
richiede sempre un'azione esplicita di un utente con `can_approve_contracts`.

## 8. Misure tecniche di sicurezza (rimando)

Il dettaglio tecnico completo (cifratura, scoping multi-tenant, gestione
credenziali, rate limiting) è in `docs/SECURITY.md` — questo documento non lo
duplica, lo referenzia. In sintesi rilevante ai fini GDPR (art. 32):
tenant scoping testato (`CrossTenantAccessTest`), password in bcrypt, secret
TOTP cifrati AES-GCM, refresh token rotanti con rilevamento riuso, upload
limitati e validati (10MB, magic-byte PDF check, path traversal escluso per
costruzione). Dal 2026-10-01: controllo di integrità sull'IBAN del
fornitore prima di generare un pagamento SEPA (`Counterparty.verifiedIban`,
`SepaPaymentService`) — se l'IBAN in fattura differisce da quello già
verificato per quella controparte, la generazione è **bloccata**
(`IbanMismatchException`, HTTP 409) invece di procedere silenziosamente;
un cambio IBAN legittimo richiede un'azione esplicita separata
(`PATCH /counterparties/{id}/verified-iban`, solo ADMIN), loggata con
IBAN vecchio/nuovo mascherati (`CounterpartyService#confirmVerifiedIban`).
Mitiga le frodi per sostituzione IBAN (fatture compromesse o fornitori
impersonati), non sostituisce il mascheramento dell'IBAN (gap ancora
aperto, vedi sezione 9).

## 9. Gap noti (da chiudere prima di un trattamento su dati reali)

- [ ] Nessun registro dei trattamenti legale formale al di fuori di questo
      documento tecnico — un legale deve rivedere e formalizzare.
  - Nessuna DPIA (valutazione d'impatto) formale — probabilmente non
      obbligatoria per il volume/tipo di dati attuale, ma da valutare quando
      arriva il primo cliente reale.
  - Il purge della prova di accettazione dei Termini a 10 anni dalla fine
      del rapporto non è implementato (nessuna riga lo raggiunge prima del 2036).
  - ~~Export dei dati~~ — **chiuso**: export ZIP dell'organizzazione (sezione 6).
      Per il singolo interessato resta la richiesta tramite la propria organizzazione.
  - ~~Provider SMTP non scelto~~ — **chiuso**: Brevo (sezione 4).
  - ~~Nessun DPA~~ — **chiuso**: nomina e clausole art. 28.3 nella sezione 7 dei
      Termini, accettati con firma via codice email alla registrazione.
  - ~~Nessun mascheramento dell'IBAN~~ — **chiuso**: mascherato in tutte le
      risposte dell'API (sezione 2); per intero solo nei file SEPA, nell'export
      completo e nell'XML originale della fattura.
  - ~~Nessuna retention per i file di pagamento SEPA~~ — **chiuso
      2026-10-01**: `SepaPaymentRetentionService`, purge dopo
      `SEPA_PAYMENT_RETENTION_DAYS` (default 730 giorni). Vedi sezione 5.
  - ~~Nessun controllo su cambio IBAN di un fornitore~~ — **chiuso
      2026-10-01**: `Counterparty.verifiedIban` + blocco su mismatch in
      `SepaPaymentService` + audit dedicato su ogni conferma/cambio. Vedi
      sezione 8.
