package com.acme.invest.order.api.dto;

import com.acme.invest.order.api.error.ApiExceptions.InvalidPatchException;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;

/**
 * A parsed JSON Merge Patch (RFC 7396, media type application/merge-patch+json) for an order amendment.
 * <p>
 * Why parse a JsonNode instead of binding to a record: merge patch has THREE states per field
 * (absent = keep, null = remove, value = replace). A Java record collapses "absent" and "null" into null.
 * We need the distinction to reject {"limitPrice": null} (you cannot remove the price of a LIMIT order)
 * while accepting a patch that simply does not mention limitPrice.
 *
 * @param quantity   new quantity, or null if not present in the patch
 * @param limitPrice new limit price, or null if not present in the patch
 */
public record OrderMergePatch(String quantity, MoneyDto limitPrice) {

    private static final Set<String> PATCHABLE = Set.of("quantity", "limitPrice");
    private static final Pattern DECIMAL = Pattern.compile("^\\d{1,9}(\\.\\d{1,6})?$");
    private static final Pattern AMOUNT = Pattern.compile("^\\d{1,15}(\\.\\d{1,8})?$");
    private static final Pattern CCY = Pattern.compile("^[A-Z]{3}$");

    public static OrderMergePatch parse(JsonNode patch) {
        if (patch == null || !patch.isObject()) {
            throw new InvalidPatchException("Merge patch must be a JSON object", List.of(), false);
        }
        var errors = new ArrayList<String>();

        // Fields that exist on the resource but are immutable (isin, side...) or unknown -> reject explicitly.
        StreamSupport.stream(((Iterable<String>) patch::fieldNames).spliterator(), false)
                .filter(name -> !PATCHABLE.contains(name))
                .forEach(name -> errors.add(name + ": not patchable"));

        String quantity = null;
        if (patch.has("quantity")) {
            var q = patch.get("quantity");
            if (q.isNull()) {
                errors.add("quantity: cannot be removed");
            } else if (!q.isTextual() || !DECIMAL.matcher(q.asText()).matches()) {
                errors.add("quantity: must be a positive decimal string");
            } else {
                quantity = q.asText();
            }
        }

        MoneyDto limitPrice = null;
        if (patch.has("limitPrice")) {
            var lp = patch.get("limitPrice");
            if (lp.isNull()) {
                errors.add("limitPrice: cannot be removed from a LIMIT order");
            } else if (!lp.path("amount").isTextual() || !AMOUNT.matcher(lp.path("amount").asText()).matches()
                    || !lp.path("currency").isTextual() || !CCY.matcher(lp.path("currency").asText()).matches()) {
                // Merge patch would merge nested objects field by field; for Money we require the whole value,
                // because half a money (amount without currency) is meaningless.
                errors.add("limitPrice: must be a full money object {\"amount\":\"...\",\"currency\":\"XXX\"}");
            } else {
                limitPrice = new MoneyDto(lp.get("amount").asText(), lp.get("currency").asText());
            }
        }

        if (!errors.isEmpty()) {
            throw new InvalidPatchException("Invalid order amendment", errors, true);
        }
        if (quantity == null && limitPrice == null) {
            throw new InvalidPatchException("Patch does not change anything", List.of(), true);
        }
        return new OrderMergePatch(quantity, limitPrice);
    }
}
