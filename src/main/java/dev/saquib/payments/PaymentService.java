package dev.saquib.payments;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import static dev.saquib.payments.Domain.*;

@Service
public class PaymentService {
    private final Store store;
    private final ProviderSimulator provider;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final int reservationHours;

    public PaymentService(
            Store store,
            ProviderSimulator provider,
            org.springframework.transaction.PlatformTransactionManager manager,
            Clock clock,
            @Value("${payments.reservation-hours:4}") int reservationHours) {
        this.store = store;
        this.provider = provider;
        this.tx = new TransactionTemplate(manager);
        this.clock = clock;
        this.reservationHours = reservationHours;
    }

    public List<Map<String, Object>> products() {
        return store.jdbc.queryForList(
                "SELECT sku,available,price_cents FROM inventory ORDER BY sku");
    }

    public Order createOrder(String checkoutKey, String sku, int quantity) {
        if (checkoutKey == null
                || checkoutKey.isBlank()
                || checkoutKey.length() > 100
                || quantity < 1)
            throw new Conflict("Valid checkout key and positive quantity required");
        return tx.execute(
                s -> {
                    // Demo control lock serialises checkout replay and outage transitions across
                    // instances.
                    boolean outage =
                            store.jdbc.queryForObject(
                                    "SELECT outage FROM demo_control WHERE id=1 FOR UPDATE",
                                    Boolean.class);
                    List<String> existing =
                            store.jdbc.queryForList(
                                    "SELECT id FROM orders WHERE checkout_key=?",
                                    String.class,
                                    checkoutKey);
                    if (!existing.isEmpty()) {
                        Order previous = store.order(existing.get(0), false);
                        if (!previous.sku().equals(sku) || previous.quantity() != quantity)
                            throw new Conflict("Checkout key reused for a different request");
                        return previous;
                    }
                    long unitPrice = reserve(sku, quantity, outage);
                    long amount = Math.multiplyExact(unitPrice, quantity);
                    String id = UUID.randomUUID().toString();
                    store.jdbc.update(
                            "INSERT INTO"
                                + " orders(id,checkout_key,sku,quantity,amount_cents,status,reserved,outage_reservation,expires_at)"
                                + " VALUES (?,?,?,?,?,'AWAITING_PAYMENT',TRUE,?,?)",
                            id,
                            checkoutKey,
                            sku,
                            quantity,
                            amount,
                            outage,
                            timestamp(clock.instant().plus(Duration.ofHours(reservationHours))));
                    return store.order(id, false);
                });
    }

    private long reserve(String sku, int quantity, boolean outage) {
        List<Map<String, Object>> rows =
                store.jdbc.queryForList("SELECT * FROM inventory WHERE sku=? FOR UPDATE", sku);
        if (rows.isEmpty()) throw new Missing("Product not found");
        Map<String, Object> product = rows.get(0);
        int available = ((Number) product.get("available")).intValue();
        int quota = ((Number) product.get("outage_quota")).intValue();
        int held = ((Number) product.get("outage_reserved")).intValue();
        if (available < quantity) throw new Conflict("Insufficient stock");
        if (outage && quantity > quota - held)
            throw new Conflict(
                    "Payment outage reservation limit reached; browsing and cart remain available");
        store.jdbc.update(
                "UPDATE inventory SET available=available-?,outage_reserved=outage_reserved+? WHERE"
                    + " sku=?",
                quantity,
                outage ? quantity : 0,
                sku);
        return ((Number) product.get("price_cents")).longValue();
    }

    private record Attempt(Payment payment, boolean created) {}

    public Payment pay(String orderId) {
        Attempt attempt =
                tx.execute(
                        s -> {
                            Order order = store.order(orderId, true);
                            if (order.currentPayment() != null) {
                                Payment current = store.payment(order.currentPayment());
                                if (current.status() != PaymentStatus.DECLINED)
                                    return new Attempt(current, false);
                            }
                            if (!order.expiresAt().isAfter(clock.instant()))
                                throw new Conflict("Order reservation window expired");
                            if (!order.reserved()) {
                                boolean outage =
                                        store.jdbc.queryForObject(
                                                "SELECT outage FROM demo_control WHERE id=1 FOR"
                                                    + " UPDATE",
                                                Boolean.class);
                                reserve(order.sku(), order.quantity(), outage);
                                store.jdbc.update(
                                        "UPDATE orders SET"
                                            + " reserved=TRUE,outage_reservation=?,status='AWAITING_PAYMENT'"
                                            + " WHERE id=?",
                                        outage,
                                        orderId);
                            }
                            String reference = UUID.randomUUID().toString();
                            store.jdbc.update(
                                    "INSERT INTO payments(id,order_id,status,created_at) VALUES"
                                        + " (?,?,'CONFIRMATION_PENDING',?)",
                                    reference,
                                    orderId,
                                    timestamp(clock.instant()));
                            store.jdbc.update(
                                    "UPDATE orders SET current_payment=? WHERE id=?",
                                    reference,
                                    orderId);
                            store.jdbc.update(
                                    "INSERT INTO recovery_jobs(payment_id,state,due_at) VALUES"
                                        + " (?,'READY',?)",
                                    reference,
                                    timestamp(clock.instant().plusSeconds(5)));
                            return new Attempt(store.payment(reference), true);
                        });
        if (attempt.created()) {
            // Deliberately outside the application transaction: no DB lock spans the provider call.
            try {
                finish(
                        attempt.payment().id(),
                        provider.submit(
                                attempt.payment().id(), store.order(orderId, false).amountCents()));
            } catch (ProviderUnavailable unknown) {
                /* Durable job already exists; customer sees pending. */
            }
        }
        return store.payment(attempt.payment().id());
    }

