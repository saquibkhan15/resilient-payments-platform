package dev.saquib.payments;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class DemoSeed implements ApplicationRunner {
    private final Store store;
    private final TransactionTemplate tx;

    public DemoSeed(
            Store store, org.springframework.transaction.PlatformTransactionManager manager) {
        this.store = store;
        this.tx = new TransactionTemplate(manager);
    }

    @Override
    public void run(ApplicationArguments args) {
        tx.executeWithoutResult(
                s -> {
                    if (store.jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM demo_control", Integer.class)
                            == 0)
                        store.jdbc.update(
                                "INSERT INTO demo_control(id,mode,outage) VALUES"
                                    + " (1,'NORMAL',FALSE)");
                    if (store.jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM inventory WHERE sku='BOOK-001'",
                                    Integer.class)
                            == 0)
                        store.jdbc.update(
                                "INSERT INTO inventory(sku,available,price_cents) VALUES"
                                    + " ('BOOK-001',100,2500)");
                });
    }
}
