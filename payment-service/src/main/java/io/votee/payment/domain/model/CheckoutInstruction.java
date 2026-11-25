package io.votee.payment.domain.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * What the buyer's browser does to reach the provider's payment page: navigate to {@code url} with
 * {@code method GET} when there are no fields, or submit {@code fields} as a form to it with {@code method POST}.
 * The field order is kept: some providers verify a signature over the fields in the order they are posted.
 */
public record CheckoutInstruction(String url, String method, Map<String, String> fields) {

    public CheckoutInstruction {
        Objects.requireNonNull(url);
        Objects.requireNonNull(method);
        fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
    }
}
