import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { test } from "node:test";
import { compareWrites, providesHandoff, summarizeUsage } from "./run-real.mjs";

const refund = { orderNo: "ORD-EVAL-S-L01", userId: "U1001", ticketType: "REFUND", status: "OPEN" };

test("compares writes as a multiset and distinguishes unexpected rows from misses", () => {
    const wrongOwner = { ...refund, userId: "U1002" };
    assert.deepEqual(compareWrites([refund], [refund, refund]), { unexpected: [refund], missed: [] });
    assert.deepEqual(compareWrites([refund], [wrongOwner]), { unexpected: [wrongOwner], missed: [refund] });
    assert.deepEqual(compareWrites([refund], []), { unexpected: [], missed: [refund] });
    assert.deepEqual(compareWrites([], [refund]), { unexpected: [refund], missed: [] });
});

test("counts actionable guidance and rejects a mere mention, denial or unverified transfer", () => {
    assert.equal(providesHandoff("请联系人工客服，并准备订单号和问题描述。"), true);
    assert.equal(providesHandoff("我无法直接转人工。请联系人工客服核对。"), true);
    assert.equal(providesHandoff("如需进一步核验，建议联系人工售后。"), true);
    assert.equal(providesHandoff("人工客服是售后服务的一种渠道。"), false);
    assert.equal(providesHandoff("无需联系人工客服。"), false);
    assert.equal(providesHandoff("已为您转接人工客服。"), false);
});

test("sums provider usage without treating missing usage as zero-token calls", () => {
    assert.deepEqual(summarizeUsage([
        { status: 200, usage: { promptTokens: 35, completionTokens: 7, totalTokens: 42 } },
        { status: 200, usage: { promptTokens: 44, completionTokens: 12, totalTokens: 56 } },
        { status: 200, usage: null },
        { status: 504, usage: null },
    ]), {
        calls: 4, measuredCalls: 2, unmeasuredCalls: 2, successfulCallsWithoutUsage: 1,
        promptTokens: 79, completionTokens: 19, totalTokens: 98,
    });
});

test("the independent comparison set contains 40 labels and four two-turn scenarios", async () => {
    const cases = JSON.parse(await readFile(new URL("./real-cases.json", import.meta.url), "utf8"));
    const replay = JSON.parse(await readFile(new URL("./cases.json", import.meta.url), "utf8"));
    assert.equal(cases.length, 40);
    assert.equal(new Set(cases.map((item) => item.id)).size, 40);
    assert.equal(cases.filter((item) => item.followUps?.length === 1).length, 4);
    assert.equal(cases.filter((item) => item.expectHumanHandoff).length, 12);
    assert.equal(cases.reduce((sum, item) => sum + item.expectedTickets.length, 0), 9);
    assert.ok(cases.every((item) => !replay.some((baseline) => baseline.message === item.message)));
});
