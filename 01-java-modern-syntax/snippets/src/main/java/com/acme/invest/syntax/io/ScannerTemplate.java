package com.acme.invest.syntax.io; // DELETE on HackerRank

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Scanner;

/**
 * Scanner: convenient, slower (regex-based), fine for inputs up to ~1e5 tokens.
 * Shows the nextInt()/nextLine() trap and reading "until EOF".
 *
 * Input format:
 *   line 1: N
 *   line 2: N space-separated integer quantities
 *   line 3: a free-text account label (may contain spaces)
 *   then: "isin price" pairs until end of input
 * Run: java ScannerTemplate.java < ScannerTemplate.input.txt
 */
public class ScannerTemplate {

    public static void main(String[] args) {
        try (Scanner sc = new Scanner(System.in)) {
            int n = sc.nextInt();
            long[] qty = new long[n];
            for (int i = 0; i < n; i++) qty[i] = sc.nextLong();

            // TRAP: nextInt()/nextLong() leave the end-of-line in the buffer.
            // A nextLine() right now would return "" (the rest of line 2). Consume it first:
            sc.nextLine();
            String label = sc.nextLine().strip();

            List<String> quotes = new ArrayList<>();
            while (sc.hasNext()) {                     // read until EOF (no count given)
                String isin = sc.next();
                BigDecimal price = sc.nextBigDecimal(); // Scanner can parse BigDecimal directly
                quotes.add(isin + "@" + price);
            }

            System.out.println("label=[" + label + "]");
            System.out.println("qty=" + Arrays.toString(qty) + " total=" + Arrays.stream(qty).sum());
            System.out.println("quotes=" + quotes);
            // Scanner.nextBigDecimal / nextDouble are LOCALE sensitive ("1,5" vs "1.5"). If the grader's locale
            // could differ, use new Scanner(System.in).useLocale(java.util.Locale.ROOT) or parse tokens yourself.
        }
    }
}

/* Expected output:
label=[Acme Invest demo account]
qty=[10, 20, 30] total=60
quotes=[US0378331005@187.50, DE0007164600@120.25]
*/
