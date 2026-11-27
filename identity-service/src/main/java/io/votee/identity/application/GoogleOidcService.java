package io.votee.identity.application;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import io.votee.identity.application.port.Clock;
import io.votee.identity.application.port.OidcProviderClient;
import io.votee.identity.application.port.OpaqueTokens;
import io.votee.identity.domain.exception.InvalidAuthChallengeException;
import io.votee.identity.domain.exception.InvalidRedirectUriException;
import io.votee.identity.domain.exception.OidcProviderDisabledException;
import io.votee.identity.domain.model.Account;
import io.votee.identity.domain.model.AuthProvider;
import io.votee.identity.domain.model.OidcAuthState;
import io.votee.identity.domain.model.OidcIdentity;
import io.votee.identity.domain.repository.OidcAuthStateRepository;

/**
 * Orchestrates OpenID Connect Authorization Code Flow + PKCE (S256) + state + nonce for Google sign-in.
 * The external token exchange runs outside any PostgreSQL transaction; account resolution and token issuance
 * commit atomically in {@link OidcAccountService}.
 */
public class GoogleOidcService {
    private static final String INVALID_STATE = "the OIDC authorization state is invalid, expired, or already used";

    private final OidcProviderClient provider;
    private final OidcAuthStateRepository states;
    private final OidcAccountService oidcAccounts;
    private final OpaqueTokens opaque;
    private final Duration stateTtl;
    private final Clock clock;

    public GoogleOidcService(OidcProviderClient provider, OidcAuthStateRepository states,
                             OidcAccountService oidcAccounts, OpaqueTokens opaque,
                             Duration stateTtl, Clock clock) {
        this.provider = provider;
        this.states = states;
        this.oidcAccounts = oidcAccounts;
        this.opaque = opaque;
        this.stateTtl = stateTtl;
        this.clock = clock;
    }

    /** Generates state, nonce and PKCE verifier, persists hashed state, and returns the Google authorization URL. */
    public OidcAuthorizationStart start(String redirectUri) {
        requireEnabled();
        String uri = redirectUri == null ? "" : redirectUri.trim();
        if (uri.isEmpty() || !provider.isRedirectUriAllowed(uri)) {
            throw new InvalidRedirectUriException("redirect_uri is not allowed");
        }
        Instant now = clock.now();
        String state = opaque.newOidcToken();
        String nonce = opaque.newOidcToken();
        String codeVerifier = opaque.newOidcToken();
        String codeChallenge = opaque.sha256Base64Url(codeVerifier);
        states.insert(new OidcAuthState(opaque.hash(state), AuthProvider.GOOGLE, nonce, codeVerifier, uri,
                now.plus(stateTtl), null), now);
        String url = provider.authorizationUrl(uri, state, nonce, codeChallenge);
        return new OidcAuthorizationStart(url, state, stateTtl);
    }

    /** Consumes state atomically, exchanges code + PKCE verifier with Google, verifies ID Token, and signs in. */
    public TokenPair callback(String code, String state) {
        requireEnabled();
        OidcIdentity identity = consumeAndExchange(code, state);
        return oidcAccounts.completeLogin(identity);
    }

    /** Links a Google identity to an already-authenticated Votee account after checking recent step-up Email OTP. */
    public Account linkToAccount(UUID accountId, String code, String state, Instant callerOtpVerifiedAt) {
        requireEnabled();
        if (code == null || code.isBlank() || state == null || state.isBlank()) {
            throw new InvalidAuthChallengeException(INVALID_STATE);
        }
        // Check step-up freshness BEFORE consuming state or making an outbound request to Google.
        oidcAccounts.requireStepUp(accountId, callerOtpVerifiedAt);
        OidcIdentity identity = consumeAndExchange(code, state);
        return oidcAccounts.linkToExistingAccount(accountId, identity, callerOtpVerifiedAt);
    }

    /** Unlinks Google from an authenticated account after confirming step-up Email OTP and another sign-in path exists. */
    public Account unlinkFromAccount(UUID accountId, Instant callerOtpVerifiedAt) {
        return oidcAccounts.unlinkProvider(accountId, AuthProvider.GOOGLE, callerOtpVerifiedAt);
    }

    private OidcIdentity consumeAndExchange(String code, String state) {
        if (code == null || code.isBlank() || state == null || state.isBlank()) {
            throw new InvalidAuthChallengeException(INVALID_STATE);
        }
        OidcAuthState authState = states.consume(opaque.hash(state.trim()), AuthProvider.GOOGLE, clock.now())
                .orElseThrow(() -> new InvalidAuthChallengeException(INVALID_STATE));
        return provider.exchangeAndVerify(code.trim(), authState.redirectUri(),
                authState.codeVerifier(), authState.nonce());
    }

    private void requireEnabled() {
        if (!provider.isEnabled()) {
            throw new OidcProviderDisabledException("Google sign-in is not configured in this deployment");
        }
    }
}
