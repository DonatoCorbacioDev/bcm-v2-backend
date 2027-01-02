-- How many payments the invoice asks for (FatturaPA DatiPagamento >
-- DettaglioPagamento, each with its own amount and due date). With more than
-- one the invoice is paid in instalments: the SEPA file, which transfers the
-- whole total, refuses it, or everything would be paid on the first date.
-- 0 when the invoice states no payment terms. Null for existing invoices
-- until InvoiceInstallmentsBackfill reads them from their stored XML.

ALTER TABLE electronic_invoices
    ADD COLUMN payment_installments INT NULL AFTER payment_method,
    ADD CONSTRAINT chk_electronic_invoices_payment_installments
        CHECK (payment_installments IS NULL OR payment_installments >= 0);
