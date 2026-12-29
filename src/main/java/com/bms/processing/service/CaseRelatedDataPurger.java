package com.bms.processing.service;

/**
 * Implemented by every feature that keeps data about a case in its own table (tasks, status history, validation
 * results, ...). {@link PatientDeletionService} calls each purger inside the permanent-deletion transaction, so a
 * failure anywhere rolls the whole deletion back and nothing is half-deleted.
 *
 * A purger removes or detaches only what the case owns. Audit rows are never purged: they have no foreign key to the
 * case precisely so the deletion itself stays on record.
 */
public interface CaseRelatedDataPurger {

    void purge(Long caseId);
}
