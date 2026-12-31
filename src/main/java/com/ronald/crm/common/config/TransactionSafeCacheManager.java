package com.ronald.crm.common.config;

import java.util.Collection;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Keeps caches correct when they are changed inside a transaction. Every change is applied immediately, so
 * the transaction sees its own changes, and the affected entries are evicted again once it completes:
 * <ul>
 *   <li>after a commit, because until then other requests still read the old rows and can cache them again;
 *   <li>after a rollback, because what the transaction cached was never saved.
 * </ul>
 * Spring's {@code TransactionAwareCacheManagerProxy} instead delays every change until the commit, so a
 * transaction would keep reading entries it has already made out of date.
 */
@RequiredArgsConstructor
class TransactionSafeCacheManager implements CacheManager {

    private final CacheManager delegate;

    @Override
    public Cache getCache(String name) {
        Cache cache = delegate.getCache(name);
        return cache != null ? new TransactionSafeCache(cache) : null;
    }

    @Override
    public Collection<String> getCacheNames() {
        return delegate.getCacheNames();
    }

    private static void onCompletion(Runnable eviction) {
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    eviction.run();
                }
            });
        }
    }

    @RequiredArgsConstructor
    private static final class TransactionSafeCache implements Cache {

        private final Cache delegate;

        @Override
        public String getName() {
            return delegate.getName();
        }

        @Override
        public Object getNativeCache() {
            return delegate.getNativeCache();
        }

        @Override
        public ValueWrapper get(Object key) {
            return delegate.get(key);
        }

        @Override
        public <T> T get(Object key, Class<T> type) {
            return delegate.get(key, type);
        }

        @Override
        public <T> T get(Object key, Callable<T> valueLoader) {
            return delegate.get(key, () -> {
                evictOnCompletion(key);
                return valueLoader.call();
            });
        }

        @Override
        public CompletableFuture<?> retrieve(Object key) {
            return delegate.retrieve(key);
        }

        @Override
        public <T> CompletableFuture<T> retrieve(Object key, Supplier<CompletableFuture<T>> valueLoader) {
            return delegate.retrieve(key, valueLoader);
        }

        @Override
        public void put(Object key, Object value) {
            delegate.put(key, value);
            evictOnCompletion(key);
        }

        @Override
        public ValueWrapper putIfAbsent(Object key, Object value) {
            ValueWrapper existing = delegate.putIfAbsent(key, value);
            evictOnCompletion(key);
            return existing;
        }

        @Override
        public void evict(Object key) {
            delegate.evict(key);
            evictOnCompletion(key);
        }

        @Override
        public boolean evictIfPresent(Object key) {
            boolean present = delegate.evictIfPresent(key);
            evictOnCompletion(key);
            return present;
        }

        @Override
        public void clear() {
            delegate.clear();
            onCompletion(delegate::clear);
        }

        @Override
        public boolean invalidate() {
            boolean hadEntries = delegate.invalidate();
            onCompletion(delegate::clear);
            return hadEntries;
        }

        private void evictOnCompletion(Object key) {
            onCompletion(() -> delegate.evict(key));
        }
    }
}
