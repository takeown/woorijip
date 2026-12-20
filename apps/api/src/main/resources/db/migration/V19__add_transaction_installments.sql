ALTER TABLE transactions
    ADD COLUMN installment_months INTEGER,
    ADD CONSTRAINT transactions_installment_details_check
        CHECK (
            installment_months IS NULL
            OR (installment_months >= 2 AND payment_method = 'CARD' AND stored_value_account_id IS NULL)
        );
