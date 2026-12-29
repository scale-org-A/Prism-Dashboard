package com.bms.processing.service;

import org.springframework.security.access.prepost.PreAuthorize;
import com.bms.processing.entity.CaseIssueEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.CaseIssueStatus;
import com.bms.processing.repository.CaseIssueRepository;
import com.bms.processing.model.CaseIssueType;
import com.bms.processing.model.CaseIssueSource;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Service;

import java.util.List;
import java.time.LocalDateTime;

@Service
public class CaseIssueService {

    private final CaseIssueRepository caseIssueRepository;
    private final AuditEventService auditEventService;
    private final org.springframework.context.ApplicationEventPublisher events;

    public CaseIssueService(
        CaseIssueRepository caseIssueRepository,
        AuditEventService auditEventService,
        org.springframework.context.ApplicationEventPublisher events
    ) {
        this.caseIssueRepository = caseIssueRepository;
        this.auditEventService = auditEventService;
        this.events = events;
    }

    @PreAuthorize("@access.canRead(authentication)")
    public List<CaseIssueEntity> findAll() {
        return caseIssueRepository.findAll();
    }

    @PreAuthorize("@access.canEditOrBms(authentication)")
    public CaseIssueEntity save(CaseIssueEntity issue) {
        return caseIssueRepository.save(issue);
    }

    @PreAuthorize("@access.canEditOrBms(authentication)")
    public void delete(CaseIssueEntity issue) {
        caseIssueRepository.delete(issue);
    }

    @PreAuthorize("@access.canRead(authentication)")
    public List<CaseIssueEntity> findByCaseRecord(CaseRecordEntity caseRecord) {
        return caseIssueRepository.findByCaseRecord(caseRecord);
    }

    @PreAuthorize("@access.canRead(authentication)")
    public List<CaseIssueEntity> findActiveByCaseRecord(CaseRecordEntity caseRecord) {
        return caseIssueRepository.findByCaseRecordAndStatus(
                caseRecord,
                CaseIssueStatus.ACTIVE
        );
    }

    @PreAuthorize("@access.canRead(authentication)")
    public String buildActiveIssueSummary(CaseRecordEntity caseRecord) {
        List<CaseIssueEntity> activeIssues = findActiveByCaseRecord(caseRecord);

        if (activeIssues.isEmpty()) {
            return "";
        }

        return activeIssues.stream()
                .map(issue ->
                        "[" + issue.getIssueSource() + "] "
                                + issue.getTitle()
                                + ": "
                                + issue.getDescription()
                )
                .collect(java.util.stream.Collectors.joining("\n"));
    }

    @Transactional
    @PreAuthorize("@access.canEditOrBms(authentication)")
    public CaseIssueEntity createIssue(
            CaseRecordEntity caseRecord,
            CaseIssueSource issueSource,
            CaseIssueType issueType,
            boolean blocking,
            String title,
            String description,
            String createdBy
    ) {
        CaseIssueEntity issue = new CaseIssueEntity();

        issue.setCaseRecord(caseRecord);
        issue.setIssueType(issueType);
        issue.setStatus(CaseIssueStatus.ACTIVE);
        issue.setBlocking(blocking);
        issue.setTitle(title);
        issue.setDescription(description);
        issue.setCreatedBy(createdBy);
        issue.setCreatedAt(LocalDateTime.now());
        issue.setIssueSource(issueSource);

        //added in to account for issue resolution
        CaseIssueEntity savedIssue = caseIssueRepository.save(issue);
        auditEventService.logTimelineEvent(
                "CASE_ISSUE_CREATED",
                caseRecord,
                savedIssue.getTitle(),
                null,
                savedIssue.getDescription(),
                createdBy
        );

        events.publishEvent(new DomainEvents.CaseIssueCreated(savedIssue.getId(), caseRecord.getId(), blocking, createdBy));

        return savedIssue;
    }

    //adding transactional here again because of *lazy proxies* - updated 08192026
    @Transactional
    //added this for issue updated, for better tracking 08182026
    @PreAuthorize("@access.canEditOrBms(authentication)")
    public CaseIssueEntity updateIssue(
            CaseIssueEntity issue,
            CaseIssueSource issueSource,
            CaseIssueType issueType,
            boolean blocking,
            String title,
            String description,
            String updatedBy
    ) {
        String oldValue =
                "Source=" + issue.getIssueSource()
                        + ", Category=" + issue.getIssueType()
                        + ", Blocking=" + issue.getBlocking()
                        + ", Note=" + issue.getDescription();

        issue.setIssueSource(issueSource);
        issue.setIssueType(issueType);
        issue.setBlocking(blocking);
        issue.setTitle(title);
        issue.setDescription(description);

        CaseIssueEntity savedIssue = caseIssueRepository.save(issue);

        String newValue =
                "Source=" + savedIssue.getIssueSource()
                        + ", Category=" + savedIssue.getIssueType()
                        + ", Blocking=" + savedIssue.getBlocking()
                        + ", Note=" + savedIssue.getDescription();

        auditEventService.logTimelineEvent(
                "CASE_ISSUE_UPDATED",
                savedIssue.getCaseRecord(),
                savedIssue.getTitle(),
                oldValue,
                newValue,
                updatedBy
        );

        return savedIssue;
    }

    @Transactional
    @PreAuthorize("@access.canEditOrBms(authentication)")
    public CaseIssueEntity resolveIssue(
        CaseIssueEntity issue,
        String resolvedBy,
        String resolutionNote
    ) {
        issue.setStatus(CaseIssueStatus.RESOLVED);
        issue.setResolvedBy(resolvedBy);
        issue.setResolvedAt(LocalDateTime.now());
        issue.setResolutionNote(resolutionNote);

        CaseIssueEntity savedIssue = caseIssueRepository.save(issue);
        auditEventService.logTimelineEvent(
                "CASE_ISSUE_RESOLVED",
                savedIssue.getCaseRecord(),
                savedIssue.getTitle(),
                "ACTIVE",
                resolutionNote,
                resolvedBy
        );

        // 10162026 tells the people waiting on a blocked case that it is moving again (handled after the commit)
        events.publishEvent(new DomainEvents.CaseIssueResolved(
                savedIssue.getId(), savedIssue.getCaseRecord().getId(), Boolean.TRUE.equals(savedIssue.getBlocking()), resolvedBy));

        return savedIssue;
    }


    //updated 08182026 to account for new issue system centralzation
    @PreAuthorize("@access.canEditOrBms(authentication)")
    public void resolveActiveIssueBySourceAndType(
            CaseRecordEntity caseRecord,
            CaseIssueSource issueSource,
            CaseIssueType issueType,
            String resolvedBy,
            String resolutionNote
    ) {
        findActiveByCaseRecord(caseRecord).stream()
                .filter(issue -> issue.getIssueSource() == issueSource)
                .filter(issue -> issue.getIssueType() == issueType)
                .forEach(issue ->
                        resolveIssue(
                                issue,
                                resolvedBy,
                                resolutionNote
                        )
                );
    }

    @PreAuthorize("@access.canRead(authentication)")
    public List<CaseIssueEntity> findByStatus(CaseIssueStatus status) {
        return caseIssueRepository.findByStatus(status);
    }

    @PreAuthorize("@access.canRead(authentication)")
    public List<CaseIssueEntity> findByStatusWithCaseRecord(CaseIssueStatus status) {
        return caseIssueRepository.findByStatusWithCaseRecord(status);
    }
    
}