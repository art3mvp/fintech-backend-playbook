package com.acme.invest.syntax.concurrency;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Thread-safe cash reservation in portfolio-service: before order-service routes a BUY,
 * it reserves (blocks) cash so two concurrent orders cannot spend the same money.
 *
 * The race: CHECK-THEN-ACT. Two threads both read available=300, both see 300 >= 200, both subtract.
 * Result: available = -100 -> the customer bought 400 with 300. Classic overdraft bug.
 *
 * Four fixes, from simplest to most scalable. In a multi-instance service, in-memory locking is NOT enough:
 * the real guard is in the database (conditional UPDATE ... WHERE available >= ?, optimistic version
 * column, or a DynamoDB condition expression). The in-memory versions are what you write in a coding round.
 */
public class BalanceReservationDemo {

    interface CashAccount {
        boolean reserve(BigDecimal amount);
        BigDecimal available();
    }

    // ------------------------------------------------------------------ BROKEN: check-then-act
    static final class UnsafeAccount implements CashAccount {
        private BigDecimal available;          // not even volatile: no visibility guarantee either
        private final Runnable afterCheck;     // test hook to force the bad interleaving deterministically

        UnsafeAccount(String initial, Runnable afterCheck) {
            this.available = new BigDecimal(initial);
            this.afterCheck = afterCheck;
        }

        public boolean reserve(BigDecimal amount) {
            if (available.compareTo(amount) >= 0) {   // CHECK
                afterCheck.run();                     // <- another thread runs its CHECK here
                available = available.subtract(amount); // ACT (read-modify-write, also not atomic)
                return true;
            }
            return false;
        }

        public BigDecimal available() { return available; }
    }

    // ------------------------------------------------------------------ FIX 1: synchronized
    static final class SynchronizedAccount implements CashAccount {
        private BigDecimal available;

        SynchronizedAccount(String initial) { this.available = new BigDecimal(initial); }

        // Intrinsic lock on "this": check and act become one atomic step; also gives visibility (happens-before).
        public synchronized boolean reserve(BigDecimal amount) {
            if (available.compareTo(amount) < 0) return false;
            available = available.subtract(amount);
            return true;
        }

        public synchronized BigDecimal available() { return available; } // reads need the lock too (visibility)
    }

    // ------------------------------------------------------------------ FIX 2: ReentrantLock
    static final class LockedAccount implements CashAccount {
        private final ReentrantLock lock = new ReentrantLock(); // new ReentrantLock(true) = fair, slower
        private BigDecimal available;

        LockedAccount(String initial) { this.available = new BigDecimal(initial); }

        public boolean reserve(BigDecimal amount) {
            try {
                // What synchronized can't do: give up after a timeout instead of waiting forever,
                // be interrupted while waiting, be fair, use multiple Conditions.
                if (!lock.tryLock(1, TimeUnit.SECONDS)) return false; // fail fast -> client can retry
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
            try {
                if (available.compareTo(amount) < 0) return false;
                available = available.subtract(amount);
                return true;
            } finally {
                lock.unlock(); // ALWAYS in finally, or one exception leaves the account locked forever
            }
        }

        public BigDecimal available() {
            lock.lock();
            try { return available; } finally { lock.unlock(); }
        }
    }

    // ------------------------------------------------------------------ FIX 3: lock-free CAS
    static final class CasAccount implements CashAccount {
        // BigDecimal is immutable, so AtomicReference + compareAndSet on the reference is safe.
        private final AtomicReference<BigDecimal> available;

        CasAccount(String initial) { this.available = new AtomicReference<>(new BigDecimal(initial)); }

        public boolean reserve(BigDecimal amount) {
            while (true) {
                BigDecimal current = available.get();
                if (current.compareTo(amount) < 0) return false;
                // Succeeds only if nobody changed the value since we read it; otherwise loop and re-check.
                if (available.compareAndSet(current, current.subtract(amount))) return true;
            }
        }

        public BigDecimal available() { return available.get(); }
    }

