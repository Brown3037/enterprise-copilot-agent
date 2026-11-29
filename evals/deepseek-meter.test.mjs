import assert from "node:assert/strict";
import { once } from "node:events";
import { test } from "node:test";
import { createDeepSeekMeter } from "./deepseek-meter.mjs";

const fixtureKey = "provider-test-credential";
const localToken = "loopback-test-credential";
const messages = [{ role: "system", content: "业务执行器 Executor" }, { role: "user", content: "fixture text" }];
const tool = { type: "function", function: { name: "queryOrderByNo" } };
const modelReply = {
    model: "deepseek-flash",
    choices: [{
        finish_reason: "tool_calls",
        message: { role: "assistant", tool_calls: [{ function: { name: "queryOrderByNo", arguments: "private arguments" } }] },
    }],
    usage: { prompt_tokens: 10, completion_tokens: 4, total_tokens: 14 },
};

async function listen(t, fetchImpl, limits = {}) {
    const server = createDeepSeekMeter({ apiKey: fixtureKey, proxyToken: localToken, fetchImpl, ...limits });
    server.listen(0, "127.0.0.1");
    await once(server, "listening");
    t.after(() => new Promise((resolve) => {
        server.close(resolve);
        server.closeAllConnections();
    }));
    return "http://127.0.0.1:" + server.address().port;
}

function chat(base, payload = { messages }, token = localToken) {
    return fetch(base + "/v1/chat/completions", {
        method: "POST",
        headers: { Authorization: "Bearer " + token, "Content-Type": "application/json" },
        body: JSON.stringify(payload),
    });
}

async function readUsage(base, after = 0) {
    return (await fetch(base + "/usage?after=" + after)).json();
}

test("forwards tools with fixed DeepSeek options and records provider token usage", async (t) => {
    let forwarded;
    const responseBody = JSON.stringify(modelReply, null, 2);
    const base = await listen(t, (url, options) => {
        forwarded = { url, options };
        return Promise.resolve(new Response(responseBody));
    });
    const health = await (await fetch(base + "/health")).json();
    assert.equal(health.provider, "deepseek");
    assert.equal(health.calls, 0);
    const response = await chat(base, {
        messages, tools: [tool], tool_choice: "auto", stream: false, stream_options: { include_usage: true },
        model: "other", reasoning_effort: "high", thinking: { type: "enabled" }, max_tokens: 32, temperature: 1,
    });
    assert.equal(response.status, 200);
    assert.equal(await response.text(), responseBody);
    assert.equal(forwarded.url, "https://api.deepseek.com/chat/completions");
    assert.equal(forwarded.options.headers.Authorization, "Bearer " + fixtureKey);
    assert.equal(forwarded.options.redirect, "error");
    assert.deepEqual(JSON.parse(forwarded.options.body), {
        messages, tools: [tool], tool_choice: "auto",
        model: "deepseek-flash", stream: false, thinking: { type: "disabled" }, reasoning_effort: "none",
        temperature: 0.2, max_tokens: 768,
    });
    const usage = await readUsage(base);
    assert.equal(usage.lastId, 1);
    assert.equal(usage.inFlight, 0);
    assert.equal(usage.reportedTokens, 14);
    const [record] = usage.records;
    assert.equal(record.id, 1);
    assert.equal(record.status, 200);
    assert.equal(record.stage, "executor");
    assert.equal(record.finishReason, "tool_calls");
    assert.deepEqual(record.toolNames, ["queryOrderByNo"]);
    assert.deepEqual(record.usage, { promptTokens: 10, completionTokens: 4, totalTokens: 14 });
    assert.ok(record.elapsedMs >= 0);
    assert.doesNotMatch(JSON.stringify(record), /fixture text|private arguments|credential/);
    assert.deepEqual((await readUsage(base, 1)).records, []);
    assert.equal((await fetch(base + "/usage?after=2")).status, 400);
});

test("preserves provider error status and redacts an echoed credential", async (t) => {
    const base = await listen(t, async () =>
        Response.json({ error: { message: "Rejected " + fixtureKey } }, { status: 401 }));
    const response = await chat(base);
    assert.equal(response.status, 401);
    assert.deepEqual(await response.json(), { error: { message: "Rejected [redacted]" } });
    const [record] = (await readUsage(base)).records;
    assert.equal(record.errorKind, "upstream_http");
    assert.equal(record.status, 401);
    assert.equal(record.usage, null);
});

test("rejects unauthenticated, streaming, and server-tool requests before provider submission", async (t) => {
    const base = await listen(t, async () => assert.fail("Provider should not be called"));
    assert.equal((await chat(base, { messages }, "wrong")).status, 401);
    assert.equal((await chat(base, { messages, stream: true })).status, 400);
    assert.equal((await chat(base, { messages, tools: [{ type: "deepseek_web_search" }] })).status, 400);
    assert.deepEqual((await readUsage(base)).records, []);
});

test("marks calls in flight and rejects overlap to keep evaluation attribution intact", async (t) => {
    const started = Promise.withResolvers();
    const upstream = Promise.withResolvers();
    const base = await listen(t, () => {
        started.resolve();
        return upstream.promise;
    });
    const pending = chat(base);
    await started.promise;
    const active = await readUsage(base);
    assert.equal(active.lastId, 1);
    assert.equal(active.inFlight, 1);
    assert.deepEqual(active.records, []);
    assert.equal((await chat(base)).status, 409);
    upstream.resolve(Response.json(modelReply));
    assert.equal((await pending).status, 200);
    const completed = await readUsage(base);
    assert.equal(completed.inFlight, 0);
    assert.equal(completed.records.length, 1);
});

test("holds the call budget even if the provider does not report tokens", async (t) => {
    const base = await listen(t, async () => Response.json({ choices: [] }), { maxCalls: 1 });
    assert.equal((await chat(base)).status, 200);
    assert.equal((await chat(base)).status, 429);
    const usage = await readUsage(base);
    assert.equal(usage.budgetExceeded, true);
    assert.equal(usage.lastId, 1);
    assert.equal(usage.records[0].usage, null);
    assert.equal(usage.reportedTokens, 0);
});

test("holds the cumulative reported-token budget without allocating a new ID", async (t) => {
    const base = await listen(t, async () => Response.json(modelReply), { maxTotalTokens: 14 });
    assert.equal((await chat(base)).status, 200);
    assert.equal((await chat(base)).status, 429);
    const usage = await readUsage(base, 1);
    assert.equal(usage.budgetExceeded, true);
    assert.equal(usage.lastId, 1);
    assert.deepEqual(usage.records, []);
});

test("records provider timeouts without claiming token usage", async (t) => {
    const base = await listen(t, (url, { signal }) => new Promise((resolve, reject) => {
        signal.addEventListener("abort", () => reject(signal.reason), { once: true });
    }), { timeoutMs: 10 });
    assert.equal((await chat(base)).status, 504);
    const usage = await readUsage(base);
    assert.equal(usage.inFlight, 0);
    assert.equal(usage.records[0].errorKind, "upstream_timeout");
    assert.equal(usage.records[0].usage, null);
});
