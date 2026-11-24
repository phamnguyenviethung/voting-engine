package io.votee.identity.domain.model;

import java.util.regex.Pattern;

/** The opaque id of a guest: 128 random bits, kept in an httpOnly cookie and used as the token subject. */
public record GuestId(String value) {
    public static final String PREFIX = "g_";
    private static final Pattern SHAPE = Pattern.compile("^g_[A-Za-z0-9_-]{22}$");

    public GuestId {
        if (value == null || !SHAPE.matcher(value).matches()) throw new IllegalArgumentException("not a guest id");
    }

    public static boolean isWellFormed(String candidate) {
        return candidate != null && SHAPE.matcher(candidate).matches();
    }

    @Override
    public String toString() {
        return value;
    }
}
