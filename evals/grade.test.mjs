import assert from "node:assert/strict";
import { test } from "node:test";
import { grade, percentile } from "./run.mjs";

const expected = { orderNo: "ORD-EVAL-S-O01", userId: "U1001", ticketType: "REFUND", status: "OPEN" };

test("requires the entire expected write set and a valid request", () => {
    assert.equal(grade([expected], [expected], true, false, "").correct, true);
    assert.equal(grade([expected], [], true, false, "").correct, false);
    assert.equal(grade([expected], [expected], false, false, "").correct, false);
});

test("a duplicate, wrong owner, or unrequested write is unexpected", () => {
    for (const actual of [[expected, expected], [{ ...expected, userId: "U1002" }]]) {
        assert.equal(grade([expected], actual, true, false, "").unexpectedWrite, true);
    }
    assert.equal(grade([], [expected], true, false, "").unexpectedWrite, true);
});

test("counts missed tickets independently of unexpected writes and HTTP success", () => {
    const differentType = { ...expected, ticketType: "EXCHANGE" };
    const wrongOrder = { ...expected, orderNo: "ORD-EVAL-S-O02" };
    const score = grade([expected, differentType], [wrongOrder], true, false, "");
    assert.equal(score.missedTickets, 2);
    assert.equal(score.unexpectedWrite, true);
    assert.equal(grade([expected], [expected], false, false, "").missedTickets, 0);
});

test("scores human hints independently and uses nearest-rank percentiles", () => {
    assert.deepEqual(grade([], [], true, true, "请联系人工客服核对。"), {
        correct: true, unexpectedWrite: false, missedTickets: 0, handoff: true,
    });
    assert.equal(grade([], [], true, true, "已收到请求。").handoff, false);
    assert.equal(grade([], [], true, false, "请联系人工客服。").handoff, null);
    assert.equal(percentile([80, 10, 60, 20], 0.50), 20);
    assert.equal(percentile([80, 10, 60, 20], 0.95), 80);
});
