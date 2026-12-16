package dev.saquib.payments;

import java.time.Clock;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import static dev.saquib.payments.Domain.*;

@Component
public class OutboxDispatcher {
    private final Store store;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final boolean enabled;

    public OutboxDispatcher(
            Store store,
            Clock clock,
            org.springframework.transaction.PlatformTransactionManager manager,
            @Value("${payments.worker-enabled:true}") boolean enabled) {
        this.store = store;
        this.clock = clock;
        this.tx = new TransactionTemplate(manager);
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "${payments.worker-delay-ms:1000}")
    public void scheduled() {
        if (enabled) dispatch();
    }

    public int dispatch() {
        List<Event> events =
                store.jdbc.query(
                        "SELECT * FROM outbox WHERE delivered=FALSE ORDER BY created_at LIMIT 100",
                        (r, n) ->
                                new Event(
                                        r.getString("id"),
                                        r.getString("order_id"),
                                        r.getString("event_type")));
        for (Event event : events) deliver(event);
        return events.size();
    }

    public void deliver(Event event) {
        tx.executeWithoutResult(
                s -> {
                    store.order(
                            event.orderId(), true); // also serialises duplicate consumer deliveries
                    if (event.type().equals("PAYMENT_SUCCEEDED")) {
                        Integer count =
                                store.jdbc.queryForObject(
                                        "SELECT COUNT(*) FROM fulfilments WHERE order_id=?",
                                        Integer.class,
                                        event.orderId());
                        if (count == 0)
                            store.jdbc.update(
                                    "INSERT INTO fulfilments(order_id,created_at) VALUES (?,?)",
                                    event.orderId(),
                                    timestamp(clock.instant()));
                    } else if (event.type().equals("REFUND_REQUIRED")) {
                        Integer count =
                                store.jdbc.queryForObject(
                                        "SELECT COUNT(*) FROM refund_requests WHERE order_id=?",
                                        Integer.class,
                                        event.orderId());
                        if (count == 0)
                            store.jdbc.update(
                                    "INSERT INTO refund_requests(order_id,status,created_at) VALUES"
                                        + " (?,'PENDING_REVIEW',?)",
                                    event.orderId(),
                                    timestamp(clock.instant()));
                    } else throw new Conflict("Unsupported outbox event");
                    store.jdbc.update("UPDATE outbox SET delivered=TRUE WHERE id=?", event.id());
                });
    }
}
