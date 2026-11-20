package io.votee.credit.application;

import java.time.Instant;

import org.springframework.transaction.annotation.Transactional;

import io.votee.credit.application.port.Clock;
import io.votee.credit.domain.exception.PaymentReferenceReusedException;
import io.votee.credit.domain.model.AccountId;
import io.votee.credit.domain.model.CreditAccount;
import io.votee.credit.domain.model.CreditAmount;
import io.votee.credit.domain.model.LedgerEntry;
import io.votee.credit.domain.model.PaymentReference;
import io.votee.credit.domain.repository.CreditAccountRepository;
import io.votee.credit.domain.repository.LedgerRepository;

/** Records a confirmed payment as credit. Idempotent by payment reference. */
public class GrantCreditService {
    private final CreditAccountRepository accounts;
    private final LedgerRepository ledger;
    private final Clock clock;

    public GrantCreditService(CreditAccountRepository accounts, LedgerRepository ledger, Clock clock) {
        this.accounts = accounts;
        this.ledger = ledger;
        this.clock = clock;
    }

    @Transactional
    public CreditAccount grant(String accountId, long amount, String paymentReference) {
        var account = new AccountId(accountId);
        var credits = new CreditAmount(amount);
        var payment = new PaymentReference(paymentReference);
        Instant now = clock.now();
        accounts.createIfAbsent(account, now);

        LedgerEntry entry = LedgerEntry.grant(account, credits, payment);
        if (ledger.appendIfAbsent(entry, now)) {
            accounts.credit(account, credits, now);
        } else {
            LedgerEntry previous = ledger.findGrant(entry.reference()).orElseThrow();
            if (!previous.sameGrantAs(entry)) {
                throw new PaymentReferenceReusedException("payment_reference was already used for a different grant");
            }
        }
        return accounts.find(account).orElseThrow();
    }
}
