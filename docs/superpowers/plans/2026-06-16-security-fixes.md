# Security Fixes Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Close the security defects flagged in the charge flow and support search UI (and the related ones found nearby), each guarded by an adversarial regression test.

**Architecture:** Spring Boot backend (`com.taller.charges`) with an in-memory `ChargeStore`; React + Vite frontend. Fixes are root-cause: remove secrets/PII from where they don't belong, escape untrusted data at the HTML sink, and make support search an exact match instead of a substring scan. Each fix gets a failing test first (TDD), since the existing tests are happy-path only.

**Tech Stack:** Java 17, Spring Boot 3.3.4, JUnit 5 + Spring Boot Test; React 18, Vite, Vitest + Testing Library.

## Global Constraints

- Backend test command: `cd backend && mvn test`. Single class: `mvn test -Dtest=ClassName`.
- Frontend test command: `cd frontend && npm test -- --run` (vitest, jsdom environment).
- Java version: 17. Do not add new dependencies — `org.springframework.web.util.HtmlUtils` (from `spring-boot-starter-web`) is already available.
- Do all work on a dedicated branch, not `main`. Commit after every task.
- The leaked `sk_live_...` key must be treated as compromised: rotating it in Stripe is an operational follow-up outside this plan; this plan only removes it from source.

---

## Task 0: Create working branch

- [ ] **Step 1: Branch off main**

```bash
cd "c:/Users/Asus/Desktop/challenge/taller-challange"
git checkout -b fix/security-charge-and-search
```

---

## Task 1: Externalize the hardcoded Stripe secret key

**Files:**
- Modify: `backend/src/main/java/com/taller/charges/ChargesService.java:14-15`
- Create: `backend/src/main/resources/application.properties` (if absent; else modify)
- Test: `backend/src/test/java/com/taller/charges/NoHardcodedSecretsTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `ChargesService` reads the key from Spring config property `stripe.api.key` (env var `STRIPE_API_KEY`), no literal secret in source.

- [ ] **Step 1: Write the failing test** — scans main sources for a live-key pattern.

`backend/src/test/java/com/taller/charges/NoHardcodedSecretsTest.java`:
```java
package com.taller.charges;

import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

