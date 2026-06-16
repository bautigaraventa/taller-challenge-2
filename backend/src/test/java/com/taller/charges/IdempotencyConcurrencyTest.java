package com.taller.charges;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.*;

import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class IdempotencyConcurrencyTest {
    @LocalServerPort private int port;
    @Autowired private TestRestTemplate rest;

    private String url(String path) { return "http://localhost:" + port + path; }

    private static final Pattern ID_PATTERN = Pattern.compile("\"id\":\"(ch_[a-f0-9]+)\"");

    @Test
    void concurrentRequestsWithSameKeyCreateExactlyOneCharge() throws Exception {
        int concurrency = 8;
        String key = "race_key_42";
        String json = "{"
                + "\"idempotencyKey\":\"" + key + "\","
                + "\"amount\":99.99,"
                + "\"currency\":\"USD\","
                + "\"customerEmail\":\"race@example.com\","
                + "\"cardToken\":\"tok_visa\","
                + "\"description\":\"Order race\""
                + "}";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);

        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        CountDownLatch ready = new CountDownLatch(concurrency);
        CountDownLatch go = new CountDownLatch(1);

        List<Future<String>> futures = new java.util.ArrayList<>();
        for (int i = 0; i < concurrency; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                ResponseEntity<String> resp = rest.exchange(
                        url("/charges"), HttpMethod.POST, new HttpEntity<>(json, headers), String.class);
                return resp.getBody();
            }));
        }

        // Release all threads at once to maximize the race window.
        ready.await(5, TimeUnit.SECONDS);
        go.countDown();

        Set<String> returnedIds = new java.util.HashSet<>();
        for (Future<String> f : futures) {
            String body = f.get(30, TimeUnit.SECONDS);
            Matcher m = ID_PATTERN.matcher(body);
            assertTrue(m.find(), "response body should contain a charge id: " + body);
            returnedIds.add(m.group(1));
        }
        pool.shutdownNow();

        // All concurrent callers for one idempotency key must receive the same charge.
        assertEquals(1, returnedIds.size(),
                "expected a single charge id across all responses, got: " + returnedIds);

        // And that charge must have been persisted exactly once (no duplicate of it
        // in the store). Other tests may share this store, so count only this id.
        String chargeId = returnedIds.iterator().next();
        ResponseEntity<String> all = rest.getForEntity(url("/charges"), String.class);
        long occurrences = ID_PATTERN.matcher(all.getBody()).results()
                .map(m -> m.group(1))
                .filter(chargeId::equals)
                .count();
        assertEquals(1, occurrences,
                "expected the charge to be persisted exactly once, got " + occurrences + ": " + all.getBody());
    }
}
