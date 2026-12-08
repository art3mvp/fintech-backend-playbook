import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 05 - Reconcile the internal ledger against the bank statement.
 * Pattern: hash map indexing + set differences. Note: BigDecimal compareTo, never equals, for amounts.
 */
public class Solution {

    record Entry(String txId, BigDecimal amount) {}

    record Mismatch(String txId, BigDecimal ledger, BigDecimal bank) {
        @Override
        public String toString() {
            return txId + " ledger=" + ledger.toPlainString() + " bank=" + bank.toPlainString();
        }
    }

    record Report(List<String> onlyInLedger, List<String> onlyInBank, List<Mismatch> mismatches) {
        @Override
        public String toString() {
            return "onlyInLedger=" + onlyInLedger + " onlyInBank=" + onlyInBank + " mismatches=" + mismatches;
        }
    }

    static Report reconcile(List<Entry> ledgerEntries, List<Entry> bankEntries) {
        Map<String, BigDecimal> ledger = index(ledgerEntries);
        Map<String, BigDecimal> bank = index(bankEntries);

        List<String> onlyInLedger = ledger.keySet().stream().filter(id -> !bank.containsKey(id)).sorted().toList();
        List<String> onlyInBank = bank.keySet().stream().filter(id -> !ledger.containsKey(id)).sorted().toList();
        List<Mismatch> mismatches = ledger.keySet().stream()
                .filter(bank::containsKey)
                // compareTo ignores scale: 10.0 and 10.00 are the same amount; equals() would say they differ
                .filter(id -> ledger.get(id).compareTo(bank.get(id)) != 0)
                .sorted()
                .map(id -> new Mismatch(id, ledger.get(id), bank.get(id)))
                .toList();
        return new Report(onlyInLedger, onlyInBank, mismatches);
    }

    /** toMap throws IllegalStateException on a duplicate txId, which is what we want: ids must be unique per source. */
    private static Map<String, BigDecimal> index(List<Entry> entries) {
        return entries.stream().collect(Collectors.toMap(Entry::txId, Entry::amount));
    }

    private static Entry e(String id, String amount) {
        return new Entry(id, new BigDecimal(amount));
    }

    public static void main(String[] args) {
        var ledger1 = List.of(e("TX1", "100.00"), e("TX2", "250.50"), e("TX3", "75.00"), e("TX5", "10.0"));
        var bank1 = List.of(e("TX1", "100.00"), e("TX2", "250.05"), e("TX4", "30.00"), e("TX5", "10.00"));
        System.out.println("Example 1: " + reconcile(ledger1, bank1));

        var ledger2 = List.of(e("A", "1.50"), e("B", "2"));
        var bank2 = List.of(e("B", "2.00"), e("A", "1.5"));
        System.out.println("Example 2: " + reconcile(ledger2, bank2));
    }
}
