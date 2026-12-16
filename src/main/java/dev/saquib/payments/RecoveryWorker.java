package dev.saquib.payments;

import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import static dev.saquib.payments.Domain.*;

@Component
public class RecoveryWorker {
    private final Store store;
    private final PaymentService payments;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final boolean enabled;
    private final int maxFailures;

    public RecoveryWorker(
            Store store,
            PaymentService payments,
            Clock clock,
            org.springframework.transaction.PlatformTransactionManager manager,
            @Value("${payments.worker-enabled:true}") boolean enabled,
            @Value("${payments.max-worker-failures:5}") int maxFailures) {
        this.store = store;
        this.payments = payments;
        this.clock = clock;
        this.tx = new TransactionTemplate(manager);
        this.enabled = enabled;
        this.maxFailures = maxFailures;
    }

    @Scheduled(fixedDelayString = "${payments.worker-delay-ms:1000}")
    public void scheduled() {
        if (enabled) {
            payments.expireReservations();
            for (int i = 0; i < 20 && runOne(); i++) {}
        }
    }

    public boolean runOne() {
        Job job =
                tx.execute(
                        s -> {
                            List<Job> jobs =
                                    store.jdbc.query(
                                            "SELECT * FROM recovery_jobs WHERE state='READY' AND"
                                                + " due_at<=? AND (lease_until IS NULL OR"
                                                + " lease_until<=?) ORDER BY due_at LIMIT 1 FOR"
                                                + " UPDATE SKIP LOCKED",
                                            (r, n) ->
                                                    new Job(
                                                            r.getString("payment_id"),
                                                            UUID.randomUUID().toString(),
                                                            r.getInt("poll_count"),
                                                            r.getInt("failures")),
                                            timestamp(clock.instant()),
                                            timestamp(clock.instant()));
                            if (jobs.isEmpty()) return null;
                            Job claimed = jobs.get(0);
                            store.jdbc.update(
                                    "UPDATE recovery_jobs SET lease_until=?,lease_token=? WHERE"
                                        + " payment_id=?",
                                    timestamp(clock.instant().plusSeconds(30)),
                                    claimed.token(),
                                    claimed.paymentId());
                            return claimed;
                        });
        if (job == null) return false;
        try {
            Payment result = payments.reconcile(job.paymentId());
            if (result.status() == PaymentStatus.CONFIRMATION_PENDING) reschedule(job, false, null);
        } catch (ProviderUnavailable unavailable) {
            // Provider outage is a business condition, not a poison message; keep polling.
            reschedule(job, false, "PROVIDER_UNAVAILABLE");
        } catch (RuntimeException failure) {
            reschedule(job, true, failure.getClass().getSimpleName());
        }
        return true;
    }

    private void reschedule(Job job, boolean technicalFailure, String error) {
        int failures = job.failures() + (technicalFailure ? 1 : 0);
        long delay = Math.min(60, 5L * (1L << Math.min(job.pollCount(), 4)));
        store.jdbc.update(
                "UPDATE recovery_jobs SET"
                    + " state=?,due_at=?,lease_until=NULL,lease_token=NULL,poll_count=poll_count+1,failures=?,last_error=?"
                    + " WHERE payment_id=? AND lease_token=? AND state='READY'",
                failures >= maxFailures ? "DLQ" : "READY",
                timestamp(clock.instant().plusSeconds(delay)),
                failures,
                error,
                job.paymentId(),
                job.token());
    }

    public void redrive(String reference) {
        int changed =
                store.jdbc.update(
                        "UPDATE recovery_jobs SET"
                            + " state='READY',failures=0,poll_count=0,due_at=?,last_error=NULL,lease_until=NULL,lease_token=NULL"
                            + " WHERE payment_id=? AND state='DLQ'",
                        timestamp(clock.instant()),
                        reference);
        if (changed == 0) throw new Conflict("No dead-letter job found");
    }
}
