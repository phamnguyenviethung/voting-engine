package io.votee.credit.application;

import java.time.Instant;

import org.springframework.transaction.annotation.Transactional;

import io.votee.credit.application.port.Clock;
import io.votee.credit.domain.exception.GrantNotFoundException;
import io.votee.credit.domain.model.BalanceKey;
import io.votee.credit.domain.model.LedgerEntry;
import io.votee.credit.domain.model.LedgerEntryType;
import io.votee.credit.domain.model.PaymentReference;
import io.votee.credit.domain.repository.CreditAccountRepository;
import io.votee.credit.domain.repository.LedgerRepository;

/**
 * Takes back the unspent part of a paid order (ADR-0012). The refund is
 * min(credits granted by the order, current available balance of that account and campaign):
 * spent and reserved credit is never refunded, and the balance never goes negative because the
 * debit is one conditional statement.
 *
 * <p>Idempotent by order id: each order has one refund decision. The balance row is locked
 * first, so concurrent requests for one order serialize and only the first one debits; the
 * others return the recorded decision.
 */
public class RefundCreditService {
    private final CreditAccountRepository accounts;
    private final LedgerRepository ledger;
    private final Clock clock;

    public RefundCreditService(CreditAccountRepository accounts, LedgerRepository ledger, Clock clock) {
        this.accounts = accounts;
        this.ledger = ledger;
        this.clock = clock;
    }

    /** {@code created} is false when the order had already been refunded and the same answer is returned. */
    public record Result(String orderId, BalanceKey key, long granted, long refunded, boolean created) {}

    @Transactional
    public Result refund(String orderId) {
        var payment = new PaymentReference(orderId);
        LedgerEntry grant = ledger.find(LedgerEntryType.GRANT, payment.ledgerReference())
                .orElseThrow(() -> new GrantNotFoundException("no grant for order " + orderId));
        BalanceKey key = grant.key();
        long granted = grant.availableDelta();

        accounts.lock(key);
        var existing = ledger.find(LedgerEntryType.REFUND, payment.refundLedgerReference());
        if (existing.isPresent()) {
            return new Result(orderId, key, granted, -existing.get().availableDelta(), false);
        }
        Instant now = clock.now();
        long refunded = accounts.debitUpTo(key, granted, now);
        ledger.append(LedgerEntry.refund(key, refunded, payment), now);
        return new Result(orderId, key, granted, refunded, true);
    }
}
