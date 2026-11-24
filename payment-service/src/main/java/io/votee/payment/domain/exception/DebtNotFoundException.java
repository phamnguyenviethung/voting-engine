package io.votee.payment.domain.exception;

/** The debt does not exist (or belongs to someone else). */
public class DebtNotFoundException extends PaymentException {
    public DebtNotFoundException(String message) {
        super(message);
    }
}
