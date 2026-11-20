package com.energy.common.support;

/** Prevents a load started before an eviction from repopulating the cache after it. */
public final class CacheGeneration {

    private volatile long generation;

    public long snapshot() {
        return generation;
    }

    public synchronized void storeIfCurrent(long snapshot, Runnable store) {
        if (generation == snapshot) {
            store.run();
        }
    }

    public synchronized void evict(Runnable remove) {
        generation++;
        remove.run();
    }
}
