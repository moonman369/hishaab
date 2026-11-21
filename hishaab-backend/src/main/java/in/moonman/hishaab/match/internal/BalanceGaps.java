package in.moonman.hishaab.match.internal;

import in.moonman.hishaab.shared.Direction;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** SPEC-035 R-035-2, pure: where a savings account's printed balances do not add up. */
final class BalanceGaps {

    /**
     * One transaction of the account, in order. {@code balanceAfterPaise} null = the message printed no balance.
     * {@code anchorRawMessageId} is the transaction's stable identity across rebuilds (R-034-1).
     */
    record Row(UUID transactionId, String anchorRawMessageId, long amountPaise, Direction direction, Instant txnTime,
               Long balanceAfterPaise) {
    }

    /** Between two consecutive balance-bearing rows {@code from} → {@code to}: what {@code to} should have printed. */
    record Gap(Row from, Row to, long expectedPaise, long actualPaise) {
    }

    private BalanceGaps() {
    }

    /** {@code rows} in time order. Every consecutive pair of balance-bearing rows is checked. */
    static List<Gap> find(List<Row> rows) {
        List<Gap> gaps = new ArrayList<>();
        Row last = null;
        long expected = 0;
        for (Row r : rows) {
            if (last != null) {
                expected += r.direction() == Direction.CR ? r.amountPaise() : -r.amountPaise();
            }
            if (r.balanceAfterPaise() == null) {
                continue;
            }
            if (last != null && expected != r.balanceAfterPaise()) {
                gaps.add(new Gap(last, r, expected, r.balanceAfterPaise()));
            }
            last = r;
            expected = r.balanceAfterPaise(); // start again from what the bank printed
        }
        return gaps;
    }
}
