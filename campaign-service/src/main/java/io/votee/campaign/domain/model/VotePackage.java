package io.votee.campaign.domain.model;

import java.util.UUID;
import java.util.regex.Pattern;

import io.votee.campaign.domain.exception.InvalidInputException;

/**
 * A bundle of credits sold for one campaign (ADR-0011). The price is in minor currency units.
 * Packages are campaign configuration: payment-service reads them and snapshots the price into
 * each order, so changing a package never changes an order that already exists.
 */
public record VotePackage(UUID packageId, UUID campaignId, String name, long price, String currency, long credits,
                          boolean active) {
    public static final long MAX_PRICE = 1_000_000_000L;
    public static final long MAX_CREDITS = 1_000_000L;
    private static final Pattern CURRENCY = Pattern.compile("^[A-Z]{3}$");

    public VotePackage {
        if (name == null || name.isBlank() || name.length() > 100) throw new InvalidInputException("name must be 1-100 characters");
        if (price < 1 || price > MAX_PRICE) throw new InvalidInputException("price must be between 1 and " + MAX_PRICE + " (minor units)");
        if (currency == null || !CURRENCY.matcher(currency).matches()) throw new InvalidInputException("currency must be a 3-letter upper-case code");
        if (credits < 1 || credits > MAX_CREDITS) throw new InvalidInputException("credits must be between 1 and " + MAX_CREDITS);
    }

    public VotePackage changed(String newName, long newPrice, String newCurrency, long newCredits, boolean newActive) {
        return new VotePackage(packageId, campaignId, newName, newPrice, newCurrency, newCredits, newActive);
    }
}
