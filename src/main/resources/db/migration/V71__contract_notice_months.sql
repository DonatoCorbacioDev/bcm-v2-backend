-- The notice in calendar months, when the contract states it in months
-- ("tre mesi prima della scadenza"). Stored as days it was 90 days, and the
-- deadline fell two days after the one the public calculator and the contract
-- give (31 October: 2 August instead of 31 July). A contract uses one unit:
-- notice_months or notice_days, never both. Existing contracts keep their days.

ALTER TABLE contracts
    ADD COLUMN notice_months INT NULL AFTER notice_days,
    ADD CONSTRAINT chk_contracts_notice_months CHECK (notice_months IS NULL OR notice_months BETWEEN 1 AND 120),
    ADD CONSTRAINT chk_contracts_notice_one_unit CHECK (notice_days IS NULL OR notice_months IS NULL);
