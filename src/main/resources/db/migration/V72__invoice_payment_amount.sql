-- ImportoPagamento of a single payment: what the supplier asks to be paid.
-- With a withholding (ritenuta d'acconto) or split payment it is less than
-- the total, and the SEPA file paid the total: 1,220 euro on an invoice asking
-- for 1,020. NULL without payment terms, with instalments, or not read yet
-- (InvoiceInstallmentsBackfill reads the stored XML at startup).

ALTER TABLE electronic_invoices
    ADD COLUMN payment_amount DECIMAL(15,2) NULL AFTER payment_installments,
    ADD CONSTRAINT chk_electronic_invoices_payment_amount CHECK (payment_amount IS NULL OR payment_amount >= 0);
