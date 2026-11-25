package io.votee.identity.application;

import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Who may register. {@code blockedEmailDomains} are disposable-mail domains (subdomains included).
 * A registration that does not verify its email within {@code unverifiedAccountTtl} gives the mailbox back:
 * a new registration of the same mailbox replaces it.
 */
public record RegistrationPolicy(Set<String> blockedEmailDomains, Duration unverifiedAccountTtl) {
    public RegistrationPolicy {
        blockedEmailDomains = blockedEmailDomains.stream().map(d -> d.trim().toLowerCase(Locale.ROOT))
                .filter(d -> !d.isEmpty()).collect(Collectors.toUnmodifiableSet());
    }

    public boolean blocks(String domain) {
        return blockedEmailDomains.stream().anyMatch(b -> domain.equals(b) || domain.endsWith("." + b));
    }
}
