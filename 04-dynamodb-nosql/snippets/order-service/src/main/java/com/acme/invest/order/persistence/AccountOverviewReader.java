package com.acme.invest.order.persistence;

import com.acme.invest.order.domain.Money;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * AP: "account overview" = profile + cash balances + positions in ONE Query.
 *
 * This is the core single-table idea: items that are read together share a partition key
 * (ACCT#a), so one request returns a pre-joined, heterogeneous item collection. The relational
 * equivalent is a 3-table join; here the "join" was done at write time by choosing the key.
 *
 * The Enhanced Client maps one class per table schema, so a mixed collection is read with the
 * low-level client and dispatched on entityType into a sealed hierarchy.
 */
public class AccountOverviewReader {

    private final DynamoDbClient dynamo;

    public AccountOverviewReader(DynamoDbClient dynamo) {
        this.dynamo = dynamo;
    }

    public sealed interface AccountEntry permits Profile, CashBalance, Holding {
    }

    public record Profile(String accountId, String country, Currency baseCurrency) implements AccountEntry {
    }

    public record CashBalance(Money available, Money reserved) implements AccountEntry {
    }

    public record Holding(String isin, BigDecimal quantity, BigDecimal availableQuantity) implements AccountEntry {
    }

    public record AccountOverview(Profile profile, List<CashBalance> cash, List<Holding> holdings) {
    }

    public Optional<AccountOverview> load(String accountId) {
        var request = QueryRequest.builder()
                .tableName(Keys.TABLE)
                .keyConditionExpression("PK = :pk")
                .expressionAttributeValues(Map.of(":pk", AttributeValue.fromS(Keys.accountPk(accountId))))
                .consistentRead(true) // balances shown right after a trade must not be stale; costs 2x an eventual read
                .build();

        List<AccountEntry> entries = dynamo.queryPaginator(request).items().stream()
                .map(AccountOverviewReader::toEntry)
                .flatMap(Optional::stream)
                .toList();

        // Pattern matching on the sealed hierarchy: the compiler knows these are all the cases.
        Profile profile = null;
        var cash = new java.util.ArrayList<CashBalance>();
        var holdings = new java.util.ArrayList<Holding>();
        for (AccountEntry entry : entries) {
            switch (entry) {
                case Profile p -> profile = p;
                case CashBalance c -> cash.add(c);
                case Holding h -> holdings.add(h);
            }
        }
        return profile == null
                ? Optional.empty()
                : Optional.of(new AccountOverview(profile, List.copyOf(cash), List.copyOf(holdings)));
    }

    private static Optional<AccountEntry> toEntry(Map<String, AttributeValue> item) {
        return switch (item.get("entityType").s()) {
            case "ACCOUNT" -> Optional.of(new Profile(
                    item.get("accountId").s(),
                    item.get("country").s(),
                    Currency.getInstance(item.get("baseCurrency").s())));
            case "CASH" -> {
                Currency ccy = Currency.getInstance(item.get("currency").s());
                yield Optional.of(new CashBalance(
                        new Money(new BigDecimal(item.get("available").n()), ccy),
                        new Money(new BigDecimal(item.get("reserved").n()), ccy)));
            }
            case "POSITION" -> Optional.of(new Holding(
                    item.get("isin").s(),
                    new BigDecimal(item.get("quantity").n()),
                    new BigDecimal(item.get("availableQuantity").n())));
            default -> Optional.empty(); // forward compatible: ignore entity types this reader does not know
        };
    }
}
