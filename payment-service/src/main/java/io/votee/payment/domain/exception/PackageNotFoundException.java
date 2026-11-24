package io.votee.payment.domain.exception;

/** The vote package does not exist in that campaign. */
public class PackageNotFoundException extends PaymentException {
    public PackageNotFoundException(String message) {
        super(message);
    }
}
