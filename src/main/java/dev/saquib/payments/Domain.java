package dev.saquib.payments;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

public final class Domain {
    private Domain() {}

    public enum PaymentStatus {
        CONFIRMATION_PENDING,
        SUCCEEDED,
        DECLINED
    }

    public enum ProviderStatus {
        NOT_FOUND,
        PROCESSING,
        SUCCEEDED,
        DECLINED
    }

    public enum ProviderMode {
        NORMAL,
        CHARGE_THEN_TIMEOUT,
        TIMEOUT_BEFORE_CHARGE,
        PROCESSING,
        DECLINE,
        UNAVAILABLE
    }

    public record Order(
            String id,
            String sku,
            int quantity,
            long amountCents,
            String status,
            boolean reserved,
            boolean outageReservation,
            Instant expiresAt,
            String currentPayment) {}

    public record Payment(String id, String orderId, PaymentStatus status) {}

    public record Job(String paymentId, String token, int pollCount, int failures) {}

    public record Event(String id, String orderId, String type) {}

    static OffsetDateTime timestamp(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    public static class Conflict extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public Conflict(String message) {
            super(message);
        }
    }

    public static class Missing extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public Missing(String message) {
            super(message);
        }
    }

    public static class ProviderUnavailable extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public ProviderUnavailable() {
            super("Provider response unavailable; payment outcome unknown");
        }
    }
}
