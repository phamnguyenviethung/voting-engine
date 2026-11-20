package io.votee.campaign.domain.model;

import java.util.UUID;

/** A candidate within a campaign. Entity of the Campaign aggregate; changed only through it. */
public class Candidate {
    private final UUID candidateId;
    private final String name;
    private CandidateStatus status;
    private final int position;

    private Candidate(UUID candidateId, String name, CandidateStatus status, int position) {
        this.candidateId = candidateId;
        this.name = name;
        this.status = status;
        this.position = position;
    }

    static Candidate create(UUID id, String name, int position) {
        return new Candidate(id, name, CandidateStatus.ACTIVE, position);
    }

    /** Rebuilds a persisted candidate. */
    public static Candidate rehydrate(UUID id, String name, CandidateStatus status, int position) {
        return new Candidate(id, name, status, position);
    }

    public UUID id() { return candidateId; }
    public String name() { return name; }
    public CandidateStatus status() { return status; }
    public int position() { return position; }

    void withdraw() { status = CandidateStatus.WITHDRAWN; }
}
