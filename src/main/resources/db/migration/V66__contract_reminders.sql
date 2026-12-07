-- Which deadline reminder went out for which contract (ContractSchedulerService):
-- one row per contract, kind (end date or notice deadline), date and threshold
-- (30, 14, 7 or 1 day). A threshold missed because the server was down, or
-- whose email failed, is sent on a later run while the row says it hasn't gone
-- out yet; the unique key stops a reminder going out twice. Goes with its
-- contract (ON DELETE CASCADE) and with its organization (OrganizationPurgeService).
CREATE TABLE contract_reminders (
    id              CHAR(36)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    org_id          CHAR(36)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    contract_id     CHAR(36)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    kind            VARCHAR(16)  NOT NULL,
    target_date     DATE         NOT NULL,
    threshold_days  INT          NOT NULL,
    attempts        INT          NOT NULL,
    email_sent_at   DATETIME(6)  NULL,
    last_attempt_at DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uq_contract_reminder UNIQUE (contract_id, kind, target_date, threshold_days),
    CONSTRAINT fk_contract_reminder_contract FOREIGN KEY (contract_id)
        REFERENCES contracts (id) ON DELETE CASCADE,
    CONSTRAINT chk_contract_reminder_kind CHECK (kind IN ('EXPIRY', 'NOTICE_DEADLINE')),
    INDEX idx_contract_reminder_org (org_id)
);
