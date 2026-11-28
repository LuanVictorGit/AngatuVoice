package br.com.angatusistemas.voicerelay.services;

import br.com.angatusistemas.lib.task.Task;

/**
 * The hourly housekeeping: files no message or profile took, the ceiling on attachments, and rate-limit entries that no
 * longer limit anyone.
 *
 * @author Angatu Sistemas
 */
public final class Maintenance {

    private static final long EVERY_MS = 3_600_000;

    private Maintenance() {
    }

    public static void start() {
        Task.runTimerWithFixedDelay(() -> {
            AttachmentStore.sweepUnbound();
            AttachmentStore.enforceLimit();
            MediaStore.sweepUnused();
            AdminService.forgetOldFailures();
            NetHub.sweep();
            SearchService.sweep();
            ReportService.sweep();
        }, EVERY_MS, EVERY_MS);
    }
}
