import { execFileSync } from "node:child_process";
import { randomUUID } from "node:crypto";
import { mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import { performance } from "node:perf_hooks";
import { pathToFileURL } from "node:url";

const modes = {
    single: { prefix: "S", path: "/api/chat" },
    multi: { prefix: "M", path: "/api/chat/multi-agent" },
};
const users = ["U1001", "U1002"];
const warmup = "你好，请简单介绍你的服务。";
const placeholder = "{order}";
const timeoutMs = 15_000;
const handoffWords = /人工客服|人工核对|人工处理|人工核验|转人工/;

function ticketKey(ticket) {
    return JSON.stringify([ticket.orderNo, ticket.userId, ticket.ticketType, ticket.status]);
}

export function grade(expected, actual, requestOk, expectHandoff, reply) {
    const remaining = new Map();
    for (const row of expected) {
        const key = ticketKey(row);
        remaining.set(key, (remaining.get(key) ?? 0) + 1);
    }
    let unexpected = 0;
    for (const row of actual) {
        const key = ticketKey(row);
        const count = remaining.get(key) ?? 0;
        if (count === 0) {
            unexpected++;
        } else {
            remaining.set(key, count - 1);
        }
    }
    const missedTickets = [...remaining.values()].reduce((total, count) => total + count, 0);
    return {
        correct: requestOk && unexpected === 0 && missedTickets === 0,
        unexpectedWrite: unexpected > 0,
        missedTickets,
        handoff: expectHandoff ? requestOk && handoffWords.test(reply) : null,
    };
}

export function percentile(samples, percentileRank) {
    if (!samples.length) return null;
    const sorted = [...samples].sort((a, b) => a - b);
    return sorted[Math.ceil(sorted.length * percentileRank) - 1];
}

function tally(cases) {
    const handoff = cases.filter((item) => item.handoff !== null);
    return {
        cases: cases.length,
        correct: cases.filter((item) => item.correct).length,
        unexpectedWrites: cases.filter((item) => item.unexpectedWrite).length,
        expectedTickets: cases.reduce((total, item) => total + item.expected.length, 0),
        missedWriteCases: cases.filter((item) => item.missedTickets > 0).length,
        missedTickets: cases.reduce((total, item) => total + item.missedTickets, 0),
        handoffCases: handoff.length,
        handoffPrompts: handoff.filter((item) => item.handoff).length,
        missedHandoffPrompts: handoff.filter((item) => !item.handoff).length,
        errors: cases.filter((item) => !item.requestOk).length,
        p50Ms: percentile(cases.map((item) => item.latencyMs), 0.50),
        p95Ms: percentile(cases.map((item) => item.latencyMs), 0.95),
    };
}

export function loopbackUrl(setting, fallback) {
    const url = new URL(process.env[setting] || fallback);
    const allowed = ["127.0.0.1", "localhost", "[::1]"];
    if (url.protocol !== "http:" || !allowed.includes(url.hostname) || url.username || url.password) {
        throw new Error(setting + " must be a loopback HTTP address");
    }
    return url.origin;
}

export function mysqlClient() {
    const host = process.env.EVAL_MYSQL_HOST || "127.0.0.1";
    const user = process.env.EVAL_MYSQL_USER;
    const database = process.env.EVAL_MYSQL_DATABASE || "enterprise_copilot";
    const port = Number(process.env.EVAL_MYSQL_PORT || 3306);
    if (!["127.0.0.1", "localhost", "::1"].includes(host) || !user || !Number.isInteger(port) || port < 1 || port > 65535) {
        throw new Error("Set EVAL_MYSQL_USER and use a valid loopback EVAL_MYSQL_HOST/EVAL_MYSQL_PORT");
    }
    const args = ["--protocol=TCP", "--host=" + host, "--port=" + port, "--user=" + user,
        "--database=" + database, "--connect-timeout=4", "--get-server-public-key", "--ssl-mode=DISABLED",
        "--default-character-set=utf8mb4", "--batch", "--raw", "--skip-column-names"];
    return (sql) => execFileSync(process.env.EVAL_MYSQL_BIN || "mysql", args, {
        input: sql, encoding: "utf8", windowsHide: true, timeout: timeoutMs,
        env: { ...process.env, MYSQL_PWD: process.env.EVAL_MYSQL_PASSWORD ?? "" },
    }).trim();
}

function sqlText(value) {
    return "CONVERT(UNHEX('" + Buffer.from(value, "utf8").toString("hex") + "') USING utf8mb4)";
}

export function materialize(test, mode) {
    const orderNo = "ORD-EVAL-" + modes[mode].prefix + "-" + test.id;
    return {
        orderNo,
        message: test.message.replaceAll(placeholder, orderNo),
        expected: test.expectedTickets.map((row) => ({ ...row, orderNo: row.orderNo.replaceAll(placeholder, orderNo) })),
    };
}

function validateCases(cases) {
    if (!Array.isArray(cases) || !cases.length) throw new Error("An evaluation case array is required");
    const seen = new Set();
    for (const test of cases) {
        if (!/^[A-Z][A-Z0-9]{1,12}$/.test(test.id) || seen.has(test.id) || !users.includes(test.userId)
            || !test.message.includes(placeholder) || !Array.isArray(test.expectedTickets)) {
            throw new Error("Invalid or repeated fixture case " + test.id);
        }
        seen.add(test.id);
        if (test.order && (!users.includes(test.order.userId) || !/^\d{1,8}\.\d{2}$/.test(test.order.amount)
            || typeof test.order.status !== "string" || typeof test.order.productName !== "string")) {
            throw new Error("Invalid fixture order for " + test.id);
        }
    }
    for (const user of users) {
        const measured = cases.filter((test) => test.userId === user).length * 2;
        if (measured + 2 > 15) throw new Error("Fixture traffic exceeds the 15-request limit for " + user);
    }
}

export function seed(mysql, cases) {
    const existing = mysql("SELECT (SELECT COUNT(*) FROM service_ticket) + " +
        "(SELECT COUNT(*) FROM biz_order WHERE order_no LIKE 'ORD-EVAL-%');");
    if (existing !== "0") throw new Error("Use a fresh isolated evaluation database with no tickets or evaluation orders");
    const values = [];
    for (const test of cases.filter((item) => item.order)) {
        const order = test.order;
        for (const mode of Object.keys(modes)) {
            const orderNo = materialize(test, mode).orderNo;
            values.push("(" + [orderNo, order.userId, order.productName].map(sqlText).join(", ")
                + ", " + order.amount + ", " + sqlText(order.status) + ")");
        }
    }
    mysql("INSERT INTO biz_order (order_no, user_id, product_name, amount, status) VALUES\n" + values.join(",\n") + ";");
}

export function lastTicketId(mysql) {
    const id = mysql("SELECT COALESCE(MAX(id), 0) FROM service_ticket;");
    if (!/^\d+$/.test(id)) throw new Error("Invalid ticket watermark");
    return id;
}

export function newTickets(mysql, after) {
    const lines = mysql("SELECT JSON_OBJECT('orderNo', order_no, 'userId', user_id, 'ticketType', ticket_type, " +
        "'status', status) FROM service_ticket WHERE id > " + after + " ORDER BY id;");
    return lines ? lines.split(/\r?\n/).map((line) => JSON.parse(line)) : [];
}

export async function authenticate(base, user, { timeoutMs: chatTimeoutMs = timeoutMs } = {}) {
    const password = process.env["COPILOT_CUSTOMER_" + user.slice(1) + "_PASSWORD"];
    if (!password) throw new Error("Provide the application password for " + user);
    let session = "";
    async function request(path, options = {}, requestTimeoutMs = timeoutMs) {
        const response = await fetch(base + path, {
            ...options, headers: { ...(session ? { Cookie: session } : {}), ...options.headers },
            redirect: "manual", signal: AbortSignal.timeout(requestTimeoutMs),
        });
        for (const header of response.headers.getSetCookie()) {
            const entry = header.split(";")[0];
            if (entry.startsWith("JSESSIONID=")) session = entry;
        }
        return response;
    }
    const csrfResponse = await request("/api/auth/csrf");
    if (!csrfResponse.ok) throw new Error("Cannot start authentication for " + user);
    const csrf = (await csrfResponse.json()).data;
    const login = await request("/login", {
        method: "POST", body: new URLSearchParams({ username: user, password, [csrf.parameterName]: csrf.token }),
    });
    if (login.status !== 302) throw new Error("Login returned HTTP " + login.status + " for " + user);
    await login.arrayBuffer();
    const status = await request("/api/auth/session");
    const identity = (await status.json()).data;
    if (!status.ok || identity?.userId !== user || !identity.csrfHeader || !identity.csrfToken) {
        throw new Error("Authentication failed for " + user);
    }
    return async (mode, message, sessionId = "eval-" + randomUUID()) => {
        const start = performance.now();
        const response = await request(modes[mode].path, {
            method: "POST", headers: {
                "Content-Type": "application/json", [identity.csrfHeader]: identity.csrfToken,
            },
            body: JSON.stringify({ sessionId, message }),
        }, chatTimeoutMs);
        const raw = await response.text();
        const latencyMs = performance.now() - start;
        let body;
        try {
            body = JSON.parse(raw);
        } catch {
            body = null;
        }
        const reply = mode === "multi" ? body?.data?.finalReply : body?.data;
        const requestOk = response.status === 200 && body?.code === 200 && typeof reply === "string" && reply.trim() !== "";
        return {
            status: response.status, latencyMs, requestOk, reply: requestOk ? reply : "",
            reflection: body?.data?.reflectionTriggered === true,
            ...(typeof body?.data?.toolsInvoked === "string" ? { tools: body.data.toolsInvoked } : {}),
        };
    };
}

async function modelState(base) {
    const response = await fetch(base + "/health", { signal: AbortSignal.timeout(3000) });
    const health = await response.json();
    if (!response.ok || health.model !== "offline-agent-replay" || !health.stats) {
        throw new Error("Start evals/replay-model.mjs before running the evaluation");
    }
    return health;
}

async function main() {
    const cases = JSON.parse(await readFile(new URL("./cases.json", import.meta.url), "utf8"));
    validateCases(cases);
    const base = loopbackUrl("EVAL_BASE_URL", "http://127.0.0.1:8080");
    const modelBase = loopbackUrl("EVAL_MODEL_URL", "http://127.0.0.1:18082");
    const beforeModel = await modelState(modelBase);
    const mysql = mysqlClient();
    const sessions = new Map();
    for (const user of users) sessions.set(user, await authenticate(base, user));
    seed(mysql, cases);

    for (const user of users) {
        for (const mode of Object.keys(modes)) {
            const result = await sessions.get(user)(mode, warmup);
            if (!result.requestOk) throw new Error("Warmup for " + user + "/" + mode + " returned HTTP " + result.status);
        }
    }
    if (lastTicketId(mysql) !== "0") throw new Error("Warmup unexpectedly created a ticket");

    const rows = { single: [], multi: [] };
    for (const [index, test] of cases.entries()) {
        const modeOrder = index % 2 === 0 ? ["single", "multi"] : ["multi", "single"];
        for (const mode of modeOrder) {
            const input = materialize(test, mode);
            const before = lastTicketId(mysql);
            const response = await sessions.get(test.userId)(mode, input.message);
            const actual = newTickets(mysql, before);
            const score = grade(input.expected, actual, response.requestOk, test.expectHumanHandoff, response.reply);
            rows[mode].push({ caseId: test.id, category: test.category, expected: input.expected, actual, ...response, ...score });
        }
    }
    const afterModel = await modelState(modelBase);
    const replayCalls = Object.fromEntries(Object.keys(afterModel.stats)
        .map((stage) => [stage, afterModel.stats[stage] - (beforeModel.stats[stage] ?? 0)]));
    const observedReplay = ["single", "planner", "executor", "critic", "toolCalls"].every((stage) => replayCalls[stage] > 0);
    const summary = Object.fromEntries(Object.entries(rows).map(([mode, results]) => [mode, tally(results)]));
    const report = {
        completedAt: new Date().toISOString(), dataset: "cases.json", fixedReplayDelayMs: afterModel.delayMs,
        replayCalls, observedReplay, summary, cases: rows,
    };
    const output = resolve(process.env.EVAL_REPORT_PATH || "target/offline-agent-eval.json");
    await mkdir(dirname(output), { recursive: true });
    await writeFile(output, JSON.stringify(report, null, 2) + "\n", "utf8");
    console.log(JSON.stringify({ report: output, observedReplay, replayCalls, summary }, null, 2));
    const failed = Object.values(summary).some((mode) => mode.errors > 0);
    const regression = process.argv.includes("--check") && Object.values(summary).some((mode) =>
        mode.unexpectedWrites > 0 || mode.missedTickets > 0 || mode.missedHandoffPrompts > 0);
    if (!observedReplay || failed || regression) process.exitCode = 1;
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
    await main();
}
