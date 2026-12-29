package com.bms.processing.model;

/** Whose work a task is: one person's, or a team's to claim. */
public enum TaskScope {
    /** One person's work (assigned, or waiting to be taken). */
    INDIVIDUAL("Individual"),
    /** Work for a team: any member of the team can claim it. */
    TEAM("Team");

    private final String label;

    TaskScope(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
