package io.votee.identity.application;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.springframework.transaction.annotation.Transactional;

import io.votee.identity.application.port.Clock;
import io.votee.identity.application.port.SmsSender;
import io.votee.identity.domain.exception.AccountNotFoundException;
import io.votee.identity.domain.exception.InvalidInputException;
import io.votee.identity.domain.exception.InvalidVerificationCodeException;
import io.votee.identity.domain.exception.PhoneUnavailableException;
import io.votee.identity.domain.model.Account;
import io.votee.identity.domain.model.PhoneNumber;
import io.votee.identity.domain.model.VerificationPurpose;
import io.votee.identity.domain.repository.AccountRepository;

/**
 * Binds a proven phone to an account, which raises it to VERIFIED_ACCOUNT. A phone belongs to one account at a
 * time, and a released phone stays in quarantine for other accounts, so moving one phone between accounts
 * cannot mint verified accounts (and fresh vote quotas). The new level reaches tokens on the next refresh.
 */
public class PhoneVerificationService {
    private static final String UNAVAILABLE = "this phone cannot be added to this account";

    private final AccountRepository accounts;
    private final VerificationCodes codes;
    private final SmsSender sms;
    private final VerificationPolicy policy;
    private final Clock clock;

    public PhoneVerificationService(AccountRepository accounts, VerificationCodes codes, SmsSender sms, VerificationPolicy policy,
                                    Clock clock) {
        this.accounts = accounts;
        this.codes = codes;
        this.sms = sms;
        this.policy = policy;
        this.clock = clock;
    }

    /** Sends a code to the phone; returns how long it is valid. */
    @Transactional
    public Duration requestCode(UUID accountId, String phone) {
        PhoneNumber number = PhoneNumber.parse(phone);
        Account account = lock(accountId);
        if (number.equals(account.phone())) throw new InvalidInputException("this phone is already verified on the account");
        Instant now = clock.now();
        if (!accounts.phoneAvailable(number, accountId, now.minus(policy.phoneQuarantine()))) {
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
        Account account = lock(accountId);
        PhoneNumber number = new PhoneNumber(codes.check(accountId, VerificationPurpose.PHONE_VERIFICATION, code, now).target());
        if (account.phone() != null && !account.phone().equals(number)) accounts.recordPhoneRelease(accountId, account.phone(), now);
        Account updated = account.withPhone(number);
        if (!accounts.bindPhone(updated, now, now.minus(policy.phoneQuarantine()))) throw new PhoneUnavailableException(UNAVAILABLE);
        return updated;
    }

    /** Removes the phone; the account drops to ACCOUNT. A no-op without a phone. */
    @Transactional
    public Account remove(UUID accountId) {
        Account account = lock(accountId);
        if (account.phone() == null) return account;
        Instant now = clock.now();
        Account updated = account.withoutPhone();
        accounts.recordPhoneRelease(accountId, account.phone(), now);
        accounts.clearPhone(updated, now);
        return updated;
    }

    private Account lock(UUID accountId) {
        return accounts.lockById(accountId).orElseThrow(() -> new AccountNotFoundException("account " + accountId + " does not exist"));
    }
}
