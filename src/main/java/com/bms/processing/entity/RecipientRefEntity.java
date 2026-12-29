package com.bms.processing.entity;

import com.bms.processing.service.notification.automation.RecipientKind;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * One recipient entry: a kind (a person, a role, a group, the responsible organization ...) and, for the kinds that need one, a
 * value. It belongs to a rule, to a rule's escalation or to a recipient group. Dynamic kinds hold no value and are resolved
 * from the case when the notification is delivered.
 */
@Entity
@Table(name = "notification_recipient_ref")
public class RecipientRefEntity {

    public enum Owner {
        RULE, ESCALATION, GROUP
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(name = "owner_type", nullable = false, length = 15)
    private Owner ownerType;

    @Column(name = "owner_id", nullable = false)
    private Long ownerId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private RecipientKind kind;

    @Column(name = "ref_value", length = 320)
    private String value;

    public RecipientRefEntity() {
    }

    public RecipientRefEntity(Owner ownerType, Long ownerId, RecipientKind kind, String value) {
        this.ownerType = ownerType;
        this.ownerId = ownerId;
        this.kind = kind;
        this.value = value;
    }

    public Long getId() {
        return id;
    }

    public Owner getOwnerType() {
        return ownerType;
    }

    public Long getOwnerId() {
        return ownerId;
    }

    public RecipientKind getKind() {
        return kind;
    }

    public String getValue() {
        return value;
    }
}
