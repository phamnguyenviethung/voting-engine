package io.votee.platform.events;

/** An event that can never be processed. It is dead-lettered instead of retried. */
public class PoisonEventException extends RuntimeException {
    public PoisonEventException(String message) {
        super(message);
    }

    public PoisonEventException(String message, Throwable cause) {
        super(message, cause);
    }
}