    public Payment reconcile(String reference) {
        Payment payment = store.payment(reference);
        if (payment.status() != PaymentStatus.CONFIRMATION_PENDING) return payment;
        ProviderStatus result = provider.lookup(reference);
        if (result == ProviderStatus.NOT_FOUND) {
            Order order = store.order(payment.orderId(), false);
            // The simulator's lookup is strongly consistent and its submission is idempotent.
            result =
                    order.expiresAt().isAfter(clock.instant())
                            ? provider.submit(reference, order.amountCents())
                            : ProviderStatus.DECLINED;
        }
        finish(reference, result);
        return store.payment(reference);
    }

    public Payment confirmCallback(String reference) {
        // Simulator callback acts as a hint; the provider is queried for authoritative status.
        ProviderStatus verified = provider.lookup(reference);
        if (verified == ProviderStatus.NOT_FOUND)
            throw new Conflict("Provider has no matching payment");
        finish(reference, verified);
        return store.payment(reference);
    }

    public void finish(String reference, ProviderStatus result) {
        if (result != ProviderStatus.SUCCEEDED && result != ProviderStatus.DECLINED) return;
        Payment before = store.payment(reference);
        tx.executeWithoutResult(
                s -> {
                    Order order = store.order(before.orderId(), true);
                    Payment current =
                            store.payment(
                                    reference); // re-read after acquiring the shared order lock
                    if (current.status() != PaymentStatus.CONFIRMATION_PENDING) return;
                    if (!reference.equals(order.currentPayment()))
                        throw new Conflict("Payment is not the current attempt");
                    boolean expired = !order.expiresAt().isAfter(clock.instant());
                    if (result == ProviderStatus.SUCCEEDED) {
                        store.jdbc.update(
                                "UPDATE payments SET status='SUCCEEDED' WHERE id=?", reference);
                        if (expired || !order.reserved()) {
                            release(order);
                            store.jdbc.update(
                                    "UPDATE orders SET status='REFUND_REQUIRED' WHERE id=?",
                                    order.id());
                            event(order.id(), "REFUND_REQUIRED");
                        } else {
                            // Reserved units are sold; do not return them to available stock.
                            if (order.outageReservation())
                                store.jdbc.update(
                                        "UPDATE inventory SET outage_reserved=outage_reserved-?"
                                            + " WHERE sku=?",
                                        order.quantity(),
                                        order.sku());
                            store.jdbc.update(
                                    "UPDATE orders SET"
                                        + " status='PAID',reserved=FALSE,outage_reservation=FALSE"
                                        + " WHERE id=?",
                                    order.id());
                            event(order.id(), "PAYMENT_SUCCEEDED");
                        }
                    } else {
                        store.jdbc.update(
                                "UPDATE payments SET status='DECLINED' WHERE id=?", reference);
                        release(order);
                        store.jdbc.update(
                                "UPDATE orders SET status=? WHERE id=?",
                                expired ? "EXPIRED" : "PAYMENT_DECLINED",
                                order.id());
                    }
                    store.jdbc.update(
                            "UPDATE recovery_jobs SET"
                                + " state='DONE',lease_until=NULL,lease_token=NULL WHERE"
                                + " payment_id=?",
                            reference);
                });
    }

    private void event(String orderId, String type) {
        store.jdbc.update(
                "INSERT INTO outbox(id,order_id,event_type,created_at) VALUES (?,?,?,?)",
                UUID.randomUUID().toString(),
                orderId,
                type,
                timestamp(clock.instant()));
    }

    private void release(Order order) {
        if (!order.reserved()) return;
        store.jdbc.update(
                "UPDATE inventory SET available=available+?,outage_reserved=outage_reserved-? WHERE"
                    + " sku=?",
                order.quantity(),
                order.outageReservation() ? order.quantity() : 0,
                order.sku());
        store.jdbc.update(
                "UPDATE orders SET reserved=FALSE,outage_reservation=FALSE WHERE id=?", order.id());
    }

    public void expireReservations() {
        List<String> ids =
                store.jdbc.queryForList(
                        "SELECT id FROM orders WHERE reserved=TRUE AND expires_at<=?",
                        String.class,
                        timestamp(clock.instant()));
        for (String id : ids)
            tx.executeWithoutResult(
                    s -> {
                        Order order = store.order(id, true);
                        if (order.reserved() && !order.expiresAt().isAfter(clock.instant())) {
                            release(order);
                            store.jdbc.update("UPDATE orders SET status='EXPIRED' WHERE id=?", id);
                            // Payment remains pending: reservation expiry is not proof of provider
                            // cancellation.
                        }
                    });
    }

    public Order order(String id) {
        return store.order(id, false);
    }

    public Payment payment(String id) {
        return store.payment(id);
    }

    public void configureProvider(ProviderMode mode, boolean outage) {
        tx.executeWithoutResult(
                s -> {
                    boolean wasOutage =
                            store.jdbc.queryForObject(
                                    "SELECT outage FROM demo_control WHERE id=1 FOR UPDATE",
                                    Boolean.class);
                    if (outage && !wasOutage) {
                        // Include reservations surviving a previous outage when taking the new
                        // snapshot.
                        store.jdbc.update(
                                "UPDATE inventory SET"
                                    + " outage_quota=outage_reserved+FLOOR(available/2.0)");
                    }
                    store.jdbc.update(
                            "UPDATE demo_control SET mode=?,outage=? WHERE id=1",
                            mode.name(),
                            outage);
                });
    }
}
