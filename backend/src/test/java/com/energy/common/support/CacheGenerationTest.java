package com.energy.common.support;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CacheGenerationTest {

    @Test
    void onlyCurrentGenerationCanRepopulateEvictedCache() {
        CacheGeneration generation = new CacheGeneration();
        Map<String, String> cache = new HashMap<>(Map.of("soc", "old"));
        long beforeEviction = generation.snapshot();

        generation.evict(cache::clear);
        generation.storeIfCurrent(beforeEviction, () -> cache.put("soc", "stale"));
        assertTrue(cache.isEmpty());

        generation.storeIfCurrent(generation.snapshot(), () -> cache.put("soc", "fresh"));
        assertEquals("fresh", cache.get("soc"));
    }

    @Test
    void evictionAndAnAcceptedStoreCannotInterleave() throws Exception {
        CacheGeneration generation = new CacheGeneration();
        Map<String, String> cache = new ConcurrentHashMap<>();
        long snapshot = generation.snapshot();
        var storeEntered = new CountDownLatch(1);
        var releaseStore = new CountDownLatch(1);
        var evictionStarted = new CountDownLatch(1);
        var evictionFinished = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(2);
        try {
            var store = workers.submit(() -> generation.storeIfCurrent(snapshot, () -> {
                storeEntered.countDown();
                try {
                    assertTrue(releaseStore.await(5, TimeUnit.SECONDS), "等待测试释放回填");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
                cache.put("soc", "old");
            }));
            assertTrue(storeEntered.await(5, TimeUnit.SECONDS), "回填须先通过代际检查");
            var eviction = workers.submit(() -> {
                evictionStarted.countDown();
                generation.evict(cache::clear);
                evictionFinished.countDown();
            });
            assertTrue(evictionStarted.await(5, TimeUnit.SECONDS), "失效线程未启动");
            assertFalse(evictionFinished.await(300, TimeUnit.MILLISECONDS), "失效不能在回填结束前执行");
            releaseStore.countDown();
            store.get(5, TimeUnit.SECONDS);
            eviction.get(5, TimeUnit.SECONDS);
            assertTrue(cache.isEmpty(), "失效应清除刚完成的回填");
        } finally {
            releaseStore.countDown();
            workers.shutdownNow();
        }
    }
}
