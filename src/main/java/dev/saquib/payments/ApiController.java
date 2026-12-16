package dev.saquib.payments;

import java.util.List;
import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import static dev.saquib.payments.Domain.*;

/** Local demo APIs; bind to localhost. Production auth and callback signing are future work. */
@RestController
public class ApiController {
    private final PaymentService payments;
    private final ProviderSimulator provider;
    private final RecoveryWorker worker;
    private final OutboxDispatcher dispatcher;
    private final Store store;

    public ApiController(
            PaymentService payments,
            ProviderSimulator provider,
            RecoveryWorker worker,
            OutboxDispatcher dispatcher,
            Store store) {
        this.payments = payments;
        this.provider = provider;
        this.worker = worker;
        this.dispatcher = dispatcher;
        this.store = store;
    }

    public record Checkout(
            @NotBlank @Size(max = 100) String checkoutKey,
            @NotBlank String sku,
            @Min(1) int quantity) {}

    public record ProviderConfig(@NotNull ProviderMode mode, boolean outage) {}

    public record ProviderCompletion(@NotNull ProviderStatus status) {}

    @GetMapping("/api/products")
    public List<Map<String, Object>> products() {
        return payments.products();
    }

    @PostMapping("/api/orders")
    @ResponseStatus(HttpStatus.CREATED)
    public Order checkout(@Valid @RequestBody Checkout request) {
        return payments.createOrder(request.checkoutKey(), request.sku(), request.quantity());
    }

    @GetMapping("/api/orders/{id}")
    public Order order(@PathVariable String id) {
        return payments.order(id);
    }

    @PostMapping("/api/orders/{id}/pay")
    public Payment pay(@PathVariable String id) {
        return payments.pay(id);
    }

    @GetMapping("/api/payments/{id}")
    public Payment payment(@PathVariable String id) {
        return payments.payment(id);
    }

    @PostMapping("/demo/provider")
    public Map<String, String> config(@Valid @RequestBody ProviderConfig request) {
        payments.configureProvider(request.mode(), request.outage());
        return Map.of("mode", request.mode().name());
    }

    @PostMapping("/demo/provider/payments/{id}/complete")
    public Map<String, String> complete(
            @PathVariable String id, @Valid @RequestBody ProviderCompletion request) {
        provider.complete(id, request.status());
        return Map.of("status", request.status().name());
    }

    @PostMapping("/demo/callbacks/{id}")
    public Payment callback(@PathVariable String id) {
        return payments.confirmCallback(id);
    }

    @PostMapping("/demo/reconcile/{id}")
    public Payment reconcile(@PathVariable String id) {
        return payments.reconcile(id);
    }

    @PostMapping("/demo/workers/run")
    public Map<String, Object> run() {
        payments.expireReservations();
        return Map.of(
                "recoveryJobProcessed",
                worker.runOne(),
                "outboxEventsProcessed",
                dispatcher.dispatch());
    }

    @PostMapping("/demo/recovery/{id}/redrive")
    public Map<String, String> redrive(@PathVariable String id) {
        worker.redrive(id);
        return Map.of("state", "READY");
    }

    @GetMapping("/demo/status")
    public Map<String, Object> status() {
        return Map.of(
                "jobs",
                store.jdbc.queryForList("SELECT * FROM recovery_jobs"),
                "outbox",
                store.jdbc.queryForList("SELECT * FROM outbox"),
                "fulfilments",
                store.jdbc.queryForList("SELECT * FROM fulfilments"),
                "refundRequests",
                store.jdbc.queryForList("SELECT * FROM refund_requests"),
                "providerPayments",
                store.jdbc.queryForList(
                        "SELECT reference,status,charge_count FROM provider_payments"));
    }

    @ExceptionHandler(Conflict.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String, String> conflict(Conflict e) {
        return Map.of("error", e.getMessage());
    }

    @ExceptionHandler(Missing.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public Map<String, String> missing(Missing e) {
        return Map.of("error", e.getMessage());
    }

    @ExceptionHandler(ProviderUnavailable.class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    public Map<String, String> unavailable(ProviderUnavailable e) {
        return Map.of("error", e.getMessage());
    }
}
