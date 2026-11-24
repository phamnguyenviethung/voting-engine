package io.votee.credit.application;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.transaction.annotation.Transactional;

import io.votee.credit.domain.model.AccountId;
import io.votee.credit.domain.model.BalanceKey;
import io.votee.credit.domain.model.CampaignId;
import io.votee.credit.domain.model.CreditAccount;
import io.votee.credit.domain.model.PostedLedgerEntry;
import io.votee.credit.domain.model.Reservation;
import io.votee.credit.domain.model.ReservationRef;
import io.votee.credit.domain.repository.CreditAccountRepository;
import io.votee.credit.domain.repository.LedgerRepository;
import io.votee.credit.domain.repository.ReservationRepository;

/** Read-side use cases. */
public class CreditQueryService {
    private final CreditAccountRepository accounts;
    private final ReservationRepository reservations;
    private final LedgerRepository ledger;

    public CreditQueryService(CreditAccountRepository accounts, ReservationRepository reservations, LedgerRepository ledger) {
        this.accounts = accounts;
        this.reservations = reservations;
        this.ledger = ledger;
    }

    @Transactional(readOnly = true)
    public Optional<CreditAccount> account(String accountId, String campaignId) {
        return key(accountId, campaignId).flatMap(accounts::find);
    }

    @Transactional(readOnly = true)
    public List<PostedLedgerEntry> ledger(String accountId, String campaignId) {
        return key(accountId, campaignId).map(ledger::listByBalance).orElse(List.of());
    }

    @Transactional(readOnly = true)
    public Optional<Reservation> reservation(UUID reservationId) {
        return reservations.find(new ReservationRef.ById(reservationId));
    }

    /** An invalid id can never own a balance, so it matches nothing. */
    private static Optional<BalanceKey> key(String accountId, String campaignId) {
        return AccountId.tryParse(accountId).flatMap(a -> CampaignId.tryParse(campaignId).map(c -> new BalanceKey(a, c)));
    }
}
