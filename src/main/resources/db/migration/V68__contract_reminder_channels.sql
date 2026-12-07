-- Email and in-app notification of a reminder succeed or fail apart
-- (ContractSchedulerService): each channel is retried on its own.
-- email_status: PENDING is written before the email is handed to the mail
-- server; SENT or FAILED after. A PENDING that stays means the outcome
-- could not be recorded: the email most likely went, and is not sent again.
-- Rows written by V66 had their in-app notification on the first try.
ALTER TABLE contract_reminders
    ADD COLUMN email_status    VARCHAR(16) NULL,
    ADD COLUMN app_notified_at DATETIME(6) NULL;

UPDATE contract_reminders
   SET email_status = IF(email_sent_at IS NULL, 'FAILED', 'SENT'),
       app_notified_at = last_attempt_at;

ALTER TABLE contract_reminders
    MODIFY COLUMN email_status VARCHAR(16) NOT NULL,
    ADD CONSTRAINT chk_contract_reminder_email_status CHECK (email_status IN ('PENDING', 'SENT', 'FAILED'));
