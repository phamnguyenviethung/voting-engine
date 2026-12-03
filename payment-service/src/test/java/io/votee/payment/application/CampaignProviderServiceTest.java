package io.votee.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import io.votee.payment.application.port.PaymentProvider;
import io.votee.payment.domain.exception.InvalidInputException;
import io.votee.payment.domain.exception.ProviderUnavailableException;
import io.votee.payment.domain.exception.UnknownProviderException;
import io.votee.payment.domain.model.CampaignProviderSetting;
import io.votee.payment.domain.repository.CampaignProviderRepository;

class CampaignProviderServiceTest {
    static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    static final UUID CAMPAIGN = UUID.randomUUID();

    final CampaignProviderRepository settings = mock(CampaignProviderRepository.class);

    /** "fake" takes any currency and two methods; "sepay" only VND. */
    final PaymentProvider fake = provider("fake", List.of("hosted_checkout", "qr"), c -> true);
    final PaymentProvider sepay = provider("sepay", List.of("hosted_checkout"), "VND"::equals);
    final CampaignProviderService service = new CampaignProviderService(new PaymentProviders(List.of(fake, sepay), "fake"), settings, () -> NOW);

    static PaymentProvider provider(String name, List<String> methods, java.util.function.Predicate<String> currency) {
        PaymentProvider p = mock(PaymentProvider.class);
        when(p.name()).thenReturn(name);
        when(p.methods()).thenReturn(methods);
        when(p.supportsCurrency(any())).thenAnswer(i -> currency.test(i.getArgument(0)));
        return p;
    }

    void campaignSwitches(String provider, boolean enabled) {
        when(settings.findByCampaign(CAMPAIGN)).thenReturn(List.of(new CampaignProviderSetting(CAMPAIGN, provider, enabled, "admin", NOW)));
    }

    @Test
    void aCampaignWithoutSettingsFollowsTheDeployment() {
        when(settings.findByCampaign(CAMPAIGN)).thenReturn(List.of());

        assertThat(service.open(CAMPAIGN)).containsExactly(fake, sepay);
        assertThat(service.defaultProvider(CAMPAIGN)).isEqualTo("fake");
    }

    @Test
    void aSwitchedOffProviderIsNotOpenButOthersAre() {
        campaignSwitches("sepay", false);

        assertThat(service.open(CAMPAIGN)).containsExactly(fake);
    }

    @Test
    void aSettingCannotEnableWhatTheDeploymentDoesNotRun() {
        assertThatThrownBy(() -> service.set(CAMPAIGN, "stripe", true, "admin")).isInstanceOf(UnknownProviderException.class);
        verify(settings, org.mockito.Mockito.never()).upsert(any());
    }

    @Test
    void withoutANameTheDefaultProviderIsUsedWithItsFirstMethod() {
        when(settings.findByCampaign(CAMPAIGN)).thenReturn(List.of());

        var choice = service.choose(CAMPAIGN, "VND", null, null);

        assertThat(choice.provider()).isSameAs(fake);
        assertThat(choice.method()).isEqualTo("hosted_checkout");
    }

    @Test
    void whenTheDefaultIsOffTheOnlyOpenProviderIsUsed() {
        campaignSwitches("fake", false);

        assertThat(service.choose(CAMPAIGN, "VND", null, null).provider()).isSameAs(sepay);
    }

    @Test
    void whenTheDefaultDoesNotQualifyAndSeveralDoTheBuyerMustChoose() {
        var third = provider("third", List.of("hosted_checkout"), "VND"::equals);
        var many = new CampaignProviderService(new PaymentProviders(List.of(fake, sepay, third), "fake"), settings, () -> NOW);
        when(settings.findByCampaign(CAMPAIGN)).thenReturn(List.of(new CampaignProviderSetting(CAMPAIGN, "fake", false, "admin", NOW)));

        assertThatThrownBy(() -> many.choose(CAMPAIGN, "VND", null, null)).isInstanceOf(InvalidInputException.class).hasMessageContaining("provider is required");
    }

    @Test
    void aNamedProviderMustBeOpenToTheCampaign() {
        campaignSwitches("sepay", false);

        assertThatThrownBy(() -> service.choose(CAMPAIGN, "VND", "sepay", null)).isInstanceOf(ProviderUnavailableException.class);
    }

    @Test
    void aNamedProviderMustChargeInTheCurrency() {
        when(settings.findByCampaign(CAMPAIGN)).thenReturn(List.of());

        assertThatThrownBy(() -> service.choose(CAMPAIGN, "USD", "sepay", null)).isInstanceOf(ProviderUnavailableException.class);
        assertThat(service.choose(CAMPAIGN, "USD", null, null).provider()).isSameAs(fake);
    }

    @Test
    void nothingIsAvailableWhenEveryCandidateIsOffOrWrongForTheCurrency() {
        campaignSwitches("fake", false);

        assertThatThrownBy(() -> service.choose(CAMPAIGN, "USD", null, null)).isInstanceOf(ProviderUnavailableException.class);
    }

    @Test
    void anUnknownProviderIsNotFound() {
        when(settings.findByCampaign(CAMPAIGN)).thenReturn(List.of());

        assertThatThrownBy(() -> service.choose(CAMPAIGN, "VND", "stripe", null)).isInstanceOf(UnknownProviderException.class);
    }

    @Test
    void aMethodMustBelongToTheProvider() {
        when(settings.findByCampaign(CAMPAIGN)).thenReturn(List.of());

        assertThat(service.choose(CAMPAIGN, "VND", "fake", "qr").method()).isEqualTo("qr");
        assertThatThrownBy(() -> service.choose(CAMPAIGN, "VND", "sepay", "qr")).isInstanceOf(InvalidInputException.class);
    }

    @Test
    void listShowsEveryDeployedProviderAndWhetherTheCampaignOverridesIt() {
        campaignSwitches("sepay", false);

        var views = service.list(CAMPAIGN);

        assertThat(views).extracting(CampaignProviderService.ProviderView::provider).containsExactly("fake", "sepay");
        assertThat(views).extracting(CampaignProviderService.ProviderView::enabled).containsExactly(true, false);
        assertThat(views).extracting(CampaignProviderService.ProviderView::overridden).containsExactly(false, true);
        assertThat(views.get(1).updatedBy()).isEqualTo("admin");
    }

    @Test
    void setRecordsWhoChangedItAndClearReturnsToTheDeployment() {
        var set = service.set(CAMPAIGN, "sepay", false, "admin-1");

        assertThat(set.enabled()).isFalse();
        assertThat(set.overridden()).isTrue();
        verify(settings).upsert(new CampaignProviderSetting(CAMPAIGN, "sepay", false, "admin-1", NOW));

        var cleared = service.clear(CAMPAIGN, "sepay");

        assertThat(cleared.enabled()).isTrue();
        assertThat(cleared.overridden()).isFalse();
        verify(settings).delete(CAMPAIGN, "sepay");
    }

    @Test
    void theRegistryRefusesADefaultThatIsNotEnabledAndDuplicateNames() {
        assertThatThrownBy(() -> new PaymentProviders(List.of(fake), "sepay")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new PaymentProviders(List.of(fake, fake), "fake")).isInstanceOf(IllegalStateException.class);
        assertThat(new PaymentProviders(List.of(fake), "fake").find("sepay")).isEqualTo(Optional.empty());
    }
}
