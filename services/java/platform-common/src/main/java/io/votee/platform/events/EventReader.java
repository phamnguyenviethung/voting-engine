package io.votee.platform.events;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Parses envelopes and payloads, turning malformed input into {@link PoisonEventException}. */
public final class EventReader {
    private final ObjectMapper mapper;

    public EventReader(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public EventEnvelope envelope(String value) {
        try {
            EventEnvelope env = mapper.readValue(value, EventEnvelope.class);
            if (env.eventId() == null || env.eventType() == null || env.payload() == null) {
                throw new PoisonEventException("incomplete envelope");
            }
            return env;
        } catch (JacksonException e) {
            throw new PoisonEventException("malformed envelope", e);
        }
    }

    public <T> T payload(EventEnvelope env, int supportedVersion, Class<T> type) {
        if (env.schemaVersion() != supportedVersion) {
            throw new PoisonEventException(env.eventType() + " schema version " + env.schemaVersion() + " not supported");
        }
        try {
            return mapper.treeToValue(env.payload(), type);
        } catch (JacksonException e) {
            throw new PoisonEventException("malformed " + env.eventType() + " payload", e);
        }
    }
}
