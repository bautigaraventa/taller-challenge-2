package com.taller.charges;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.UUID;
import java.util.logging.Logger;

@Service
public class ChargesService {
    private static final Logger log = Logger.getLogger(ChargesService.class.getName());

    @Value("${stripe.api.key:}")
    private String stripeApiKey;

    @Autowired private ChargeStore store;
    @Autowired private PaymentProcessor processor;
    @Autowired private AuditLog audit;

    public Charge createCharge(ChargeRequest req) {
        // Claim the idempotency key and run the payment atomically: the processor
        // runs at most once per key, so concurrent retries with the same key share
        // a single charge instead of each creating their own (no duplicate charges).
        return store.getOrCreate(req.idempotencyKey(), () -> {
            Charge charge = processor.charge(req, stripeApiKey);
            audit.logCharge(charge, req.customerEmail());
            return charge;
        });
    }
}

@Service
class PaymentProcessor {
    public Charge charge(ChargeRequest req, String apiKey) {
        try { Thread.sleep(250); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        String id = "ch_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        return new Charge(id, req.amount(), req.currency(), req.customerEmail(), req.description(), "succeeded", Instant.now().toString());
    }
}

@Service
class AuditLog {
    private static final Logger log = Logger.getLogger(AuditLog.class.getName());

    public void logCharge(Charge charge, String customerEmail) {
        log.info(String.format(
                "audit charge=%s amount=%s %s email=%s desc=%s at=%s",
                charge.id(), charge.amount(), charge.currency(), customerEmail,
                charge.description(), charge.createdAt()
        ));
    }
}
