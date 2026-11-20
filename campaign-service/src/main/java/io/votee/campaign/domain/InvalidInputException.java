package io.votee.campaign.domain;

/** Malformed command input (as opposed to a command not allowed in the current state). */
public class InvalidInputException extends LifecycleException {
    public InvalidInputException(String message) {
        super(message);
    }
}
