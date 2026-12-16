package dev.saquib.payments;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import static dev.saquib.payments.Domain.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(
        properties = {
            "spring.datasource.url=${TEST_DB_URL:jdbc:h2:mem:scenarios;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000}",
            "spring.datasource.username=${TEST_DB_USER:sa}",
            "spring.datasource.password=${TEST_DB_PASSWORD:}",
            "payments.worker-enabled=false"
        })
class PaymentScenariosTest {
    @Autowired PaymentService payments;
    @Autowired Store store;
    @MockitoSpyBean ProviderSimulator provider;
    @Autowired RecoveryWorker worker;
    @Autowired OutboxDispatcher dispatcher;
    @Autowired MutableClock clock;

    static class MutableClock extends Clock {
        private final AtomicReference<Instant> time = new AtomicReference<>();

        void set(Instant value) {
            time.set(value);
        }

        void advance(long seconds) {
            time.updateAndGet(t -> t.plusSeconds(seconds));
        }

        @Override
        public Instant instant() {
            return time.get();
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    @TestConfiguration
    static class TimeConfig {
        @Bean
        @Primary
        MutableClock testClock() {
            MutableClock c = new MutableClock();
            c.set(Instant.parse("2026-10-04T00:00:00Z"));
            return c;
        }
    }

    @BeforeEach
    void clean() {
        reset(provider);
        clock.set(Instant.parse("2026-10-04T00:00:00Z"));
        for (String table :
                List.of(
                        "fulfilments",
                        "refund_requests",
                        "outbox",
                        "recovery_jobs",
                        "provider_payments",
                        "payments",
                        "orders",
                        "inventory",
                        "demo_control")) store.jdbc.update("DELETE FROM " + table);
        store.jdbc.update("INSERT INTO demo_control(id,mode,outage) VALUES (1,'NORMAL',FALSE)");
        store.jdbc.update(
                "INSERT INTO inventory(sku,available,price_cents) VALUES ('BOOK-001',100,2500)");
    }

    Order order() {
        return payments.createOrder(UUID.randomUUID().toString(), "BOOK-001", 1);
    }

    int count(String table) {
        return store.jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    int stock() {
        return store.jdbc.queryForObject(
                "SELECT available FROM inventory WHERE sku='BOOK-001'", Integer.class);
    }

    int charges() {
        return store.jdbc.queryForObject(
                "SELECT COALESCE(SUM(charge_count),0) FROM provider_payments", Integer.class);
    }

    Payment pending(Order order) {
        payments.configureProvider(ProviderMode.PROCESSING, false);
        return payments.pay(order.id());
    }

    @Test
    void successfulPaymentCreatesOneFulfilment() {
        Payment p = payments.pay(order().id());
        assertEquals(PaymentStatus.SUCCEEDED, p.status());
        assertEquals(1, count("outbox"));
        dispatcher.dispatch();
        dispatcher.dispatch();
        assertEquals(1, count("fulfilments"));
        assertEquals(1, charges());
        assertEquals(99, stock());
    }

    @Test
    void checkoutReplayDoesNotReserveTwice() {
        Order first = payments.createOrder("checkout-1", "BOOK-001", 2);
        assertEquals(first.id(), payments.createOrder("checkout-1", "BOOK-001", 2).id());
        assertEquals(98, stock());
        assertEquals(1, count("orders"));
        assertThrows(Conflict.class, () -> payments.createOrder("checkout-1", "BOOK-001", 3));
    }

    @Test
    void pendingPayAgainReturnsSameReference() {
        Order order = order();
        Payment first = pending(order);
        assertEquals(first.id(), payments.pay(order.id()).id());
        assertEquals(1, count("payments"));
        assertEquals(1, count("provider_payments"));
    }

    @Test
    void chargedThenTimedOutIsRecoveredWithoutAnotherCharge() {
        payments.configureProvider(ProviderMode.CHARGE_THEN_TIMEOUT, false);
        Payment p = payments.pay(order().id());
        assertEquals(PaymentStatus.CONFIRMATION_PENDING, p.status());
        assertEquals(1, charges());
        payments.configureProvider(ProviderMode.NORMAL, false);
        assertEquals(PaymentStatus.SUCCEEDED, payments.reconcile(p.id()).status());
        assertEquals(1, charges());
    }

    @Test
    void timeoutBeforeChargeRetriesOriginalReference() {
        payments.configureProvider(ProviderMode.TIMEOUT_BEFORE_CHARGE, false);
        Payment p = payments.pay(order().id());
        assertEquals(0, charges());
        payments.configureProvider(ProviderMode.NORMAL, false);
        Payment recovered = payments.reconcile(p.id());
        assertEquals(p.id(), recovered.id());
        assertEquals(PaymentStatus.SUCCEEDED, recovered.status());
        assertEquals(1, charges());
    }

    @Test
    void processingPaymentIsNotResubmitted() {
        Payment p = pending(order());
        for (int i = 0; i < 5; i++)
            assertEquals(PaymentStatus.CONFIRMATION_PENDING, payments.reconcile(p.id()).status());
        assertEquals(1, count("provider_payments"));
        assertEquals(0, charges());
    }

    @Test
    void simultaneousCallbackAndPollProduceOneEvent() throws Exception {
        Payment p = pending(order());
        provider.complete(p.id(), ProviderStatus.SUCCEEDED);
        race(() -> payments.confirmCallback(p.id()), () -> payments.reconcile(p.id()));
        assertEquals(1, count("outbox"));
        assertEquals(PaymentStatus.SUCCEEDED, payments.payment(p.id()).status());
    }

    @Test
    void concurrentPayRequestsCreateOneAttempt() throws Exception {
        Order order = order();
        payments.configureProvider(ProviderMode.PROCESSING, false);
        race(() -> payments.pay(order.id()), () -> payments.pay(order.id()));
        assertEquals(1, count("payments"));
        assertEquals(1, count("recovery_jobs"));
        assertEquals(1, count("provider_payments"));
    }

    @Test
    void concurrentStockReservationsCannotOversell() throws Exception {
        store.jdbc.update("UPDATE inventory SET available=1 WHERE sku='BOOK-001'");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Boolean>> results =
                    pool.invokeAll(List.of(() -> tryOrder(), () -> tryOrder()));
            int successes = 0;
            for (Future<Boolean> result : results)
                if (result.get(10, TimeUnit.SECONDS)) successes++;
            assertEquals(1, successes);
            assertEquals(0, stock());
        } finally {
            pool.shutdownNow();
        }
    }

    boolean tryOrder() {
        try {
            order();
            return true;
        } catch (Conflict soldOut) {
            return false;
        }
    }

    @Test
    void duplicateConsumerDeliveryDoesNotRepeatFulfilment() throws Exception {
        payments.pay(order().id());
        Event event =
                store.jdbc.queryForObject(
                        "SELECT * FROM outbox",
                        (r, n) ->
                                new Event(
                                        r.getString("id"),
                                        r.getString("order_id"),
                                        r.getString("event_type")));
        race(
                () -> {
                    dispatcher.deliver(event);
                    return null;
                },
                () -> {
                    dispatcher.deliver(event);
                    return null;
                });
        assertEquals(1, count("fulfilments"));
    }

    @Test
    void declineReleasesStockAndAllowsNewAttempt() {
        Order order = order();
        payments.configureProvider(ProviderMode.DECLINE, false);
        Payment failed = payments.pay(order.id());
        assertEquals(PaymentStatus.DECLINED, failed.status());
        assertEquals(100, stock());
        payments.configureProvider(ProviderMode.NORMAL, false);
        Payment retry = payments.pay(order.id());
        assertNotEquals(failed.id(), retry.id());
        assertEquals(PaymentStatus.SUCCEEDED, retry.status());
        assertEquals(1, charges());
        assertEquals(99, stock());
    }

    @Test
    void fourHourExpiryDoesNotDeclareUnknownPaymentDeclined() {
        Order order = order();
        Payment p = pending(order);
        clock.advance(4 * 3600);
        payments.expireReservations();
        payments.expireReservations();
        assertEquals(100, stock());
        assertEquals("EXPIRED", payments.order(order.id()).status());
        assertEquals(PaymentStatus.CONFIRMATION_PENDING, payments.payment(p.id()).status());
    }

    @Test
    void lateSuccessCreatesRefundRequestInsteadOfFulfilment() {
        Order order = order();
        Payment p = pending(order);
        clock.advance(4 * 3600 + 1);
        payments.expireReservations();
        provider.complete(p.id(), ProviderStatus.SUCCEEDED);
        payments.confirmCallback(p.id());
        dispatcher.dispatch();
        assertEquals("REFUND_REQUIRED", payments.order(order.id()).status());
        assertEquals(100, stock());
        assertEquals(0, count("fulfilments"));
        assertEquals(1, count("refund_requests"));
        assertEquals(PaymentStatus.SUCCEEDED, payments.payment(p.id()).status());
    }

    @Test
    void outageReservesOnlyHalfOfAvailableSnapshot() {
        payments.configureProvider(ProviderMode.UNAVAILABLE, true);
        payments.createOrder("first-half", "BOOK-001", 50);
        assertThrows(Conflict.class, () -> payments.createOrder("too-many", "BOOK-001", 1));
        assertEquals(50, stock());
        payments.configureProvider(ProviderMode.NORMAL, false);
        payments.createOrder("normal-rest", "BOOK-001", 50);
        assertEquals(0, stock());
    }

    @Test
    void outageDoesNotSendOrdinaryPendingPaymentsToDlq() {
        payments.configureProvider(ProviderMode.UNAVAILABLE, true);
        Payment p = payments.pay(order().id());
        for (int i = 0; i < 8; i++) {
            clock.advance(61);
            assertTrue(worker.runOne());
        }
        assertEquals(
                "READY",
                store.jdbc.queryForObject(
                        "SELECT state FROM recovery_jobs WHERE payment_id=?",
                        String.class,
                        p.id()));
        assertEquals(
                0,
                store.jdbc.queryForObject(
                        "SELECT failures FROM recovery_jobs WHERE payment_id=?",
                        Integer.class,
                        p.id()));
    }

    @Test
    void workerReclaimsExpiredLease() {
        Payment p = pending(order());
        provider.complete(p.id(), ProviderStatus.SUCCEEDED);
        store.jdbc.update(
                "UPDATE recovery_jobs SET lease_token='abandoned-worker',lease_until=? WHERE"
                    + " payment_id=?",
                timestamp(clock.instant().plusSeconds(30)),
                p.id());
        clock.advance(6);
        assertFalse(worker.runOne());
        clock.advance(25);
        assertTrue(worker.runOne());
        assertEquals(PaymentStatus.SUCCEEDED, payments.payment(p.id()).status());
    }

    @Test
    void technicalFailuresGoToDlqAndCanBeRedriven() {
        Payment p = pending(order());
        doThrow(new IllegalStateException("simulated worker defect")).when(provider).lookup(p.id());
        for (int i = 0; i < 5; i++) {
            clock.advance(61);
            assertTrue(worker.runOne());
        }
        assertEquals(
                "DLQ",
                store.jdbc.queryForObject(
                        "SELECT state FROM recovery_jobs WHERE payment_id=?",
                        String.class,
                        p.id()));
        assertEquals(PaymentStatus.CONFIRMATION_PENDING, payments.payment(p.id()).status());
        reset(provider);
        provider.complete(p.id(), ProviderStatus.SUCCEEDED);
        worker.redrive(p.id());
        assertTrue(worker.runOne());
        assertEquals(PaymentStatus.SUCCEEDED, payments.payment(p.id()).status());
    }

    @Test
    void outboxFailureRollsBackPaymentStateChange() {
        Order order = order();
        Payment p = pending(order);
        store.jdbc.update(
                "INSERT INTO outbox(id,order_id,event_type,created_at) VALUES"
                    + " (?,?,'PAYMENT_SUCCEEDED',?)",
                UUID.randomUUID().toString(),
                order.id(),
                timestamp(clock.instant()));
        assertThrows(
                org.springframework.dao.DataIntegrityViolationException.class,
                () -> payments.finish(p.id(), ProviderStatus.SUCCEEDED));
        assertEquals(PaymentStatus.CONFIRMATION_PENDING, payments.payment(p.id()).status());
        assertTrue(payments.order(order.id()).reserved());
    }

    @Test
    void crashBoundaryAfterProviderCommitIsRecovered() {
        payments.configureProvider(ProviderMode.TIMEOUT_BEFORE_CHARGE, false);
        Payment p = payments.pay(order().id());
        payments.configureProvider(ProviderMode.NORMAL, false);
        provider.submit(
                p.id(),
                payments.order(p.orderId())
                        .amountCents()); // charge committed; deliberately omit local finish
        assertEquals(PaymentStatus.CONFIRMATION_PENDING, payments.payment(p.id()).status());
        clock.advance(6);
        assertTrue(worker.runOne());
        assertEquals(PaymentStatus.SUCCEEDED, payments.payment(p.id()).status());
        assertEquals(1, charges());
    }

    private void race(Callable<?> first, Callable<?> second) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<?> a =
                    pool.submit(
                            () -> {
                                start.await();
                                return first.call();
                            });
            Future<?> b =
                    pool.submit(
                            () -> {
                                start.await();
                                return second.call();
                            });
            start.countDown();
            a.get(15, TimeUnit.SECONDS);
            b.get(15, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }
}
