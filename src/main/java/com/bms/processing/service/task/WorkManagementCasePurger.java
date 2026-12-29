package com.bms.processing.service.task;

import com.bms.processing.repository.CaseAssignmentEventRepository;
import com.bms.processing.repository.CaseAssignmentRepository;
import com.bms.processing.repository.CaseTaskEventRepository;
import com.bms.processing.repository.CaseTaskRepository;
import com.bms.processing.service.CaseRelatedDataPurger;
import org.springframework.stereotype.Component;

/** Removes ownership and tasks of a case that is being permanently deleted (in the same transaction). */
@Component
public class WorkManagementCasePurger implements CaseRelatedDataPurger {

    private final CaseTaskRepository tasks;
    private final CaseTaskEventRepository taskEvents;
    private final CaseAssignmentRepository assignments;
    private final CaseAssignmentEventRepository assignmentEvents;

    public WorkManagementCasePurger(
            CaseTaskRepository tasks,
            CaseTaskEventRepository taskEvents,
            CaseAssignmentRepository assignments,
            CaseAssignmentEventRepository assignmentEvents
    ) {
        this.tasks = tasks;
        this.taskEvents = taskEvents;
        this.assignments = assignments;
        this.assignmentEvents = assignmentEvents;
    }

    @Override
    public void purge(Long caseId) {
        taskEvents.deleteByCaseRecordId(caseId);
        tasks.deleteByCaseRecordId(caseId);
        assignmentEvents.deleteByCaseRecordId(caseId);
        assignments.deleteByCaseRecordId(caseId);
    }
}
