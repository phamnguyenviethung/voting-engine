package io.votee.payment.infrastructure.web;

import java.util.Map;
import java.util.TreeMap;

import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import io.votee.payment.application.WebhookService;

/**
 * Provider callbacks. Not authenticated by token: each provider's own check (a signature over the raw body,
 * or a shared secret header) is the credential, so the body is read as a string and handed to the adapter untouched.
 */
@RestController
class WebhookController {
    private final WebhookService webhooks;

    WebhookController(WebhookService webhooks) {
        this.webhooks = webhooks;
    }

    @PostMapping("/v1/webhooks/{provider}")
    Map<String, String> receive(@PathVariable String provider, @RequestHeader HttpHeaders headers, @RequestBody String body) {
        // header names are case-insensitive on the wire; the adapters look them up by their canonical spelling
        var byName = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
        headers.forEach((name, values) -> {
            if (!values.isEmpty()) byName.put(name, values.get(0));
        });
        return Map.of("status", webhooks.receive(provider, byName, body).name().toLowerCase());
    }
}
