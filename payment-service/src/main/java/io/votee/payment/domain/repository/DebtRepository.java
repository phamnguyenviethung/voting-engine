package io.votee.payment.domain.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.votee.payment.domain.model.Debt;

public interface DebtRepository {
    /** One debt per disputed order; false if it already exists (a repeated dispute). */
    boolean insertIfAbsent(Debt debt, Instant now);

    Optional<Debt> find(UUID id);

    Optional<Debt> findOpen(String accountId, UUID campaignId);

    List<Debt> listByAccount(String accountId);

    /** Settles an OPEN debt; false if it was not open. */
    boolean settle(UUID debtId, UUID settlementOrderId, Instant now);
}
