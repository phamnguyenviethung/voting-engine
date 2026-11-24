package io.votee.credit.domain.model;

/** Current balance of an account in one campaign. Both amounts are never negative (enforced by the database). */
public record CreditAccount(BalanceKey key, long available, long reserved) {
}
