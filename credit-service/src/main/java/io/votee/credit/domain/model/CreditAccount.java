package io.votee.credit.domain.model;

/** Current balance of an account. Both amounts are never negative (enforced by the database). */
public record CreditAccount(AccountId accountId, long available, long reserved) {
}
