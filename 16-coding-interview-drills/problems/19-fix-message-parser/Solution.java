import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 19 - Parse and validate a FIX-like NewOrderSingle (35=D). '|' stands for the SOH delimiter.
 * Pattern: string parsing into a map, then validation collecting ALL errors; sealed result type.
 */
public class Solution {

    enum Side { BUY, SELL }

    enum OrdType { MARKET, LIMIT }

    record NewOrderSingle(String clOrdId, String symbol, Side side, long qty, OrdType type, BigDecimal limitPrice) {
        @Override
        public String toString() {
            return "clOrdId=" + clOrdId + " symbol=" + symbol + " side=" + side + " qty=" + qty + " type=" + type
                    + " limitPrice=" + (limitPrice == null ? "-" : limitPrice.toPlainString());
        }
    }

    sealed interface ParseResult permits Valid, Invalid {}

    record Valid(NewOrderSingle order) implements ParseResult {}

    record Invalid(List<String> errors) implements ParseResult {}

    static final int MSG_TYPE = 35, CL_ORD_ID = 11, SYMBOL = 55, SIDE = 54, ORDER_QTY = 38, ORD_TYPE = 40, PRICE = 44;

    static ParseResult parse(String raw) {
        // Phase 1: structure. Any structural error stops here: the semantic checks would only add noise.
        var errors = new ArrayList<String>();
        var fields = new LinkedHashMap<Integer, String>();
        for (String token : raw.split("\\|", -1)) {      // -1 keeps trailing empty tokens, so "...|" is reported
            int eq = token.indexOf('=');
            Integer tag = eq > 0 ? parseTag(token.substring(0, eq)) : null;
            if (tag == null) {
                errors.add("malformed field '" + token + "'");
                continue;
            }
            if (fields.putIfAbsent(tag, token.substring(eq + 1)) != null) {
                errors.add("duplicate tag " + tag);
            }
        }
        if (!errors.isEmpty()) return new Invalid(List.copyOf(errors));

        String msgType = fields.get(MSG_TYPE);
        if (!"D".equals(msgType)) return new Invalid(List.of("unsupported MsgType '" + msgType + "' (expected D)"));

        // Phase 2: semantics. Collect every error so the client can fix them in one round trip.
        String clOrdId = required(fields, CL_ORD_ID, errors);
        String symbol = required(fields, SYMBOL, errors);

        String rawSide = required(fields, SIDE, errors);
        Side side = rawSide == null ? null : switch (rawSide) {
            case "1" -> Side.BUY;
            case "2" -> Side.SELL;
            default -> {
                errors.add("tag 54 invalid side '" + rawSide + "'");
                yield null;
            }
        };

        String rawQty = required(fields, ORDER_QTY, errors);
        long qty = rawQty == null ? 0 : parsePositiveLong(rawQty);
        if (rawQty != null && qty <= 0) errors.add("tag 38 must be a positive integer");

        String rawType = required(fields, ORD_TYPE, errors);
        OrdType type = rawType == null ? null : switch (rawType) {
            case "1" -> OrdType.MARKET;
            case "2" -> OrdType.LIMIT;
            default -> {
                errors.add("tag 40 invalid order type '" + rawType + "'");
                yield null;
            }
        };

        String rawPrice = fields.get(PRICE);
        BigDecimal price = null;
        if (type == OrdType.LIMIT) {
            if (rawPrice == null) {
                errors.add("tag 44 required for LIMIT");
            } else {
                price = parsePositiveDecimal(rawPrice);
                if (price == null) errors.add("tag 44 must be a positive decimal");
            }
        } else if (type == OrdType.MARKET && rawPrice != null) {
            errors.add("tag 44 not allowed for MARKET");
        }

        return errors.isEmpty()
                ? new Valid(new NewOrderSingle(clOrdId, symbol, side, qty, type, price))
                : new Invalid(List.copyOf(errors));
    }

    private static String required(Map<Integer, String> fields, int tag, List<String> errors) {
        String v = fields.get(tag);
        if (v == null || v.isEmpty()) {
            errors.add("missing tag " + tag);
            return null;
        }
        return v;
    }

    private static Integer parseTag(String s) {
        try {
            int tag = Integer.parseInt(s);
            return tag > 0 ? tag : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static long parsePositiveLong(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static BigDecimal parsePositiveDecimal(String s) {
        try {
            var d = new BigDecimal(s);
            return d.signum() > 0 ? d : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static String render(ParseResult r) {
        return switch (r) {
            case Valid v -> "VALID " + v.order();
            case Invalid i -> "INVALID " + i.errors();
        };
    }

    public static void main(String[] args) {
        var messages = List.of(
                "8=FIX.4.4|35=D|11=ORD-1001|55=AAPL|54=1|38=100|40=2|44=189.50",
                "8=FIX.4.4|35=D|11=ORD-1002|55=MSFT|54=2|38=50|40=1",
                "8=FIX.4.4|35=D|11=ORD-1003|55=TSLA|54=3|38=-5|40=2",
                "8=FIX.4.4|35=D|11=ORD-1004|11=ORD-1005|55=VOD|54=1|38=10|40=1|garbage",
                "8=FIX.4.4|35=F|11=ORD-1006",
                "8=FIX.4.4|35=D|11=ORD-1007|54=2|38=5|40=1|44=120.00");
        for (int i = 0; i < messages.size(); i++) {
            System.out.println("Example " + (i + 1) + ": " + render(parse(messages.get(i))));
        }
    }
}
