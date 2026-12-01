-- One local-model reading of a document's renewal terms (ContractTermsAnalysisService),
-- queued because it takes about a minute on the server's CPU. Keyed by the
-- document and the SHA-256 of its text: the same text is never read twice.
-- result_json holds only checked values and their short quotes from the
-- contract, never the contract text. Goes with its document (ON DELETE
-- CASCADE) and with its organization (OrganizationPurgeService).
CREATE TABLE contract_terms_analyses (
    id            CHAR(36)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    org_id        CHAR(36)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    document_id   CHAR(36)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    text_sha256   CHAR(64)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status        VARCHAR(16)  NOT NULL,
    model         VARCHAR(64)  NOT NULL,
    result_json   LONGTEXT     NULL,
    error_code    VARCHAR(40)  NULL,
    requested_at  DATETIME(6)  NOT NULL,
    started_at    DATETIME(6)  NULL,
    finished_at   DATETIME(6)  NULL,
    version       BIGINT       NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uq_terms_analysis_document_text UNIQUE (document_id, text_sha256),
    CONSTRAINT fk_terms_analysis_document FOREIGN KEY (document_id)
        REFERENCES contract_documents (id) ON DELETE CASCADE,
    CONSTRAINT chk_terms_analysis_status CHECK (status IN ('PENDING', 'RUNNING', 'DONE', 'FAILED')),
    INDEX idx_terms_analysis_queue (status, requested_at),
    INDEX idx_terms_analysis_org (org_id)
);
