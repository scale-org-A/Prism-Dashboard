package com.bms.processing.entity;

import com.bms.processing.model.ProtocolAttribute;
import com.bms.processing.model.RequirementSeverity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * One line of a protocol rule: series whose {@code attribute} matches {@code pattern} (case-insensitive wildcard with
 * {@code *} and {@code ?}) must appear at least {@code minCount} and, when set, at most {@code maxCount} times.
 */
@Entity
@Table(name = "protocol_requirement")
public class ProtocolRequirementEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "rule_id", nullable = false)
    private Long ruleId;

    @Column(nullable = false, length = 120)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ProtocolAttribute attribute = ProtocolAttribute.SERIES_DESCRIPTION;

    @Column(nullable = false, length = 200)
    private String pattern;

    @Column(name = "min_count", nullable = false)
    private int minCount = 1;

    @Column(name = "max_count")
    private Integer maxCount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private RequirementSeverity severity = RequirementSeverity.BLOCKING;

    @Column(nullable = false)
    private int position;

    public Long getId() { return id; }

    public Long getRuleId() { return ruleId; }

    public void setRuleId(Long ruleId) { this.ruleId = ruleId; }

    public String getName() { return name; }

    public void setName(String name) { this.name = name; }

    public ProtocolAttribute getAttribute() { return attribute; }

    public void setAttribute(ProtocolAttribute attribute) { this.attribute = attribute; }

    public String getPattern() { return pattern; }

    public void setPattern(String pattern) { this.pattern = pattern; }

    public int getMinCount() { return minCount; }

    public void setMinCount(int minCount) { this.minCount = minCount; }

    public Integer getMaxCount() { return maxCount; }

    public void setMaxCount(Integer maxCount) { this.maxCount = maxCount; }

    public RequirementSeverity getSeverity() { return severity; }

    public void setSeverity(RequirementSeverity severity) { this.severity = severity; }

    public int getPosition() { return position; }

    public void setPosition(int position) { this.position = position; }
}
