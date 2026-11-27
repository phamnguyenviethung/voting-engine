package io.votee.identity.infrastructure.web;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.votee.identity.application.AccountAccessService;
import io.votee.identity.application.AuthenticationService;
import io.votee.identity.application.EmailOtpService;
import io.votee.identity.application.EmailVerificationService;
import io.votee.identity.application.GoogleOidcService;
import io.votee.identity.application.PasswordResetService;
import io.votee.identity.application.PasswordResetToken;
import io.votee.identity.application.PhoneVerificationService;
import io.votee.identity.application.RegisterAccountService;
import io.votee.identity.application.TokenPair;
import io.votee.identity.domain.exception.VerificationRateLimitedException;
import io.votee.identity.domain.model.Account;
import io.votee.identity.infrastructure.config.IdentityProperties;
import io.votee.identity.infrastructure.security.LocalJwkSetSource;
import io.votee.platform.auth.Caller;

/** Public identity API: registration, email and phone verification, login, refresh, the caller's profile and the JWKS. */
@RestController
class IdentityController {
    private final RegisterAccountService registration;
    private final AuthenticationService authentication;
    private final AccountAccessService access;
    private final EmailVerificationService emailVerification;
    private final PhoneVerificationService phoneVerification;
    private final PasswordResetService passwordReset;
    private final EmailOtpService emailOtp;
    private final GoogleOidcService googleOidc;
    private final LocalJwkSetSource jwks;
    private final IdentityProperties props;

    IdentityController(RegisterAccountService registration, AuthenticationService authentication,
                       AccountAccessService access, EmailVerificationService emailVerification,
                       PhoneVerificationService phoneVerification, PasswordResetService passwordReset,
                       EmailOtpService emailOtp, GoogleOidcService googleOidc,
                       LocalJwkSetSource jwks, IdentityProperties props) {
        this.registration = registration;
        this.authentication = authentication;
        this.access = access;
        this.emailVerification = emailVerification;
        this.phoneVerification = phoneVerification;
        this.passwordReset = passwordReset;
        this.emailOtp = emailOtp;
        this.googleOidc = googleOidc;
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

    record PasswordResetVerifyRequest(@NotBlank String email, @NotBlank String code) {}

    record PasswordResetConfirmRequest(@NotBlank String resetToken, @NotBlank String newPassword) {}

    record ChangePasswordRequest(String currentPassword, @NotBlank String newPassword) {}

    record EmailOtpChallengeRequest(@NotBlank String challengeToken) {}

    record EmailOtpChallengeVerifyRequest(@NotBlank String challengeToken, @NotBlank String code) {}

    record EmailOtpSettingRequest(@NotNull Boolean enabled) {}

    record OidcStartRequest(@NotBlank String redirectUri) {}

    record OidcCallbackRequest(@NotBlank String code, @NotBlank String state) {}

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
        Account updated = phoneVerification.confirm(accountId(caller), req.code());
        return IdentityResponses.MeResponse.of(updated, access.providersOf(updated.id()));
    }

