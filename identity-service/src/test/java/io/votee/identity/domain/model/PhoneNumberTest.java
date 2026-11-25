package io.votee.identity.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import io.votee.identity.domain.exception.InvalidInputException;

class PhoneNumberTest {
    @Test
    void localAndInternationalFormsMeetInE164() {
        assertThat(PhoneNumber.parse("0912 345 678").value()).isEqualTo("+84912345678");
        assertThat(PhoneNumber.parse("84912345678").value()).isEqualTo("+84912345678");
        assertThat(PhoneNumber.parse("+84-912-345-678").value()).isEqualTo("+84912345678");
        assertThat(PhoneNumber.parse("0912345678").masked()).isEqualTo("+84******678");
    }

    @Test
    void onlyVietnameseMobileNumbersAreAccepted() {
        for (String bad : new String[] {"+14155550100", "0212345678", "091234567", "+849123456789", "abc"}) {
            assertThatThrownBy(() -> PhoneNumber.parse(bad)).as(bad).isInstanceOf(InvalidInputException.class);
        }
    }
}
