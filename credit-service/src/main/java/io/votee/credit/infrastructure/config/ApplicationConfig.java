package io.votee.credit.infrastructure.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.votee.credit.application.CreditQueryService;
import io.votee.credit.application.GrantCreditService;
import io.votee.credit.application.RefundCreditService;
import io.votee.credit.application.ReservationExpiryService;
import io.votee.credit.application.ReserveCreditService;
import io.votee.credit.application.SettleReservationService;
import io.votee.credit.application.port.AttemptResolutionPort;
import io.votee.credit.application.port.Clock;
import io.votee.credit.domain.repository.CreditAccountRepository;
import io.votee.credit.domain.repository.LedgerRepository;
import io.votee.credit.domain.repository.ReservationRepository;

/** Composition root: wires the application services (plain classes, no component scanning). */
@Configuration(proxyBeanMethods = false)
class ApplicationConfig {

    @Bean
    GrantCreditService grantCreditService(CreditAccountRepository accounts, LedgerRepository ledger, Clock clock) {
        return new GrantCreditService(accounts, ledger, clock);
    }

    @Bean
    RefundCreditService refundCreditService(CreditAccountRepository accounts, LedgerRepository ledger, Clock clock) {
        return new RefundCreditService(accounts, ledger, clock);
    }

    @Bean
    ReserveCreditService reserveCreditService(CreditAccountRepository accounts, ReservationRepository reservations,
                                              LedgerRepository ledger, Clock clock) {
        return new ReserveCreditService(accounts, reservations, ledger, clock);
    }

    @Bean
    SettleReservationService settleReservationService(CreditAccountRepository accounts, ReservationRepository reservations,
                                                      LedgerRepository ledger, Clock clock) {
        return new SettleReservationService(accounts, reservations, ledger, clock);
    }

    @Bean
    ReservationExpiryService reservationExpiryService(ReservationRepository reservations, SettleReservationService settlements,
                                                      AttemptResolutionPort resolutions, Clock clock, CreditProperties props) {
        return new ReservationExpiryService(reservations, settlements, resolutions, clock, props.recheckDelay());
    }

    @Bean
    CreditQueryService creditQueryService(CreditAccountRepository accounts, ReservationRepository reservations,
                                          LedgerRepository ledger) {
        return new CreditQueryService(accounts, reservations, ledger);
    }
}
