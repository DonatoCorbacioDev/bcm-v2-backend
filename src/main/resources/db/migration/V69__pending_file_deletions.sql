-- Stored files whose rows are gone but which may still be on disk
-- (StoredFileDeletions): a contract document, an invoice or a SEPA file
-- deleted by a user or by retention. Written in the same transaction that
-- deletes the row, removed once the file is gone; until then the nightly job
-- tries again. Also a file written for rows that rolled back, when removing it
-- failed. No organization column: the path holds it, and purging an
-- organization removes its whole folder (the next retry then finds nothing).
CREATE TABLE pending_file_deletions (
    storage_path    VARCHAR(512)  NOT NULL,
    attempts        INT           NOT NULL DEFAULT 0,
    created_at      DATETIME(6)   NOT NULL,
    last_attempt_at DATETIME(6)   NULL,
    PRIMARY KEY (storage_path)
);
