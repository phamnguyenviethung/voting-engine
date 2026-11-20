package io.votee.campaign.domain;

import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;

@Entity
public class Candidate {
    public enum Status { ACTIVE, WITHDRAWN }

    @Id
    private UUID candidateId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "campaign_id")
    private Campaign campaign;

    @Column(nullable = false)
    private String name;

    @Enumerated(EnumType.STRING)
    private Status status;

    private int position;

    protected Candidate() {}

    Candidate(UUID id, Campaign campaign, String name, int position) {
        this.candidateId = id;
        this.campaign = campaign;
        this.name = name;
        this.status = Status.ACTIVE;
        this.position = position;
    }

    public UUID id() { return candidateId; }
    public String name() { return name; }
    public Status status() { return status; }
    public int position() { return position; }

    void withdraw() { status = Status.WITHDRAWN; }
}
