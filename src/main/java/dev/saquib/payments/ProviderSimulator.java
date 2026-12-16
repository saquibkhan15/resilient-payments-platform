package dev.saquib.payments;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import static dev.saquib.payments.Domain.*;

/** Persistent fake provider. Its transaction commits separately from the application result. */
@Component
public class ProviderSimulator {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public ProviderSimulator(
            JdbcTemplate jdbc, org.springframework.transaction.PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(manager);
        this.tx.setPropagationBehavior(
                org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public ProviderStatus submit(String reference, long amountCents) {
        ProviderMode mode =
                tx.execute(
                        s -> {
                            String value =
                                    jdbc.queryForObject(
                                            "SELECT mode FROM demo_control WHERE id=1 FOR UPDATE",
                                            String.class);
                            ProviderMode selected = ProviderMode.valueOf(value);
                            if (selected == ProviderMode.UNAVAILABLE
                                    || selected == ProviderMode.TIMEOUT_BEFORE_CHARGE)
                                return selected;
                            List<String> existing =
                                    jdbc.queryForList(
                                            "SELECT status FROM provider_payments WHERE"
                                                + " reference=?",
                                            String.class,
                                            reference);
                            if (existing.isEmpty()) {
                                ProviderStatus result =
                                        selected == ProviderMode.DECLINE
                                                ? ProviderStatus.DECLINED
                                                : selected == ProviderMode.PROCESSING
                                                        ? ProviderStatus.PROCESSING
                                                        : ProviderStatus.SUCCEEDED;
                                jdbc.update(
                                        "INSERT INTO"
                                            + " provider_payments(reference,amount_cents,status,charge_count)"
                                            + " VALUES (?,?,?,?)",
                                        reference,
                                        amountCents,
                                        result.name(),
                                        result == ProviderStatus.SUCCEEDED ? 1 : 0);
                            } else {
                                Long original =
                                        jdbc.queryForObject(
                                                "SELECT amount_cents FROM provider_payments WHERE"
                                                    + " reference=?",
                                                Long.class,
                                                reference);
                                if (original != amountCents)
                                    throw new Conflict(
                                            "Provider reference reused with different amount");
                            }
                            return selected;
                        });
        if (mode == ProviderMode.UNAVAILABLE
                || mode == ProviderMode.TIMEOUT_BEFORE_CHARGE
                || mode == ProviderMode.CHARGE_THEN_TIMEOUT) throw new ProviderUnavailable();
        return stored(reference);
    }

    public ProviderStatus lookup(String reference) {
        if (mode() == ProviderMode.UNAVAILABLE) throw new ProviderUnavailable();
        return stored(reference);
    }

    private ProviderStatus stored(String reference) {
        List<String> rows =
                jdbc.queryForList(
                        "SELECT status FROM provider_payments WHERE reference=?",
                        String.class,
                        reference);
        return rows.isEmpty() ? ProviderStatus.NOT_FOUND : ProviderStatus.valueOf(rows.get(0));
    }

    public ProviderMode mode() {
        return ProviderMode.valueOf(
                jdbc.queryForObject("SELECT mode FROM demo_control WHERE id=1", String.class));
    }

    public void complete(String reference, ProviderStatus result) {
        if (result != ProviderStatus.SUCCEEDED && result != ProviderStatus.DECLINED)
            throw new Conflict("A final result is required");
        tx.executeWithoutResult(
                s -> {
                    jdbc.queryForObject(
                            "SELECT mode FROM demo_control WHERE id=1 FOR UPDATE", String.class);
                    int changed =
                            jdbc.update(
                                    "UPDATE provider_payments SET status=?,charge_count=? WHERE"
                                        + " reference=? AND status='PROCESSING'",
                                    result.name(),
                                    result == ProviderStatus.SUCCEEDED ? 1 : 0,
                                    reference);
                    if (changed == 0 && stored(reference) != result)
                        throw new Conflict("Payment missing or already has another final result");
                });
    }
}