class NoHardcodedSecretsTest {
    @Test
    void noLiveSecretKeysInMainSources() throws Exception {
        Path root = Path.of("src/main/java");
        try (Stream<Path> paths = Files.walk(root)) {
            var offenders = paths
                    .filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> {
                        try { return Files.readString(p).contains("sk_live_"); }
                        catch (Exception e) { throw new RuntimeException(e); }
                    })
                    .map(Path::toString)
                    .toList();
            assertTrue(offenders.isEmpty(),
                    "hardcoded live secret key found in: " + offenders);
        }
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd backend && mvn test -Dtest=NoHardcodedSecretsTest`
Expected: FAIL — offenders list contains `ChargesService.java`.

- [ ] **Step 3: Write minimal implementation** — inject the key from config.

In `ChargesService.java`, remove the literal constant and read from config. Replace lines 14-15 (the `STRIPE_API_KEY` constant) with an injected field, and update the usage:
```java
    @org.springframework.beans.factory.annotation.Value("${stripe.api.key:}")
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
```
(Note: `audit.logCharge(...)` loses its card-token argument — Task 2 changes that method's signature. If implementing Task 1 alone first, keep `req.cardToken()` here and remove it in Task 2.)

Create/append `backend/src/main/resources/application.properties`:
```properties
stripe.api.key=${STRIPE_API_KEY:}
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `cd backend && mvn test -Dtest=NoHardcodedSecretsTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/com/taller/charges/ChargesService.java backend/src/main/resources/application.properties backend/src/test/java/com/taller/charges/NoHardcodedSecretsTest.java
git commit -m "fix(security): externalize Stripe secret key out of source"
```

---

## Task 2: Stop writing the card token to audit logs

**Files:**
- Modify: `backend/src/main/java/com/taller/charges/ChargesService.java` (`AuditLog.logCharge` + the call site)
- Test: `backend/src/test/java/com/taller/charges/AuditLogTest.java`

**Interfaces:**
- Consumes: `Charge` record, `AuditLog`.
- Produces: `AuditLog.logCharge(Charge charge, String customerEmail)` — no `cardToken` parameter; nothing card-related is logged.

- [ ] **Step 1: Write the failing test** — capture the logger output and assert the card token never appears.

`backend/src/test/java/com/taller/charges/AuditLogTest.java`:
```java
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
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd backend && mvn test -Dtest=AuditLogTest`
Expected: FAIL — `logCharge` still has 3 args (compile error) or logs `card=`.

- [ ] **Step 3: Write minimal implementation** — drop the card token from the audit method and call site.

In `ChargesService.java`, replace the `AuditLog.logCharge` method:
```java
    public void logCharge(Charge charge, String customerEmail) {
        log.info(String.format(
                "audit charge=%s amount=%s %s email=%s desc=%s at=%s",
                charge.id(), charge.amount(), charge.currency(), customerEmail,
                charge.description(), charge.createdAt()
        ));
    }
```
And ensure the call site in `createCharge` is `audit.logCharge(charge, req.customerEmail());` (already set in Task 1).

- [ ] **Step 4: Run tests to verify they pass**

Run: `cd backend && mvn test -Dtest=AuditLogTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/com/taller/charges/ChargesService.java backend/src/test/java/com/taller/charges/AuditLogTest.java
git commit -m "fix(security): stop logging card token in audit log"
```

---

## Task 3: Escape untrusted input in the support render-message endpoint (XSS)

**Files:**
- Modify: `backend/src/main/java/com/taller/charges/ChargesController.java:42-46`
- Test: `backend/src/test/java/com/taller/charges/SupportMessageXssTest.java`

**Interfaces:**
- Consumes: `ChargesController`.
- Produces: `/support/render-message` HTML-escapes `customerName` before interpolation, so no raw `<`/`>` from input reaches the response HTML.

- [ ] **Step 1: Write the failing test** — a script payload must come back escaped.

`backend/src/test/java/com/taller/charges/SupportMessageXssTest.java`:
```java
package com.taller.charges;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SupportMessageXssTest {
    @Test
    void escapesHtmlInCustomerName() {
        ChargesController controller = new ChargesController();
        Map<String, String> out = controller.renderSupportMessage(
                Map.of("customerName", "<script>alert(1)</script>"));
        String html = out.get("html");

        assertFalse(html.contains("<script>"),
                "raw script tag must not survive into html: " + html);
        assertTrue(html.contains("&lt;script&gt;"),
                "script tag should be html-escaped: " + html);
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd backend && mvn test -Dtest=SupportMessageXssTest`
Expected: FAIL — `html` contains the raw `<script>`.

- [ ] **Step 3: Write minimal implementation** — escape with Spring's `HtmlUtils`.

In `ChargesController.java`, add the import and escape `name`:
```java
import org.springframework.web.util.HtmlUtils;
```
```java
    @PostMapping("/support/render-message")
    public Map<String, String> renderSupportMessage(@RequestBody Map<String, String> body) {
        String name = body.getOrDefault("customerName", "customer");
        String safeName = HtmlUtils.htmlEscape(name);
        return Map.of("html", "<strong>Support note for " + safeName + "</strong>");
    }
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `cd backend && mvn test -Dtest=SupportMessageXssTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/com/taller/charges/ChargesController.java backend/src/test/java/com/taller/charges/SupportMessageXssTest.java
git commit -m "fix(security): html-escape customer name in support render-message (XSS)"
```

---

## Task 4: Make support search an exact match and remove the SQL-injection string

**Files:**
- Modify: `backend/src/main/java/com/taller/charges/ChargeStore.java:49-60`
- Test: `backend/src/test/java/com/taller/charges/SupportSearchTest.java`

**Interfaces:**
- Consumes: `ChargeStore.getOrCreate(String, Supplier<Charge>)`, `Charge`.
- Produces: `ChargeStore.findByEmail(String email)` returns only charges whose `customerEmail` equals `email` case-insensitively (trimmed); blank/null input returns an empty list; no SQL string is built or logged.

- [ ] **Step 1: Write the failing test** — substring leakage, blank-all leakage, and exact match.

`backend/src/test/java/com/taller/charges/SupportSearchTest.java`:
```java
package com.taller.charges;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class SupportSearchTest {
    private final AtomicInteger seq = new AtomicInteger();

    private Charge seed(ChargeStore store, String email) {
        String id = "ch_" + seq.incrementAndGet();
        return store.getOrCreate("key_" + id, () ->
                new Charge(id, 10.0, "USD", email, "d", "succeeded", Instant.now().toString()));
    }

    @Test
    void exactMatchReturnsOnlyThatCustomer() {
        ChargeStore store = new ChargeStore();
        seed(store, "alice@example.com");
        seed(store, "bob@example.com");

        List<Charge> results = store.findByEmail("alice@example.com");
        assertEquals(1, results.size());
        assertEquals("alice@example.com", results.get(0).customerEmail());
    }

    @Test
    void substringDoesNotLeakOtherCustomers() {
        ChargeStore store = new ChargeStore();
        seed(store, "alice@example.com");
        seed(store, "bob@example.com");

        assertTrue(store.findByEmail("example.com").isEmpty(),
                "domain substring must not return any customer");
        assertTrue(store.findByEmail("alice").isEmpty(),
                "partial local-part must not match");
    }

    @Test
    void blankReturnsNothing() {
        ChargeStore store = new ChargeStore();
        seed(store, "alice@example.com");

        assertTrue(store.findByEmail("").isEmpty());
        assertTrue(store.findByEmail("   ").isEmpty());
        assertTrue(store.findByEmail(null).isEmpty());
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd backend && mvn test -Dtest=SupportSearchTest`
Expected: FAIL — `substringDoesNotLeakOtherCustomers` and `blankReturnsNothing` fail (current `contains` logic matches them).

- [ ] **Step 3: Write minimal implementation** — exact, normalized match; delete the SQL string and its log line.

Replace `findByEmail` in `ChargeStore.java` with:
```java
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
```
Remove the now-unused `Logger log` field only if nothing else uses it (leave the import of `java.util.logging.Logger` removal to the compiler/IDE; if `log` is unused after this, delete the field and import).

- [ ] **Step 4: Run tests to verify they pass**

Run: `cd backend && mvn test -Dtest=SupportSearchTest`
Expected: PASS (all three).

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/com/taller/charges/ChargeStore.java backend/src/test/java/com/taller/charges/SupportSearchTest.java
git commit -m "fix(security): exact-match support search, remove SQL-injection string"
```

---

## Task 5: Frontend — encode the search query and stop leaking the card token

**Files:**
- Modify: `frontend/src/api.js:16-20`
- Modify: `frontend/src/App.jsx:23-25, 31`
- Test: `frontend/src/api.test.js` (create)
- Test: `frontend/src/App.test.jsx` (extend)

**Interfaces:**
- Consumes: `searchByEmail(email)` from `./api`.
- Produces: `searchByEmail` requests `/customers/search?email=<URL-encoded>`; `App` no longer writes the card token to `localStorage` or `console`.

- [ ] **Step 1: Write the failing tests**

Create `frontend/src/api.test.js`:
```js
import { afterEach, describe, expect, it, vi } from 'vitest';
import { searchByEmail } from './api';

afterEach(() => { vi.restoreAllMocks(); });

describe('searchByEmail', () => {
  it('URL-encodes the email in the query string', async () => {
    const fetchMock = vi.fn().mockResolvedValue({
      ok: true,
      json: async () => []
    });
    vi.stubGlobal('fetch', fetchMock);

    await searchByEmail('a+b@example.com');

    const calledUrl = fetchMock.mock.calls[0][0];
    expect(calledUrl).toContain('email=a%2Bb%40example.com');
    expect(calledUrl).not.toContain('a+b@example.com');
  });
});
```

Extend `frontend/src/App.test.jsx` with a card-token storage check:
```js
import { fireEvent } from '@testing-library/react';

it('does not persist the card token to localStorage', () => {
  localStorage.clear();
  render(<App />);
  const cardInput = screen.getByLabelText(/card token/i);
  fireEvent.change(cardInput, { target: { value: 'tok_secret_123' } });
  expect(localStorage.getItem('lastCardToken')).toBeNull();
});
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `cd frontend && npm test -- --run`
Expected: FAIL — `searchByEmail` sends the raw email; `localStorage` holds `tok_secret_123`.

- [ ] **Step 3: Write minimal implementation**

In `frontend/src/api.js`, encode the email:
```js
export async function searchByEmail(email) {
  const response = await fetch(`${API_BASE}/customers/search?email=${encodeURIComponent(email)}`);
  if (!response.ok) throw new Error('Search failed');
  return response.json();
}
```

In `frontend/src/App.jsx`, delete the `useEffect` that writes to `localStorage` (lines 23-25) and the `console.log` of the card token (line 31). Remove the now-unused `useEffect` import if nothing else uses it.

- [ ] **Step 4: Run tests to verify they pass**

Run: `cd frontend && npm test -- --run`
Expected: PASS (all tests, including the existing render test).

- [ ] **Step 5: Commit**

```bash
git add frontend/src/api.js frontend/src/App.jsx frontend/src/api.test.js frontend/src/App.test.jsx
git commit -m "fix(security): encode search email, stop leaking card token client-side"
```

---

## Task 6: Full regression run

- [ ] **Step 1: Run the entire backend suite**

Run: `cd backend && mvn test`
Expected: PASS — including the pre-existing `IdempotencyConcurrencyTest`.

- [ ] **Step 2: Run the entire frontend suite**

Run: `cd frontend && npm test -- --run`
Expected: PASS.

- [ ] **Step 3: Final review of the diff**

Run: `git diff main...HEAD --stat` and confirm only the intended files changed.

---

## Out of scope (note to reviewer)

- `@CrossOrigin(origins = "*")` in `ChargesController` is a permissive CORS policy. It wasn't in the flagged areas; tightening it to a known origin is a sensible follow-up but is left out to keep this plan focused. Flag if you want it added.
- Rotating the leaked `sk_live_` key in Stripe is an operational task outside the repo.

## Self-Review notes

- Spec coverage: Stripe key (T1), card token in logs (T2), XSS (T3), SQL string + over-broad search (T4), frontend query encoding + card token leak (T5), regression (T6). All flagged + found issues covered.
- Type consistency: `AuditLog.logCharge(Charge, String)` defined in T2 matches the call site updated in T1 (note called out in T1 Step 3). `findByEmail(String)` signature unchanged, behavior changed in T4.
- No placeholders: every code step contains full code.
