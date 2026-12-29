package com.bms.processing.service.queue;

import java.util.List;

/** Shapes shared by the operational queues. A queue is a VIEW over existing records; nothing here is stored. */
public final class QueueModel {

    private QueueModel() {
    }

    public enum Target {
        CASE, TASK, STUDY, ISSUE, NONE
    }

    public enum Severity {
        NORMAL, ATTENTION, CRITICAL
    }

    /** One line in a queue, with where it leads. {@code label} and {@code detail} may contain patient names: show only to authorized users. */
    public record Row(String label, String detail, Target target, Long id) {
    }

    /**
     * @param key         stable identifier used by the UI for routing and preferences
     * @param route       the page that shows the whole queue, or null
     * @param count       the real size of the queue (rows may be a capped sample)
     */
    public record Snapshot(String key, String title, String description, long count, Severity severity, String route, List<Row> rows) {
    }

    /** Implemented once per queue. Providers call only secured services, so each respects the signed-in user's rights. */
    public interface Provider {

        String key();

        Snapshot snapshot();
    }
}
