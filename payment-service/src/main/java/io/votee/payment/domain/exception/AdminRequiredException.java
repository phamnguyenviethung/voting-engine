package io.votee.payment.domain.exception;

/** An administrator endpoint was called without the ADMIN role. */
public class AdminRequiredException extends PaymentException {
    public AdminRequiredException() {
        super("the ADMIN role is required");
    }
}
