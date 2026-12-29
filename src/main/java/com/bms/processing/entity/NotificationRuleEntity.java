package com.bms.processing.entity;

import com.bms.processing.service.notification.automation.NotificationTrigger;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/**
 * One notification automation: when {@link #getTrigger()} happens (and the optional filters match), tell the recipients named by
 * the rule's {@link RecipientRefEntity} rows in the chosen channels. The rule never stores the rendered message; the template is
 * referenced by id and read when the event happens, so a corrected template applies to the next event.
 */
@Entity
@Table(name = "notification_rule")
public class NotificationRuleEntity {

    /** Separator inside {@link #siteNames}; a site name may contain a comma but not this. */
    public static final String SITE_SEPARATOR = "|";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(length = 500)
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_code", nullable = false, length = 40)
    private NotificationTrigger trigger;

    @Column(nullable = false)
    private boolean enabled = false;

    @Column(name = "site_names", columnDefinition = "TEXT")
    private String siteNames;

    @Column(name = "order_type", length = 10)
    private String orderType;

    @Column(length = 20)
    private String vendor;

    @Column(name = "approaching_hours")
    private Integer approachingHours;

    @Column(name = "deliver_in_app", nullable = false)
    private boolean deliverInApp = true;

    @Column(name = "deliver_email", nullable = false)
    private boolean deliverEmail = false;

    @Column(name = "template_id")
    private Long templateId;

    /** 10202026 The in-app template (title and message) of a rule; null keeps the text the event itself carries. */
    @Column(name = "in_app_template_id")
    private Long inAppTemplateId;

    /** Optional words written on the rule itself, used instead of the template's for this rule only. Null: use the template. */
    @Column(name = "email_subject_override", length = 200)
    private String emailSubjectOverride;

    @Column(name = "email_body_override", columnDefinition = "TEXT")
    private String emailBodyOverride;

    @Column(name = "in_app_title_override", length = 100)
    private String inAppTitleOverride;

    @Column(name = "in_app_message_override", length = 300)
    private String inAppMessageOverride;

    @Column(name = "escalate_after_minutes")
    private Integer escalateAfterMinutes;

    @Column(name = "last_triggered_at")
    private Instant lastTriggeredAt;

    @Column(name = "created_by")
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_by")
    private String updatedBy;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(nullable = false)
    private long version;

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public NotificationTrigger getTrigger() {
        return trigger;
    }

    public void setTrigger(NotificationTrigger trigger) {
        this.trigger = trigger;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getSiteNames() {
        return siteNames;
    }

    public void setSiteNames(String siteNames) {
        this.siteNames = siteNames;
    }

    /** The sites the rule is limited to; empty means every site. */
    public List<String> sites() {
        if (siteNames == null || siteNames.isBlank()) {
            return List.of();
        }

        return Arrays.stream(siteNames.split("\\" + SITE_SEPARATOR)).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    public String getOrderType() {
        return orderType;
    }

    public void setOrderType(String orderType) {
        this.orderType = orderType;
    }

    public String getVendor() {
        return vendor;
    }

    public void setVendor(String vendor) {
        this.vendor = vendor;
    }

    public Integer getApproachingHours() {
        return approachingHours;
    }

    public void setApproachingHours(Integer approachingHours) {
        this.approachingHours = approachingHours;
    }

    public boolean isDeliverInApp() {
        return deliverInApp;
    }

    public void setDeliverInApp(boolean deliverInApp) {
        this.deliverInApp = deliverInApp;
    }

    public boolean isDeliverEmail() {
        return deliverEmail;
    }

    public void setDeliverEmail(boolean deliverEmail) {
        this.deliverEmail = deliverEmail;
    }

    public Long getTemplateId() {
        return templateId;
    }

    public void setTemplateId(Long templateId) {
        this.templateId = templateId;
    }

    public Long getInAppTemplateId() {
        return inAppTemplateId;
    }

    public void setInAppTemplateId(Long inAppTemplateId) {
        this.inAppTemplateId = inAppTemplateId;
    }

    public String getEmailSubjectOverride() {
        return emailSubjectOverride;
    }

    public void setEmailSubjectOverride(String emailSubjectOverride) {
        this.emailSubjectOverride = emailSubjectOverride;
    }

    public String getEmailBodyOverride() {
        return emailBodyOverride;
    }

    public void setEmailBodyOverride(String emailBodyOverride) {
        this.emailBodyOverride = emailBodyOverride;
    }

    public String getInAppTitleOverride() {
        return inAppTitleOverride;
    }

    public void setInAppTitleOverride(String inAppTitleOverride) {
        this.inAppTitleOverride = inAppTitleOverride;
    }

    public String getInAppMessageOverride() {
        return inAppMessageOverride;
    }

    public void setInAppMessageOverride(String inAppMessageOverride) {
        this.inAppMessageOverride = inAppMessageOverride;
    }

    public Integer getEscalateAfterMinutes() {
        return escalateAfterMinutes;
    }

    public void setEscalateAfterMinutes(Integer escalateAfterMinutes) {
        this.escalateAfterMinutes = escalateAfterMinutes;
    }

    public Instant getLastTriggeredAt() {
        return lastTriggeredAt;
    }

    public void setLastTriggeredAt(Instant lastTriggeredAt) {
        this.lastTriggeredAt = lastTriggeredAt;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public void setCreatedBy(String createdBy) {
        this.createdBy = createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public String getUpdatedBy() {
        return updatedBy;
    }

    public void setUpdatedBy(String updatedBy) {
        this.updatedBy = updatedBy;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }

    public long getVersion() {
        return version;
    }
}
