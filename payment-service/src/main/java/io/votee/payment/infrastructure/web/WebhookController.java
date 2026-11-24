package io.votee.payment.infrastructure.web;

import java.util.Map;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import io.votee.payment.application.WebhookService;
import io.votee.payment.infrastructure.provider.FakePaymentProvider;

/**
 * Provider callbacks. Not authenticated by token: the signature over the raw body is the credential,
 * so the body is read as a string and handed to the provider adapter untouched.
 */
@RestController
class WebhookController {
    private final WebhookService webhooks;

    WebhookController(WebhookService webhooks) {
        this.webhooks = webhooks;
    }

    @PostMapping("/v1/webhooks/{provider}")
    Map<String, String> receive(@PathVariable String provider,
                                @RequestHeader(value = FakePaymentProvider.SIGNATURE_HEADER, required = false) String signature,
                                @RequestBody String body) {
        return Map.of("status", webhooks.receive(provider, signature, body).name().toLowerCase());
    }
}
