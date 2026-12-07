package io.votee.identity.application;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.springframework.transaction.annotation.Transactional;

import io.votee.identity.application.port.Clock;
import io.votee.identity.application.port.SmsSender;
import io.votee.identity.domain.exception.AccountNotFoundException;
import io.votee.identity.domain.exception.InvalidVerificationCodeException;
import io.votee.identity.domain.exception.PhoneAlreadyVerifiedException;
import io.votee.identity.domain.exception.PhoneUnavailableException;
import io.votee.identity.domain.model.Account;
import io.votee.identity.domain.model.PhoneNumber;
import io.votee.identity.domain.model.VerificationPurpose;
import io.votee.identity.domain.repository.AccountRepository;

/**
 * Binds a proven phone to an account, which raises it to VERIFIED_ACCOUNT. A phone belongs to one account, and the
 * binding is permanent: it can be neither removed nor replaced, so one phone can never be moved between accounts to
 * mint verified accounts (and fresh vote quotas). The new level reaches tokens on the next refresh.
 */
public class PhoneVerificationService {
    private static final String UNAVAILABLE = "this phone cannot be added to this account";

    private final AccountRepository accounts;
    private final VerificationCodes codes;
    private final SmsSender sms;
    private final Clock clock;

    public PhoneVerificationService(AccountRepository accounts, VerificationCodes codes, SmsSender sms, Clock clock) {
        this.accounts = accounts;
        this.codes = codes;
        this.sms = sms;
        this.clock = clock;
    }

    /** Sends a code to the phone; returns how long it is valid. */
    @Transactional
    public Duration requestCode(UUID accountId, String phone) {
        PhoneNumber number = PhoneNumber.parse(phone);
        Account account = lockWithoutPhone(accountId);
        Instant now = clock.now();
        if (!accounts.phoneAvailable(number, accountId)) {
            throw new PhoneUnavailableException(UNAVAILABLE);
        }
        String code = codes.issue(account, VerificationPurpose.PHONE_VERIFICATION, number.value(), now);
        sms.sendVerificationCode(number, code, codes.validity());
        return codes.validity();
    }

    /** Binds the phone the newest code was sent to. A wrong guess still counts, hence no rollback for it. */
    @Transactional(noRollbackFor = InvalidVerificationCodeException.class)
    public Account confirm(UUID accountId, String code) {
        Instant now = clock.now();
        Account account = lockWithoutPhone(accountId);
        PhoneNumber number = new PhoneNumber(codes.check(accountId, VerificationPurpose.PHONE_VERIFICATION, code, now).target());
        Account updated = account.withPhone(number);
        if (!accounts.bindPhone(updated, now)) throw new PhoneUnavailableException(UNAVAILABLE);
        return updated;
    }

    private Account lockWithoutPhone(UUID accountId) {
        Account account = accounts.lockById(accountId)
                .orElseThrow(() -> new AccountNotFoundException("account " + accountId + " does not exist"));
        if (account.phone() != null) {
            throw new PhoneAlreadyVerifiedException("the account already has a verified phone, which cannot be changed");
        }
        return account;
    }
}
