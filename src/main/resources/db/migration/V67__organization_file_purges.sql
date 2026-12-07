-- Files of a deleted organization not yet removed (OrganizationPurgeService).
-- Written in the same transaction that deletes the organization's rows, and
-- removed once its files are gone; until then the nightly job tries again, and
-- the "organization deleted" email waits for it. Holds the name and the admin
-- addresses only for that email, and only until it goes out. No foreign key:
-- the organization row is already gone. purged_org_id, not organization_id:
-- this row outlives the organization on purpose (OrganizationPurgeIT checks
-- that nothing named organization_id survives it).
CREATE TABLE organization_file_purges (
    purged_org_id     CHAR(36)      CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    legacy_id         BIGINT        NULL,
    organization_name VARCHAR(255)  NOT NULL,
    admin_emails      TEXT          NULL,
    attempts          INT           NOT NULL DEFAULT 0,
    created_at        DATETIME(6)   NOT NULL,
    last_attempt_at   DATETIME(6)   NULL,
    PRIMARY KEY (purged_org_id)
);
