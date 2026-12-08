import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.List;

/**
 * Derives multi-window burn-rate alert thresholds from first principles, so you can explain
 * "why 14.4?" at a whiteboard instead of reciting it.
 *
 *   budget            = 1 - SLO                       (0.1% for 99.9%)
 *   burn rate         = observed error ratio / budget  (1.0 = budget lasts exactly the SLO period)
 *   threshold(burn)   = (fraction of budget we accept to lose) * (SLO period / alert window)
 *   error ratio limit = threshold(burn) * budget
 *   time to exhaustion at that burn = SLO period / burn
 *
 * Run: java tools/BurnRateTable.java [slo] [periodDays]    e.g.  java tools/BurnRateTable.java 0.999 30
 */
public class BurnRateTable {

    record Policy(String severity, Duration longWindow, Duration shortWindow, double budgetFraction) {
    }

    public static void main(String[] args) {
        var slo = new BigDecimal(args.length > 0 ? args[0] : "0.999");
        var period = Duration.ofDays(args.length > 1 ? Long.parseLong(args[1]) : 30);
        var budget = BigDecimal.ONE.subtract(slo);

        // Short window = 1/12 of the long window: confirms the problem is STILL happening, so the
        // alert resets minutes after mitigation instead of hours.
        var policies = List.of(
                new Policy("page", Duration.ofHours(1), Duration.ofMinutes(5), 0.02),
                new Policy("page", Duration.ofHours(6), Duration.ofMinutes(30), 0.05),
                new Policy("ticket", Duration.ofDays(3), Duration.ofHours(6), 0.10));

        System.out.printf("SLO %s over %d days -> error budget %s (%s minutes of total outage)%n%n",
                slo.toPlainString(), period.toDays(), budget.toPlainString(),
                budget.multiply(BigDecimal.valueOf(period.toMinutes())).setScale(1, RoundingMode.HALF_UP));
        System.out.printf("%-7s %-12s %-12s %-14s %-10s %-16s %s%n",
                "sev", "long win", "short win", "budget spent", "burn", "error ratio >", "budget gone in");

        policies.forEach(p -> {
            // Using minutes keeps everything integral; BigDecimal keeps the printout exact.
            var burn = BigDecimal.valueOf(p.budgetFraction())
                    .multiply(BigDecimal.valueOf(period.toMinutes()))
                    .divide(BigDecimal.valueOf(p.longWindow().toMinutes()), new MathContext(4))
                    .stripTrailingZeros();
            var ratio = burn.multiply(budget).round(new MathContext(4)).stripTrailingZeros();
            var exhaustionHours = BigDecimal.valueOf(period.toHours())
                    .divide(burn, 1, RoundingMode.HALF_UP);
            System.out.printf("%-7s %-12s %-12s %-14s %-10s %-16s %s h%n",
                    p.severity(), p.longWindow(), p.shortWindow(),
                    (int) (p.budgetFraction() * 100) + "%",
                    burn.toPlainString(), ratio.toPlainString(), exhaustionHours.toPlainString());
        });
    }
}
