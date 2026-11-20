package io.votee.campaign.domain.exception;

/** A command that is not allowed in the campaign's current state. */
public class LifecycleException extends RuntimeException {
    public LifecycleException(String message) {
        super(message);
    }
}
