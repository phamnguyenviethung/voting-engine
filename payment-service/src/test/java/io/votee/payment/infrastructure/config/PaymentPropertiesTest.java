package io.votee.payment.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

class PaymentPropertiesTest {
    static PaymentProperties props(String provider, List<String> enabled) {
        return new PaymentProperties(null, null, provider, enabled, "test-secret", false, null, null, null, false, null, null);
    }

    @Test
    void withoutAnyConfigurationOnlyTheFakeRuns() {
        var p = props(null, null);

        assertThat(p.provider()).isEqualTo("fake");
        assertThat(p.enabledProviders()).containsExactly("fake");
    }

    @Test
    void theSingleProviderOfTheOldConfigurationStillWorks() {
        var p = props("sepay", List.of());

        assertThat(p.provider()).isEqualTo("sepay");
        assertThat(p.enabledProviders()).containsExactly("sepay");
    }

    @Test
    void theDefaultFollowsTheFirstEnabledProviderUnlessNamed() {
        assertThat(props(null, List.of("sepay", "fake")).provider()).isEqualTo("sepay");
        assertThat(props("fake", List.of("sepay", "fake")).provider()).isEqualTo("fake");
    }

    @Test
    void namesAreTrimmedAndDeduplicated() {
        assertThat(props(null, List.of(" fake ", "sepay", "fake", "")).enabledProviders()).containsExactly("fake", "sepay");
    }

    @Test
    void theFakeDoesNotStartWithoutItsOwnSecret() {
        for (String secret : new String[] {null, " "}) {
            assertThatThrownBy(() -> new PaymentProperties(null, null, "sepay", List.of("sepay", "fake"), secret, false, null, null, null, false, null, null))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("fake-provider-secret");
        }
        assertThat(new PaymentProperties(null, null, "sepay", null, null, false, null, null, null, false, null, null).enabledProviders())
                .containsExactly("sepay");
    }

    @Test
    void aDefaultThatIsNotEnabledStopsTheStart() {
        assertThatThrownBy(() -> props("sepay", List.of("fake"))).isInstanceOf(IllegalStateException.class).hasMessageContaining("enabled-providers");
    }
}
