package io.votee.payment.infrastructure.client;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import io.votee.payment.application.port.PackageCatalog;
import io.votee.payment.domain.model.PackageOffer;
import io.votee.payment.infrastructure.config.PaymentProperties;
import io.votee.platform.internal.InternalAuthFilter;
import io.votee.platform.internal.InternalAuthProperties;

/** campaign-service's internal package API. A campaign sells packages from the moment it is scheduled until it ends. */
@Component
class HttpPackageCatalog implements PackageCatalog {
    /** An allowlist, so that a status added to campaign-service does not sell until it is listed here. */
    private static final List<String> SELLING = List.of("SCHEDULED", "ACTIVE", "PAUSED");

    /** Snake_case fields, mapped by the naming strategy of the application's own mapper (via the injected builder). */
    record Entry(UUID packageId, UUID campaignId, String name, long price, String currency, long credits, boolean active,
                 String campaignStatus) {}

    private static PackageOffer offer(Entry e, boolean campaignOpen) {
        return new PackageOffer(e.packageId(), e.campaignId(), e.name(), e.price(), e.currency(), e.credits(), e.active(), campaignOpen);
    }

    private final RestClient http;

    HttpPackageCatalog(PaymentProperties props, InternalAuthProperties internal, RestClient.Builder builder) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(3));
        this.http = builder.baseUrl(props.campaignUrl()).defaultHeader(InternalAuthFilter.HEADER, internal.token()).requestFactory(factory).build();
    }

    @Override
    public List<PackageOffer> listActive(UUID campaignId) {
        Entry[] entries = http.get().uri("/internal/v1/campaigns/{c}/packages", campaignId).retrieve().body(Entry[].class);
        return entries == null ? List.of() : java.util.Arrays.stream(entries).filter(Entry::active)
                .map(e -> offer(e, true)).toList(); // the list carries no status; an order asks for its package alone
    }

    @Override
    public Optional<PackageOffer> find(UUID campaignId, UUID packageId) {
        try {
            Entry e = http.get().uri("/internal/v1/campaigns/{c}/packages/{p}", campaignId, packageId).retrieve().body(Entry.class);
            return Optional.ofNullable(e).map(x -> offer(x, x.campaignStatus() != null && SELLING.contains(x.campaignStatus())));
        } catch (HttpClientErrorException e) {
            if (e.getStatusCode().isSameCodeAs(HttpStatusCode.valueOf(404))) return Optional.empty();
            throw e;
        }
    }
}