    @DeleteMapping("/v1/accounts/me/phone")
    IdentityResponses.MeResponse removePhone(Caller caller) {
        Account updated = phoneVerification.remove(accountId(caller));
        return IdentityResponses.MeResponse.of(updated, access.providersOf(updated.id()));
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

    /** Sends a password-reset OTP if a verified account exists; always returns 202 to avoid account enumeration. */
    @PostMapping("/v1/auth/password-reset/request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    IdentityResponses.CodeSentResponse requestPasswordReset(@Valid @RequestBody ResendRequest req) {
        try {
            passwordReset.request(req.email());
        } catch (VerificationRateLimitedException limited) {
            // deliberately indistinguishable from a send
        }
        return new IdentityResponses.CodeSentResponse(props.verification().codeTtl().toSeconds());
    }

    /** Verifies the password-reset OTP and returns a single-use reset token for the confirmation step. */
    @PostMapping("/v1/auth/password-reset/verify")
    IdentityResponses.PasswordResetTokenResponse verifyPasswordReset(@Valid @RequestBody PasswordResetVerifyRequest req) {
        PasswordResetToken token = passwordReset.verify(req.email(), req.code());
        return new IdentityResponses.PasswordResetTokenResponse(token.resetToken(), token.validFor().toSeconds());
    }

    /** Replaces the password, clears any login lockout, and revokes all active refresh tokens of the account. */
    @PostMapping("/v1/auth/password-reset/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void confirmPasswordReset(@Valid @RequestBody PasswordResetConfirmRequest req) {
        passwordReset.confirm(req.resetToken(), req.newPassword());
    }

    /** Sends (or resends) an Email OTP for a pending login challenge returned with 428 EMAIL_OTP_REQUIRED. */
    @PostMapping("/v1/auth/email-otp/request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    IdentityResponses.CodeSentResponse requestLoginEmailOtp(@Valid @RequestBody EmailOtpChallengeRequest req) {
        return new IdentityResponses.CodeSentResponse(emailOtp.requestForChallenge(req.challengeToken()).toSeconds());
    }

    /** Completes a pending login challenge by verifying the Email OTP and issuing access + refresh tokens. */
    @PostMapping("/v1/auth/email-otp/verify")
    IdentityResponses.TokenResponse verifyLoginEmailOtp(@Valid @RequestBody EmailOtpChallengeVerifyRequest req) {
        return IdentityResponses.TokenResponse.of(emailOtp.verifyForChallenge(req.challengeToken(), req.code()), expiresIn(null));
    }

    /** Sends a step-up Email OTP to the authenticated caller's verified mailbox. */
    @PostMapping("/v1/accounts/me/email-otp/request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    IdentityResponses.CodeSentResponse requestStepUpEmailOtp(Caller caller) {
        return new IdentityResponses.CodeSentResponse(emailOtp.requestStepUp(accountId(caller)).toSeconds());
    }

    /** Verifies a step-up Email OTP and returns a fresh token pair carrying {@code otp_verified_at} and {@code email_otp} in {@code amr}. */
    @PostMapping("/v1/accounts/me/email-otp/verify")
    IdentityResponses.TokenResponse verifyStepUpEmailOtp(Caller caller, @Valid @RequestBody CodeRequest req) {
        return IdentityResponses.TokenResponse.of(
                emailOtp.verifyStepUp(accountId(caller), req.code(), caller.authMethods()), expiresIn(null));
    }

    /** Enables or disables login-time Email OTP on the caller's account (disabling requires recent step-up OTP). */
    @PutMapping("/v1/accounts/me/email-otp")
    IdentityResponses.MeResponse updateEmailOtpSetting(Caller caller, @Valid @RequestBody EmailOtpSettingRequest req) {
        Account updated = emailOtp.setRequired(accountId(caller), req.enabled(), caller.otpVerifiedAt());
        return IdentityResponses.MeResponse.of(updated, access.providersOf(updated.id()));
    }

    /** Changes (or sets for passwordless accounts) the caller's password and revokes all active refresh sessions. */
    @PutMapping("/v1/accounts/me/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void changePassword(Caller caller, @Valid @RequestBody ChangePasswordRequest req) {
        passwordReset.changePassword(accountId(caller), req.currentPassword(), req.newPassword(), caller.otpVerifiedAt());
    }

    /** Links a Google OIDC identity to the caller's authenticated account (requires recent step-up Email OTP). */
    @PostMapping("/v1/accounts/me/identities/google")
    IdentityResponses.MeResponse linkGoogleIdentity(Caller caller, @Valid @RequestBody OidcCallbackRequest req) {
        Account updated = googleOidc.linkToAccount(accountId(caller), req.code(), req.state(), caller.otpVerifiedAt());
        return IdentityResponses.MeResponse.of(updated, access.providersOf(updated.id()));
    }

    /** Unlinks Google OIDC from the caller's account (requires step-up Email OTP and another sign-in method). */
    @DeleteMapping("/v1/accounts/me/identities/google")
    IdentityResponses.MeResponse unlinkGoogleIdentity(Caller caller) {
        Account updated = googleOidc.unlinkFromAccount(accountId(caller), caller.otpVerifiedAt());
        return IdentityResponses.MeResponse.of(updated, access.providersOf(updated.id()));
    }

    /** Starts a Google OpenID Connect Authorization Code + PKCE flow and returns the redirect URL and state. */
    @PostMapping("/v1/auth/oidc/google/start")
    IdentityResponses.OidcStartResponse startGoogleOidc(@Valid @RequestBody OidcStartRequest req) {
        return IdentityResponses.OidcStartResponse.of(googleOidc.start(req.redirectUri()));
    }

    /** Exchanges the Google authorization code + state server-side, verifies the ID Token, and issues Votee tokens. */
    @PostMapping("/v1/auth/oidc/google/callback")
    IdentityResponses.TokenResponse completeGoogleOidc(@Valid @RequestBody OidcCallbackRequest req) {
        return IdentityResponses.TokenResponse.of(googleOidc.callback(req.code(), req.state()), expiresIn(null));
    }

    @GetMapping("/v1/accounts/me")
    IdentityResponses.MeResponse me(Caller caller) {
        Account account = access.get(UUID.fromString(caller.subject()));
        return IdentityResponses.MeResponse.of(account, access.providersOf(account.id()));
    }

    @GetMapping(value = "/.well-known/jwks.json", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<String> jwks() {
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofSeconds(60)).cachePublic()).body(jwks.json());
    }

    private static UUID accountId(Caller caller) {
        return UUID.fromString(caller.subject());
    }

    private long expiresIn(TokenPair pair) {
        Instant exp = pair == null ? null : pair.accessExpiresAt();
        return exp == null ? props.accessTokenTtl().toSeconds() : Math.max(0, Duration.between(Instant.now(), exp).toSeconds());
    }
}