    // ------------------------------------------------------------------ FIX 4: ConcurrentHashMap.compute (many accounts)
    static final class CashLedger {
        private final Map<String, BigDecimal> availableByAccount = new ConcurrentHashMap<>();

        void deposit(String accountId, BigDecimal amount) {
            availableByAccount.merge(accountId, amount, BigDecimal::add); // atomic per key
        }

        boolean reserve(String accountId, BigDecimal amount) {
            // compute() runs atomically for THIS key (other keys proceed in parallel: finer-grained than one lock).
            // Keep the function short and side-effect free: it runs while the bin is locked.
            boolean[] ok = {false};
            availableByAccount.compute(accountId, (id, current) -> {
                if (current == null || current.compareTo(amount) < 0) return current; // unchanged
                ok[0] = true;
                return current.subtract(amount);
            });
            return ok[0];
            // WRONG version: if (map.get(id).compareTo(amt) >= 0) map.put(id, map.get(id).subtract(amt));
            // Each call is thread-safe, the COMBINATION is not. Same race as UnsafeAccount.
        }

        BigDecimal available(String accountId) { return availableByAccount.getOrDefault(accountId, BigDecimal.ZERO); }
    }

    // ------------------------------------------------------------------ harness
    /** Force the race: both threads pass the CHECK before either ACTs. */
    static void demonstrateRace() throws Exception {
        CyclicBarrier bothChecked = new CyclicBarrier(2);
        UnsafeAccount acc = new UnsafeAccount("300.00", () -> {
            try { bothChecked.await(1, TimeUnit.SECONDS); } catch (Exception e) { throw new IllegalStateException(e); }
        });
        AtomicInteger accepted = new AtomicInteger();
        Thread t1 = Thread.ofVirtual().start(() -> { if (acc.reserve(new BigDecimal("200.00"))) accepted.incrementAndGet(); });
        Thread t2 = Thread.ofVirtual().start(() -> { if (acc.reserve(new BigDecimal("200.00"))) accepted.incrementAndGet(); });
        t1.join();
        t2.join();
        System.out.println("UNSAFE: accepted " + accepted.get() + " reservations of 200 from 300 -> available " + acc.available());
    }

    /** 1,000 concurrent reservations of 10.00 against 5,000.00: exactly 500 must succeed, balance must end at 0. */
    static void stress(String name, CashAccount acc) throws Exception {
        AtomicInteger accepted = new AtomicInteger();
        try (ExecutorService vts = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 1_000; i++) {
                vts.submit(() -> { if (acc.reserve(new BigDecimal("10.00"))) accepted.incrementAndGet(); });
            }
        }
        System.out.printf("%-12s accepted=%d available=%s%n", name, accepted.get(), acc.available());
    }

    public static void main(String[] args) throws Exception {
        demonstrateRace();
        stress("synchronized", new SynchronizedAccount("5000.00"));
        stress("lock", new LockedAccount("5000.00"));
        stress("cas", new CasAccount("5000.00"));

        CashLedger ledger = new CashLedger();
        ledger.deposit("ACC-1", new BigDecimal("5000.00"));
        ledger.deposit("ACC-2", new BigDecimal("100.00"));
        AtomicInteger accepted = new AtomicInteger();
        try (ExecutorService vts = Executors.newVirtualThreadPerTaskExecutor()) {
            for (String acc : List.of("ACC-1", "ACC-2")) {
                for (int i = 0; i < 1_000; i++) {
                    vts.submit(() -> { if (ledger.reserve(acc, new BigDecimal("10.00"))) accepted.incrementAndGet(); });
                }
            }
        }
        System.out.println("ledger       accepted=" + accepted.get() + " ACC-1=" + ledger.available("ACC-1")
                + " ACC-2=" + ledger.available("ACC-2"));
    }
}

/* Expected output:
UNSAFE: accepted 2 reservations of 200 from 300 -> available -100.00
synchronized accepted=500 available=0.00
lock         accepted=500 available=0.00
cas          accepted=500 available=0.00
ledger       accepted=510 ACC-1=0.00 ACC-2=0.00
*/
