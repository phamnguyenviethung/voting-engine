package io.votee.identity.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import io.votee.identity.domain.exception.InvalidInputException;

class EmailTest {
    @Test
    void gmailIgnoresDotsAndTagsAndFoldsGooglemail() {
        assertThat(new Email(" A.B+votes@Gmail.com ").canonical()).isEqualTo("ab@gmail.com");
        assertThat(new Email("a.b@googlemail.com").canonical()).isEqualTo("ab@gmail.com");
        assertThat(new Email(" A.B+votes@Gmail.com ").value()).as("the typed address is kept for delivery").isEqualTo("a.b+votes@gmail.com");
    }

    @Test
    void outlookIgnoresTagsButKeepsDots() {
        assertThat(new Email("a.b+x@outlook.com").canonical()).isEqualTo("a.b@outlook.com");
        assertThat(new Email("a.b@hotmail.com").canonical()).isEqualTo("a.b@hotmail.com");
    }

    @Test
    void otherDomainsAreLeftAlone() {
        assertThat(new Email("a.b+x@example.com").canonical()).isEqualTo("a.b+x@example.com");
        assertThat(new Email("+x@gmail.com").canonical()).as("a tag needs a name before it").isEqualTo("+x@gmail.com");
    }

    @Test
    void malformedAddressesAreRejected() {
        assertThatThrownBy(() -> new Email("no-at-sign")).isInstanceOf(InvalidInputException.class);
    }

    @Test
    void masksLocalPartWhileKeepingDomain() {
        assertThat(new Email("alice@gmail.com").masked()).isEqualTo("a***@gmail.com");
        assertThat(new Email("ab@example.com").masked()).isEqualTo("a***@example.com");
        assertThat(new Email("x@example.com").masked()).isEqualTo("***@example.com");
    }
}
