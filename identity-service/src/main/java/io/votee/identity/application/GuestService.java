package io.votee.identity.application;

import java.time.Instant;

import org.springframework.transaction.annotation.Transactional;

import io.votee.identity.application.port.Clock;
import io.votee.identity.application.port.OpaqueTokens;
import io.votee.identity.domain.model.GuestId;
import io.votee.identity.domain.repository.GuestRepository;

/**
 * Issues guest identities. A guest is anonymous and only as strong as its cookie: the id is
 * unguessable, but a client that drops the cookie gets a new guest, so guest quotas are a rate
 * limit rather than an authority (ADR-0010).
 */
public class GuestService {
    /** A guest token and the id to put in the cookie. */
    public record Issued(TokenPair tokens, GuestId guest) {}

    private final GuestRepository guests;
    private final OpaqueTokens opaque;
    private final TokenIssuer tokens;
    private final Clock clock;

    public GuestService(GuestRepository guests, OpaqueTokens opaque, TokenIssuer tokens, Clock clock) {
        this.guests = guests;
        this.opaque = opaque;
        this.tokens = tokens;
        this.clock = clock;
    }

    /** Reuses the guest named by {@code cookieValue} if it is a known guest id, otherwise creates one. */
    @Transactional
    public Issued issue(String cookieValue) {
        Instant now = clock.now();
        if (GuestId.isWellFormed(cookieValue)) {
            GuestId existing = new GuestId(cookieValue);
            if (guests.touch(existing, now)) return new Issued(tokens.forGuest(existing), existing);
        }
        GuestId fresh = new GuestId(opaque.newGuestId());
        guests.insert(fresh, now);
        return new Issued(tokens.forGuest(fresh), fresh);
    }
}
