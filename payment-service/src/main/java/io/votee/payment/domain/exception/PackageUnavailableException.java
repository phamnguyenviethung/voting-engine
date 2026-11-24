package io.votee.payment.domain.exception;

/** The vote package is not on sale. */
public class PackageUnavailableException extends PaymentException {
    public PackageUnavailableException(String message) {
        super(message);
    }
}
