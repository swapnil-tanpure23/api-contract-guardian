package com.example.apiguardian.analysis.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Persisted finding. Immutable once written; re-analysis replaces the full set atomically. */
@Entity
@Table(name = "contract_finding")
public class ContractFindingEntity {

    @Id
    private UUID id;
    @Column(name = "analysis_id", nullable = false, updatable = false)
    private UUID analysisId;
    @Column(name = "organization_id", nullable = false, updatable = false)
    private UUID organizationId;
    @Column(nullable = false, updatable = false)
    private String fingerprint;
    @Column(name = "rule_id", nullable = false, updatable = false)
    private String ruleId;
    @Column(name = "change_type", nullable = false, updatable = false)
    private String changeType;
    @Column(nullable = false, updatable = false)
    private String direction;
    @Column(nullable = false, updatable = false)
    private String compatibility;
    @Column(nullable = false, updatable = false)
    private String severity;
    @Column(nullable = false, updatable = false)
    private String title;
    @Column(nullable = false, updatable = false)
    private String description;
    @Column(updatable = false)
    private String operation;
    @Column(updatable = false)
    private String location;
    @Column(name = "base_pointer", updatable = false)
    private String basePointer;
    @Column(name = "head_pointer", updatable = false)
    private String headPointer;
    @Column(name = "base_value", updatable = false)
    private String baseValue;
    @Column(name = "head_value", updatable = false)
    private String headValue;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "evidence_json", nullable = false, updatable = false, columnDefinition = "jsonb")
    private Map<String, Object> evidence;
    @Column(name = "ai_contributed", nullable = false, updatable = false)
    private boolean aiContributed;
    @Column(nullable = false, updatable = false)
    private int position;
    @Column(name = "base_line", updatable = false)
    private Integer baseLine;
    @Column(name = "head_line", updatable = false)
    private Integer headLine;
    @Column(name = "root_cause_key", nullable = false, updatable = false)
    private String rootCauseKey;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected ContractFindingEntity() {
    }

    @SuppressWarnings("java:S107")
    public ContractFindingEntity(UUID analysisId, UUID organizationId, int position, String fingerprint, String ruleId,
                                 String changeType, String direction, String compatibility, String severity, String title,
                                 String description, String operation, String location, String basePointer,
                                 String headPointer, String baseValue, String headValue, Map<String, Object> evidence,
                                 boolean aiContributed, Integer baseLine, Integer headLine, String rootCauseKey) {
        this.id = UUID.randomUUID();
        this.analysisId = analysisId;
        this.organizationId = organizationId;
        this.position = position;
        this.fingerprint = fingerprint;
        this.ruleId = ruleId;
        this.changeType = changeType;
        this.direction = direction;
        this.compatibility = compatibility;
        this.severity = severity;
        this.title = title;
        this.description = description;
        this.operation = operation;
        this.location = location;
        this.basePointer = basePointer;
        this.headPointer = headPointer;
        this.baseValue = baseValue;
        this.headValue = headValue;
        this.evidence = evidence;
        this.aiContributed = aiContributed;
        this.baseLine = baseLine;
        this.headLine = headLine;
        this.rootCauseKey = rootCauseKey;
        this.createdAt = Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getAnalysisId() { return analysisId; }
    public String getFingerprint() { return fingerprint; }
    public String getRuleId() { return ruleId; }
    public String getChangeType() { return changeType; }
    public String getDirection() { return direction; }
    public String getCompatibility() { return compatibility; }
    public String getSeverity() { return severity; }
    public String getTitle() { return title; }
    public String getDescription() { return description; }
    public String getOperation() { return operation; }
    public String getLocation() { return location; }
    public String getBasePointer() { return basePointer; }
    public String getHeadPointer() { return headPointer; }
    public String getBaseValue() { return baseValue; }
    public String getHeadValue() { return headValue; }
    public Map<String, Object> getEvidence() { return evidence; }
    public boolean isAiContributed() { return aiContributed; }
    public int getPosition() { return position; }
    public Integer getBaseLine() { return baseLine; }
    public Integer getHeadLine() { return headLine; }
    public String getRootCauseKey() { return rootCauseKey; }
}
