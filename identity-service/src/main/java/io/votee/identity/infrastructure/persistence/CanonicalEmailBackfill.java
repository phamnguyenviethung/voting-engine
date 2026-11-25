package io.votee.identity.infrastructure.persistence;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.migration.Context;
import org.flywaydb.core.api.migration.JavaMigration;
import org.springframework.stereotype.Component;

import io.votee.identity.domain.model.Email;

/**
 * Migration 3: computes {@code email_canonical} for existing accounts with the same rules new registrations use
 * ({@link Email#canonical()}), so the rules live in one place. Two existing accounts that reach the same mailbox
 * stop the migration: an operator must decide which one keeps it. Spring Boot hands this bean to Flyway.
 */
@Component
class CanonicalEmailBackfill implements JavaMigration {
    @Override
    public MigrationVersion getVersion() {
        return MigrationVersion.fromVersion("3");
    }

    @Override
    public String getDescription() {
        return "canonical emails";
    }

    @Override
    public Integer getChecksum() {
        return 3;
    }

    @Override
    public boolean canExecuteInTransaction() {
        return true;
    }

    @Override
    public void migrate(Context context) throws Exception {
        Connection connection = context.getConnection();
        Map<String, UUID> owners = new HashMap<>();
        try (PreparedStatement select = connection.prepareStatement("SELECT id, email FROM account ORDER BY created_at, id");
             PreparedStatement update = connection.prepareStatement("UPDATE account SET email_canonical = ? WHERE id = ?");
             ResultSet rs = select.executeQuery()) {
            while (rs.next()) {
                UUID id = rs.getObject(1, UUID.class);
                String canonical = new Email(rs.getString(2)).canonical();
                UUID other = owners.putIfAbsent(canonical, id);
                if (other != null) {
                    throw new IllegalStateException("accounts " + other + " and " + id + " reach the same mailbox; resolve before migrating");
                }
                update.setString(1, canonical);
                update.setObject(2, id);
                update.addBatch();
            }
            update.executeBatch();
        }
    }
}
