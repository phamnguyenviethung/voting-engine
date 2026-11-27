package io.votee.identity.application;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.votee.identity.application.port.Clock;
import io.votee.identity.application.port.OpaqueTokens;
import io.votee.identity.application.port.TokenSigner;
import io.votee.identity.domain.model.AccessClaims;
import io.votee.identity.domain.model.Account;
import io.votee.identity.domain.model.RefreshToken;
import io.votee.identity.domain.repository.RefreshTokenRepository;

/** Builds access tokens and stores refresh tokens. Used inside the callers' transactions. */
public class TokenIssuer {
    private static final String ACCOUNT = "ACCOUNT";

    private final TokenSigner signer;
    private final OpaqueTokens opaque;
    private final RefreshTokenRepository refreshTokens;
    private final IdentityPolicy policy;
    private final Clock clock;

    public TokenIssuer(TokenSigner signer, OpaqueTokens opaque, RefreshTokenRepository refreshTokens, IdentityPolicy policy, Clock clock) {
        this.signer = signer;
        this.opaque = opaque;
        this.refreshTokens = refreshTokens;
        this.policy = policy;
        this.clock = clock;
    }

    public TokenPair forAccount(Account account, UUID family) {
        return forAccount(account, family, List.of(), null);
    }

    public TokenPair forAccount(Account account, UUID family, List<String> authMethods, Instant otpVerifiedAt) {
        Instant now = clock.now();
        String access = signer.sign(new AccessClaims(account.subject(), ACCOUNT, account.level(), account.roles(), now,
                now.plus(policy.accessTokenTtl()), account.createdAt(), authMethods, otpVerifiedAt));
        String refresh = opaque.newRefreshToken();
        refreshTokens.insert(new RefreshToken(opaque.hash(refresh), family, account.id(), now.plus(policy.refreshTokenTtl())), now);
        return new TokenPair(access, now.plus(policy.accessTokenTtl()), refresh, ACCOUNT, account.level().name());
    }
}
