package dev.saquib.payments;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import static dev.saquib.payments.Domain.*;

@Component
public class Store {
    final JdbcTemplate jdbc;

    public Store(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Order order(String id, boolean lock) {
        List<Order> rows =
                jdbc.query(
                        "SELECT * FROM orders WHERE id=?" + (lock ? " FOR UPDATE" : ""),
                        Store::mapOrder,
                        id);
        if (rows.isEmpty()) throw new Missing("Order not found");
        return rows.get(0);
    }

    Payment payment(String id) {
        List<Payment> rows =
                jdbc.query(
                        "SELECT * FROM payments WHERE id=?",
                        (r, n) ->
                                new Payment(
                                        r.getString("id"),
                                        r.getString("order_id"),
                                        PaymentStatus.valueOf(r.getString("status"))),
                        id);
        if (rows.isEmpty()) throw new Missing("Payment not found");
        return rows.get(0);
    }

    static Order mapOrder(ResultSet r, int n) throws SQLException {
        return new Order(
                r.getString("id"),
                r.getString("sku"),
                r.getInt("quantity"),
                r.getLong("amount_cents"),
                r.getString("status"),
                r.getBoolean("reserved"),
                r.getBoolean("outage_reservation"),
                r.getObject("expires_at", OffsetDateTime.class).toInstant(),
                r.getString("current_payment"));
    }
}
