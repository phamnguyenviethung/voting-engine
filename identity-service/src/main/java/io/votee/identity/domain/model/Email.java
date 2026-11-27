package io.votee.identity.domain.model;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import io.votee.identity.domain.exception.InvalidInputException;

/**
 * A normalized (trimmed, lower-case) email address: the login of an account and where its mail goes.
 * {@link #canonical()} is the key that decides whether two addresses reach the same mailbox, so one
 * person cannot register the same mailbox twice through provider aliases.
 */
public record Email(String value) {
    private static final Pattern SHAPE = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    public static final int MAX_LENGTH = 254;

    /** Gmail ignores dots in the local part; googlemail.com is the same mailbox namespace. */
    private static final Set<String> GMAIL = Set.of("gmail.com", "googlemail.com");
    /**
     * Providers that deliver {@code name+tag@} to {@code name@}. Only these: on any other domain a "+"
     * may be part of a distinct mailbox. Outlook ignores the tag but keeps dots significant.
     */
    private static final Set<String> PLUS_ADDRESSING = Set.of("gmail.com", "googlemail.com", "outlook.com",
            "hotmail.com", "live.com", "msn.com", "icloud.com", "me.com", "mac.com", "proton.me", "protonmail.com",
            "fastmail.com");

    public Email {
        if (value == null) throw new InvalidInputException("email is required");
        value = value.trim().toLowerCase(Locale.ROOT);
        if (value.length() > MAX_LENGTH || !SHAPE.matcher(value).matches()) {
            throw new InvalidInputException("email is not valid");
        }
    }

    public String domain() {
        return value.substring(value.lastIndexOf('@') + 1);
    }

    /** Hides most of the local part while keeping enough for the owner to recognize their mailbox. */
    public String masked() {
        int at = value.lastIndexOf('@');
        String local = value.substring(0, at);
        String domain = value.substring(at + 1);
        if (local.length() <= 1) return "***@" + domain;
        return local.charAt(0) + "***@" + domain;
    }

    /**
     * The mailbox this address delivers to: the provider's tag removed where the provider supports
     * tags, and for Gmail the dots removed and googlemail.com folded into gmail.com.
     */
    public String canonical() {
        String domain = domain();
        String local = value.substring(0, value.lastIndexOf('@'));
        if (PLUS_ADDRESSING.contains(domain)) {
            int plus = local.indexOf('+');
            if (plus > 0) local = local.substring(0, plus);
        }
        if (GMAIL.contains(domain)) {
            local = local.replace(".", "");
            domain = "gmail.com";
        }
        return local + "@" + domain;
    }

    @Override
    public String toString() {
        return value;
    }
}
