package io.votee.identity.domain.model;

import java.util.Locale;
import java.util.regex.Pattern;

import io.votee.identity.domain.exception.InvalidInputException;

/** A normalized (trimmed, lower-case) email address: the unique login of an account. */
public record Email(String value) {
    private static final Pattern SHAPE = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    public static final int MAX_LENGTH = 254;

    public Email {
        if (value == null) throw new InvalidInputException("email is required");
        value = value.trim().toLowerCase(Locale.ROOT);
        if (value.length() > MAX_LENGTH || !SHAPE.matcher(value).matches()) {
            throw new InvalidInputException("email is not valid");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
