package io.votee.identity.infrastructure.web;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.votee.identity.application.AccountAccessService;
import io.votee.identity.application.AuthenticationService;
import io.votee.identity.application.EmailVerificationService;
import io.votee.identity.application.GuestService;
import io.votee.identity.application.PhoneVerificationService;
import io.votee.identity.application.RegisterAccountService;
import io.votee.identity.application.TokenPair;
import io.votee.identity.domain.exception.VerificationRateLimitedException;
import io.votee.identity.domain.model.Account;
import io.votee.identity.infrastructure.config.IdentityProperties;
import io.votee.identity.infrastructure.security.LocalJwkSetSource;
import io.votee.platform.auth.Caller;
import io.votee.platform.web.ApiException;

/** Public identity API: registration, email and phone verification, login, refresh, guests, the caller's profile and the JWKS. */
@RestController
class IdentityController {
    static final String GUEST_COOKIE = "votee_guest";
    private static final Duration GUEST_COOKIE_AGE = Duration.ofDays(365);

    private final RegisterAccountService registration;
    private final AuthenticationService authentication;
    private final GuestService guests;
    private final AccountAccessService access;
    private final EmailVerificationService emailVerification;
    private final PhoneVerificationService phoneVerification;
    private final LocalJwkSetSource jwks;
    private final IdentityProperties props;

    IdentityController(RegisterAccountService registration, AuthenticationService authentication, GuestService guests,
                       AccountAccessService access, EmailVerificationService emailVerification,
                       PhoneVerificationService phoneVerification, LocalJwkSetSource jwks, IdentityProperties props) {
        this.registration = registration;
        this.authentication = authentication;
        this.guests = guests;
        this.access = access;
        this.emailVerification = emailVerification;
        this.phoneVerification = phoneVerification;
        this.jwks = jwks;
        this.props = props;
    }

    record RegisterRequest(@NotBlank String email, @NotBlank String password) {}

    record LoginRequest(@NotBlank String email, @NotBlank String password) {}

    record RefreshRequest(@NotBlank String refreshToken) {}

    record LogoutRequest(String refreshToken) {}

    record EmailVerificationRequest(@NotBlank String email, @NotBlank String code) {}

    record ResendRequest(@NotBlank String email) {}

    record PhoneRequest(@NotBlank String phone) {}

    record CodeRequest(@NotBlank String code) {}

    @PostMapping("/v1/accounts")
    @ResponseStatus(HttpStatus.CREATED)
    IdentityResponses.AccountResponse register(@Valid @RequestBody RegisterRequest req) {
        return IdentityResponses.AccountResponse.of(registration.register(req.email(), req.password()));
    }

    /** Proves the mailbox; afterwards the account can log in. */
    @PostMapping("/v1/accounts/email-verification")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void verifyEmail(@Valid @RequestBody EmailVerificationRequest req) {
        emailVerification.verify(req.email(), req.code());
    }

    /**
     * Sends a new code if an unverified account exists for the address. The answer is the same whether or not one
     * exists and whether or not a send limit was hit, so the endpoint cannot be used to discover accounts.
     */
    @PostMapping("/v1/accounts/email-verification/resend")
    @ResponseStatus(HttpStatus.ACCEPTED)
    IdentityResponses.CodeSentResponse resendEmailCode(@Valid @RequestBody ResendRequest req) {
        try {
            emailVerification.resend(req.email());
        } catch (VerificationRateLimitedException limited) {
            // deliberately indistinguishable from a send
        }
        return new IdentityResponses.CodeSentResponse(props.verification().codeTtl().toSeconds());
    }

    @PostMapping("/v1/accounts/me/phone")
    @ResponseStatus(HttpStatus.ACCEPTED)
    IdentityResponses.CodeSentResponse requestPhoneCode(Caller caller, @Valid @RequestBody PhoneRequest req) {
        return new IdentityResponses.CodeSentResponse(phoneVerification.requestCode(accountId(caller), req.phone()).toSeconds());
    }

    /** Binds the phone; the account becomes VERIFIED_ACCOUNT, which tokens carry from the next refresh. */
    @PostMapping("/v1/accounts/me/phone/verification")
    IdentityResponses.MeResponse confirmPhone(Caller caller, @Valid @RequestBody CodeRequest req) {
        return IdentityResponses.MeResponse.of(phoneVerification.confirm(accountId(caller), req.code()));
    }

    @DeleteMapping("/v1/accounts/me/phone")
    IdentityResponses.MeResponse removePhone(Caller caller) {
        return IdentityResponses.MeResponse.of(phoneVerification.remove(accountId(caller)));
    }

    @PostMapping("/v1/auth/login")
    IdentityResponses.TokenResponse login(@Valid @RequestBody LoginRequest req) {
        return IdentityResponses.TokenResponse.of(authentication.login(req.email(), req.password()), expiresIn(null));
    }

    @PostMapping("/v1/auth/refresh")
    IdentityResponses.TokenResponse refresh(@Valid @RequestBody RefreshRequest req) {
        return IdentityResponses.TokenResponse.of(authentication.refresh(req.refreshToken()), expiresIn(null));
    }

    @PostMapping("/v1/auth/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(@RequestBody(required = false) LogoutRequest req) {
        authentication.logout(req == null ? null : req.refreshToken());
    }

    /** Issues (or renews) a guest token; the guest id lives in an httpOnly cookie. */
    @PostMapping("/v1/auth/guest")
    ResponseEntity<IdentityResponses.TokenResponse> guest(@CookieValue(name = GUEST_COOKIE, required = false) String cookie) {
        var issued = guests.issue(cookie);
        ResponseCookie set = ResponseCookie.from(GUEST_COOKIE, issued.guest().value())
                .httpOnly(true).secure(props.cookieSecure()).sameSite("Lax").path("/").maxAge(GUEST_COOKIE_AGE).build();
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, set.toString())
                .body(IdentityResponses.TokenResponse.of(issued.tokens(), expiresIn(issued.tokens())));
    }

    @GetMapping("/v1/accounts/me")
    IdentityResponses.MeResponse me(Caller caller) {
        if (!"ACCOUNT".equals(caller.actorType())) return IdentityResponses.MeResponse.ofGuest(caller);
        Account account = access.get(UUID.fromString(caller.subject()));
        return IdentityResponses.MeResponse.of(account);
    }

    @GetMapping(value = "/.well-known/jwks.json", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<String> jwks() {
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofSeconds(60)).cachePublic()).body(jwks.json());
    }

    private static UUID accountId(Caller caller) {
        if (!"ACCOUNT".equals(caller.actorType())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCOUNT_REQUIRED", "only an account can verify a phone");
        }
        return UUID.fromString(caller.subject());
    }

    private long expiresIn(TokenPair pair) {
        Instant exp = pair == null ? null : pair.accessExpiresAt();
        return exp == null ? props.accessTokenTtl().toSeconds() : Math.max(0, Duration.between(Instant.now(), exp).toSeconds());
    }
}
