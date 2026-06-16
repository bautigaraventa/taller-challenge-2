package com.taller.charges;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.*;

import static org.junit.jupiter.api.Assertions.assertFalse;

class AuditLogTest {
    @Test
    void doesNotLogCardToken() {
        Logger logger = Logger.getLogger(AuditLog.class.getName());
        List<String> messages = new ArrayList<>();
        Handler handler = new Handler() {
            public void publish(LogRecord r) { messages.add(r.getMessage()); }
            public void flush() {}
            public void close() {}
        };
        logger.addHandler(handler);
        logger.setLevel(Level.ALL);
        try {
            Charge charge = new Charge("ch_test123", 10.0, "USD",
                    "person@example.com", "Order", "succeeded", Instant.now().toString());
            new AuditLog().logCharge(charge, "person@example.com");

            assertFalse(messages.stream().anyMatch(m -> m.contains("tok_")),
                    "audit log must not contain a card token: " + messages);
            assertFalse(messages.stream().anyMatch(m -> m.toLowerCase().contains("card=")),
                    "audit log must not contain a card field: " + messages);
        } finally {
            logger.removeHandler(handler);
        }
    }
}
