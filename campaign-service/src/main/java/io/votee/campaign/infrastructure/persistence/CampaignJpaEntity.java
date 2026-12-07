package io.votee.campaign.infrastructure.persistence;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import io.votee.campaign.domain.model.CampaignStatus;

/**
 * Persistence model of the Campaign aggregate. {@code @Version} gives optimistic locking for
 * concurrent admin commands; it is checked by Hibernate on flush.
 */
@Entity
@Table(name = "campaign")
class CampaignJpaEntity {
    @Id
    UUID campaignId;
    String name;
    @Enumerated(EnumType.STRING)
    CampaignStatus status;
    Instant startsAt;
    Instant endsAt;
    String timezone;
    long snapshotVersion;
    int ruleSetVersion;
    @Embedded
    RulesEmbeddable rules;
    Integer finalTallyVersion;
    String finalTallyChecksum;
    Instant finalizedAt;
    Integer reviewClearedTallyVersion;
    @Version
    long version;
    Instant createdAt;
    Instant updatedAt;

    @OneToMany(mappedBy = "campaign", cascade = CascadeType.ALL, orphanRemoval = true)
    List<CandidateJpaEntity> candidates = new ArrayList<>();

    protected CampaignJpaEntity() {}

    CampaignJpaEntity(UUID campaignId, String name, String timezone, Instant createdAt) {
        this.campaignId = campaignId;
        this.name = name;
        this.timezone = timezone;
        this.createdAt = createdAt;
    }
}
