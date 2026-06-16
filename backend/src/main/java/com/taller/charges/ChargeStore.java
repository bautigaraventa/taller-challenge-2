package com.taller.charges;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

@Component
public class ChargeStore {
    private final Map<String, Charge> byKey = new ConcurrentHashMap<>();
    private final Map<String, Charge> byId = new ConcurrentHashMap<>();
    private final List<Charge> all = new CopyOnWriteArrayList<>();

    public Charge findByKey(String key) {
        return byKey.get(key);
    }

    /**
     * Atomically returns the charge for {@code key}, creating it via {@code creator}
     * only if no charge exists for that key yet. The creator runs at most once per
     * key; concurrent callers with the same key block until it completes and then
     * receive the same charge. This is what guarantees an idempotency key maps to
     * exactly one charge even under concurrent retries.
     */
    public Charge getOrCreate(String key, Supplier<Charge> creator) {
        return byKey.computeIfAbsent(key, k -> {
            Charge charge = creator.get();
            byId.put(charge.id(), charge);
            all.add(charge);
            return charge;
        });
    }

    public Charge findById(String id) {
        return byId.get(id);
    }

    public List<Charge> latest() {
        return all.stream().toList();
    }

    public List<Charge> findByEmail(String email) {
        if (email == null || email.isBlank()) {
            return List.of();
        }
        String target = email.trim();

        List<Charge> results = new ArrayList<>();
        for (Charge c : all) {
            if (c.customerEmail() != null && c.customerEmail().equalsIgnoreCase(target)) {
                results.add(c);
            }
        }
        return results;
    }
}
