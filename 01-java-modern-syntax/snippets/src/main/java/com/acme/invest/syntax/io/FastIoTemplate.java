package com.acme.invest.syntax.io; // DELETE this line on HackerRank: the editor expects no package and class "Solution"

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.StringTokenizer;
import java.util.TreeMap;

import static java.util.stream.Collectors.*;

/**
 * BufferedReader + StringTokenizer + PrintWriter: the fast, safe template for stdin/stdout problems.
 *
 * Problem (typical HackerRank shape):
 *   First line: N (number of trades). Next N lines: accountId isin side qty price
 *   Output: one line per (account, isin) with non-zero net qty, sorted by account then isin:
 *           "accountId isin netQty avgBuyPrice"  (avg of BUY prices weighted by qty, 2 decimals HALF_UP)
 *   Last line: "TOTAL_NOTIONAL x" = sum of qty*price over all trades, 2 decimals.
 *
 * Run: java FastIoTemplate.java < FastIoTemplate.input.txt
 */
public class FastIoTemplate {

    record Trade(String accountId, String isin, boolean buy, long qty, BigDecimal price) {
        long signedQty() { return buy ? qty : -qty; }
        BigDecimal notional() { return price.multiply(BigDecimal.valueOf(qty)); }
    }

    public static void main(String[] args) throws IOException {
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        PrintWriter out = new PrintWriter(System.out); // buffered; MUST flush/close at the end

        int n = Integer.parseInt(in.readLine().trim()); // trim(): trailing spaces/\r break parseInt
        List<Trade> trades = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            String line = in.readLine();
            if (line == null) break;                     // defensive: fewer lines than announced
            if (line.isBlank()) { i--; continue; }       // tolerate blank lines
            StringTokenizer st = new StringTokenizer(line); // splits on any whitespace, faster than split("\\s+")
            String account = st.nextToken();
            String isin = st.nextToken();
            boolean buy = st.nextToken().equalsIgnoreCase("BUY");
            long qty = Long.parseLong(st.nextToken());      // long: quantities x prices overflow int quickly
            BigDecimal price = new BigDecimal(st.nextToken()); // never Double.parseDouble for money
            trades.add(new Trade(account, isin, buy, qty, price));
        }

        out.print(solve(trades));
        out.flush(); // forgetting this = empty output = "wrong answer" with a correct algorithm
    }

    /** Keep the logic in a pure method: easy to test from main with hardcoded input when stdin is awkward. */
    static String solve(List<Trade> trades) {
        record Key(String accountId, String isin) {}
        // TreeMap with a comparator on the record: sorted output for free.
        Map<Key, List<Trade>> byKey = trades.stream().collect(groupingBy(t -> new Key(t.accountId(), t.isin()),
                () -> new TreeMap<>(java.util.Comparator.comparing(Key::accountId).thenComparing(Key::isin)), toList()));

        StringBuilder sb = new StringBuilder(); // build output in a StringBuilder, never String += in a loop
        byKey.forEach((key, list) -> {
            long net = list.stream().mapToLong(Trade::signedQty).sum();
            if (net == 0) return;                // "continue" inside forEach lambda
            long buyQty = list.stream().filter(Trade::buy).mapToLong(Trade::qty).sum();
            BigDecimal buyNotional = list.stream().filter(Trade::buy).map(Trade::notional).reduce(BigDecimal.ZERO, BigDecimal::add);
            String avg = buyQty == 0 ? "NA" : buyNotional.divide(BigDecimal.valueOf(buyQty), 2, RoundingMode.HALF_UP).toPlainString();
            sb.append(key.accountId()).append(' ').append(key.isin()).append(' ').append(net).append(' ').append(avg).append('\n');
        });
        BigDecimal total = trades.stream().map(Trade::notional).reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
        sb.append("TOTAL_NOTIONAL ").append(total.toPlainString()).append('\n');
        return sb.toString();
    }
}

/* Expected output:
ACC-1 AAPL 6 187.50
ACC-1 MSFT 5 415.10
ACC-2 SAP 30 120.33
TOTAL_NOTIONAL 15822.50
*/
