-- Email and in-app notification of a reminder succeed or fail apart
-- (ContractSchedulerService): each channel is retried on its own.
-- email_status: PENDING is written before the email is handed to the mail
-- server; SENT or FAILED after. A PENDING that stays means the outcome is
-- unknown (a stop before or after sending, or the outcome not written): the
-- email is sent again, a lost reminder costing more than a duplicate.
-- app_notified_at is written in the transaction that creates the notification.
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
