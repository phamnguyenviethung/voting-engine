# ADR-0015: Identity verification and abuse limits

- Status: Accepted. Implemented in identity-service and the gateway (2026-11-25)
- Date: 2026-11-25

## Context
ADR-0010 made accounts the owners of paid votes and let a campaign require `VERIFIED_ACCOUNT`. In practice three
things were still open:

- An account reached `ACCOUNT` without proving anything. Gmail aliases (`a.b+x@gmail.com`) let one mailbox register
  many accounts, and each account gets its own free quota.
- Nothing raised an account to `VERIFIED_ACCOUNT` except an operator.
- Nothing limited password guesses or code sends except the gateway's 100 requests a second per address. That bucket
  was keyed on the full address, and with IPv6 one subscriber holds a whole /64.

A review of a common anti-fraud checklist for voting systems kept the measures that make a fake account cost more
and rejected the ones that rely on client-reported signals, which a script controls (device fingerprints, behavioral
telemetry, request signatures in JavaScript). It also rejected shadow banning: a `201` that does not count would break
the guarantee that a success response means the vote is stored. Fraud is handled after the fact by invalidating votes
(ADR-0009).

## Decision
- **Email verification.** Registration stores the account unverified and mails a six-digit code. Login answers
  `403 EMAIL_NOT_VERIFIED` until the code is entered (`POST /v1/accounts/email-verification`). Login checks the
  password first, so this answer reveals nothing to someone who does not already know the password. Accounts that
  existed before this change are marked verified.
- **Canonical email.** The typed address is kept for delivery. Uniqueness and login use `email_canonical`:
  - the `+tag` is dropped for providers that deliver tags to the base mailbox (Gmail, Outlook and Hotmail, iCloud,
    Proton, Fastmail);
  - Gmail also ignores dots and folds `googlemail.com` into `gmail.com`;
  - Outlook keeps dots significant, and other domains are left alone.

  The rule lives in `Email.canonical()`. The backfill of existing rows is a Java migration that calls the same method,
  so the rule exists only once.
- **Disposable domains** (configured, subdomains included) cannot register (`400 EMAIL_DOMAIN_NOT_ALLOWED`).
- **Unverified registrations expire.** A registration that never verified gives its mailbox back after 24 hours: a new
  registration of the same mailbox replaces it. Otherwise anyone could block a mailbox by registering it first. Such an
  account never logged in, voted or paid.
- **Login lockout.** Each login claims an attempt with a conditional `UPDATE` *before* the password is checked, so
  parallel guesses cannot exceed the limit. Five attempts without a success lock the account for 15 minutes. While
  locked, even the right password gets `401 INVALID_CREDENTIALS`, the same answer as a wrong password or an unknown
  email. A success resets the count.
- **Phone verification raises the level.** An account binds a Vietnamese mobile number with a code sent by SMS:
  - `POST /v1/accounts/me/phone` sends the code, and `POST /v1/accounts/me/phone/verification` confirms it, which
    makes the account `VERIFIED_ACCOUNT`. Tokens carry the new level from the next refresh, as with any access change.
  - A phone belongs to one account (unique index).
  - `DELETE /v1/accounts/me/phone` drops the account back to `ACCOUNT`.
  - A released phone stays in **quarantine** for other accounts for 30 days, so one phone cannot verify a series of
    accounts, each with its own fresh quota.

  identity-service does not know about campaigns, so the rule is time-based, not "while a campaign runs".
- **Codes.**
  - Only `SHA-256(challenge_id:code)` is stored. A code lives 10 minutes, accepts 5 guesses (claimed atomically before
    the comparison), is used once, and only the newest code of an account and channel counts.
  - Sends are limited by a 60-second cooldown per account and channel (exact, under the account's row lock), and by
    5 per account and channel per day and 5 per target per day.
  - For SMS there is also a global daily budget. SMS pumping turns a send endpoint into a cost attack, and only
    `+84` mobile numbers are accepted.
  - Counters use the conditional upsert of ADR-0004. A refused send rolls back what it had claimed. Days are counted
    in `Asia/Ho_Chi_Minh`.
  - `POST /v1/accounts/email-verification/resend` always answers `202`, so it never reveals an account or a limit.
- **Delivery behind ports.** `MailSender` has a log adapter (default) and an SMTP adapter; the local stack runs
  Mailpit. `SmsSender` has only a fake adapter that logs, like the fake payment provider.
- **Gateway.** Every per-client bucket is keyed by `masked_remote_address`: an IPv4 address, or the /64 of an IPv6
  address. IPv4 stays per address because carrier-grade NAT puts many real users behind one address. Some routes get
  smaller buckets of their own:
  - registration: 10 a minute;
  - login, email verification and phone verification: 30 a minute;
  - guest tokens: 120 a minute, because guests renew every access-token lifetime.

  These buckets only slow one client down. The limits per account live in the service.
- All limits are configuration under `votee.identity.{verification,login,registration}`.

## Alternatives considered
- **Hard-block on device fingerprint, or key limits on IP + fingerprint:** the client chooses the fingerprint, so
  every new value is a new bucket.
- **Shadow ban (answer 200, count 0):** breaks "a success means stored", makes `/me/quota` and vote history lie, and
  takes money for paid votes without delivering them. Votes are invalidated after review instead.
- **Rate limits per IPv4 /24:** would group the large shared pools of mobile carriers and block real users at peak.
- **"Phone cannot be unbound while a campaign runs":** identity would need campaign state. The time-based quarantine
  needs none.
- **Captcha or proof of work before sending an SMS:** deferred. An SMS can only be requested by an account that
  verified its email, and the send limits are already in place.

## Consequences
- Registration needs a mailbox, and the smoke test reads codes from Mailpit (`SMOKE_MAILPIT_URL`).
- Clients must handle `EMAIL_NOT_VERIFIED`, `INVALID_VERIFICATION_CODE`, `VERIFICATION_RATE_LIMITED` (with
  `Retry-After`), `PHONE_UNAVAILABLE` and `EMAIL_DOMAIN_NOT_ALLOWED`.
- A locked account looks exactly like a wrong password. The owner learns about the lock only by waiting.
- Anyone who knows an email can lock that account by guessing five times (lockout as denial of service), for
  example just before a campaign closes. The lock is short and refresh tokens keep existing sessions alive. Keying the
  lock per (account, client) would need the client address in identity-service; it is left as a follow-up.
- Removing a phone also removes a level an operator had granted. An operator can set it again.
- Login attempts are counted until the next success, not within a time window. Failures far apart still add up, which
  errs on the side of locking.
- The gateway buckets are per replica, like the existing address bucket (ADR-0014).
- Not covered here: proof of work, ASN or datacenter scoring, social login, risk signals on votes and review-driven
  invalidation. They need decisions recorded separately.
