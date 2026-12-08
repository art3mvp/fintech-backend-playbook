import java.math.BigDecimal;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 27 - Thread-safe transfers between accounts without deadlock.
 * Pattern: concurrency - per-account locks acquired in a global order (by account id).
 */
public class Solution {

    static final class Account {
        final String id;
        final ReentrantLock lock = new ReentrantLock();   // ReentrantLock: does not pin virtual threads on JDK 21
        private BigDecimal balance;                        // guarded by lock

        Account(String id, BigDecimal opening) {
            this.id = id;
            this.balance = opening;
        }

        BigDecimal balance() {
            lock.lock();
            try {
                return balance;
            } finally {
                lock.unlock();
            }
        }
    }

    sealed interface TransferResult permits Done, Rejected {}

    record Done() implements TransferResult {}

    record Rejected(String reason) implements TransferResult {}

    static TransferResult transfer(Account from, Account to, BigDecimal amount) {
        if (amount.signum() <= 0) return new Rejected("amount must be positive");
        if (from == to) return new Rejected("same account");   // would also self-deadlock with a non-reentrant lock

        // Global lock order: always lock the smaller id first. Two opposite transfers A->B and B->A
        // then both try A first, so neither can hold B while waiting for A -> no circular wait.
        Account first = from.id.compareTo(to.id) < 0 ? from : to;
        Account second = first == from ? to : from;

        first.lock.lock();
        try {
            second.lock.lock();
            try {
                if (from.balance.compareTo(amount) < 0) return new Rejected("insufficient funds");
                from.balance = from.balance.subtract(amount);
                to.balance = to.balance.add(amount);
                return new Done();
            } finally {
                second.lock.unlock();
            }
        } finally {
            first.lock.unlock();
        }
    }

    static BigDecimal total(List<Account> accounts) {
        return accounts.stream().map(Account::balance).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public static void main(String[] args) {
        // 1) Opposite-direction storm: the classic deadlock scenario if locks were taken as (from, to)
        var a = new Account("A", new BigDecimal("1000000.00"));
        var b = new Account("B", new BigDecimal("1000000.00"));
        var one = new BigDecimal("1.00");
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {   // close() waits for completion
            for (int i = 0; i < 10_000; i++) {
                executor.submit(() -> transfer(a, b, one));
                executor.submit(() -> transfer(b, a, one));
            }
        }
        System.out.println("opposite-direction storm: A=" + a.balance() + " B=" + b.balance() + " (finished, no deadlock)");

        // 2) Random transfers among 4 accounts: individual outcomes vary, invariants must not
        var accounts = List.of(
                new Account("ACC-1", new BigDecimal("1000.00")), new Account("ACC-2", new BigDecimal("1000.00")),
                new Account("ACC-3", new BigDecimal("1000.00")), new Account("ACC-4", new BigDecimal("1000.00")));
        BigDecimal before = total(accounts);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 20_000; i++) {
                var rnd = new SplittableRandom(i);   // seeded per task: same requests every run
                var from = accounts.get(rnd.nextInt(4));
                var to = accounts.get(rnd.nextInt(4));
                var amount = BigDecimal.valueOf(rnd.nextInt(1, 300_00), 2);
                executor.submit(() -> transfer(from, to, amount));
            }
        }
        BigDecimal after = total(accounts);
        boolean anyNegative = accounts.stream().anyMatch(acc -> acc.balance().signum() < 0);
        System.out.println("random storm: total before=" + before + " after=" + after
                + " conserved=" + (before.compareTo(after) == 0) + " anyNegative=" + anyNegative);

        // 3) Validation paths
        System.out.println("A->A: " + transfer(a, a, one));
        System.out.println("A->B -5.00: " + transfer(a, b, new BigDecimal("-5.00")));
        System.out.println("ACC-1->ACC-2 1e9: " + transfer(accounts.get(0), accounts.get(1), new BigDecimal("1000000000")));
    }
}
