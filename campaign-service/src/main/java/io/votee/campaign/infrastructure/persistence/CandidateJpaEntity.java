package io.votee.campaign.infrastructure.persistence;

import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import io.votee.campaign.domain.model.CandidateStatus;

@Entity
@Table(name = "candidate")
class CandidateJpaEntity {
    @Id
    UUID candidateId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "campaign_id")
    CampaignJpaEntity campaign;

    @Column(nullable = false)
    String name;

    @Enumerated(EnumType.STRING)
    CandidateStatus status;

    int position;

    protected CandidateJpaEntity() {}

    CandidateJpaEntity(UUID candidateId, CampaignJpaEntity campaign, String name, CandidateStatus status, int position) {
        this.candidateId = candidateId;
        this.campaign = campaign;
        this.name = name;
        this.status = status;
        this.position = position;
    }
}
