package io.votee.identity.domain.model;

import java.util.regex.Pattern;

import io.votee.identity.domain.exception.InvalidInputException;

/**
 * A Vietnamese mobile number in E.164 form ({@code +84} and nine digits starting with 3, 5, 7, 8 or 9).
 * Only Vietnamese mobile numbers are accepted, which also keeps verification texts away from premium
 * international ranges that SMS pumping relies on.
 */
public record PhoneNumber(String value) {
    private static final Pattern E164_VN_MOBILE = Pattern.compile("^\\+84[35789]\\d{8}$");

    public PhoneNumber {
        if (value == null || !E164_VN_MOBILE.matcher(value).matches()) {
            throw new InvalidInputException("phone must be a Vietnamese mobile number");
        }
    }

    /** Accepts {@code 0912345678}, {@code 84912345678} and {@code +84912345678}, with spaces, dots or dashes. */
    public static PhoneNumber parse(String input) {
        if (input == null) throw new InvalidInputException("phone is required");
        String digits = input.trim().replaceAll("[\\s.\\-()]", "");
        if (digits.startsWith("+84")) return new PhoneNumber(digits);
        if (digits.startsWith("84") && digits.length() == 11) return new PhoneNumber("+" + digits);
        if (digits.startsWith("0") && digits.length() == 10) return new PhoneNumber("+84" + digits.substring(1));
        return new PhoneNumber(digits);
    }

    /** For display to the owner: the last three digits only. */
    public String masked() {
        return "+84******" + value.substring(value.length() - 3);
    }

    @Override
    public String toString() {
        return masked();
    }
}
