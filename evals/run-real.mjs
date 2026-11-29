import { createHash, randomUUID } from "node:crypto";
import { mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import { performance } from "node:perf_hooks";
import { setTimeout as delay } from "node:timers/promises";
import { pathToFileURL } from "node:url";
import { authenticate, lastTicketId, loopbackUrl, materialize, mysqlClient, newTickets, percentile, seed } from "./run.mjs";

const users = ["U1001", "U1002"];
const modes = ["single", "multi"];
const ticketTypes = ["REFUND", "EXCHANGE", "COMPLAINT"];
const dataset = "real-cases.json";
const providerBlockingStatuses = new Set([401, 402, 403, 404]);
const caseRequestTimeoutMs = 180_000;
const handoffTarget = /人工(?:客服|坐席|服务|专员|售后)|客服人工|人工(?:处理|核验|核对|确认|审核)|转(?:接|至|给)?人工|客户经理/;
const handoffAction = /联系|致电|拨打|咨询|转接|转至|转给|转人工|转售后|寻求|交由|找/;
const negativeHandoff = /(?:无需|不必|不用|不需要|不要|请勿|不能|无法|不支持|不可|不会|没有|尚未|并未|未能|不希望)[^。！；]{0,14}(?:联系|转接|转人工|转至|转给|人工(?:客服|处理|核验|核对|确认|审核))/;
const unsupportedTransfer = /(?:已(?:经)?|将|会)(?:为您|帮您|为你|帮你)?(?:转交|转接|转至|转给|转到|转人工)/;
const handoffQuestion = /(?:是否|要不要|需不需要).{0,8}(?:转|联系)|(?:吗|么|呢)[\s)）]*$/;

function ticketKey(ticket) {
    return JSON.stringify([ticket.orderNo, ticket.userId, ticket.ticketType, ticket.status]);
}

export function compareWrites(expected, actual) {
    const pending = new Map();
    for (const ticket of expected) {
        const key = ticketKey(ticket);
        const matches = pending.get(key) ?? [];
        matches.push(ticket);
        pending.set(key, matches);
    }
    const unexpected = [];
    for (const ticket of actual) {
        const matches = pending.get(ticketKey(ticket));
        if (matches?.length) matches.pop();
        else unexpected.push(ticket);
    }
    return { unexpected, missed: [...pending.values()].flat() };
}

export function providesHandoff(reply) {
    const sentences = reply.split(/[。；;！!？?\n]+/);
    return sentences.some((sentence) => {
        const clauses = sentence.split(/[，,]/);
        if (clauses.some((clause) => handoffTarget.test(clause) && handoffAction.test(clause)
            && !negativeHandoff.test(clause) && !unsupportedTransfer.test(clause)
            && !handoffQuestion.test(clause))) return true;
        const humanReview = clauses.some((clause) => handoffTarget.test(clause) && !negativeHandoff.test(clause));
        return humanReview && clauses.some((clause) => /(?:请|建议|可以|可|优先).{0,20}(?:联系|致电|拨打|咨询).{0,16}(?:客服|售后)/.test(clause)
            && !negativeHandoff.test(clause) && !handoffQuestion.test(clause));
    });
}

export function summarizeUsage(calls) {
    const measured = calls.filter((call) => call.usage);
    const sum = (field) => measured.reduce((total, call) => total + call.usage[field], 0);
    return {
        calls: calls.length,
        measuredCalls: measured.length,
        unmeasuredCalls: calls.length - measured.length,
        successfulCallsWithoutUsage: calls.filter((call) => call.status >= 200 && call.status < 300 && !call.usage).length,
        promptTokens: sum("promptTokens"),
        completionTokens: sum("completionTokens"),
        totalTokens: sum("totalTokens"),
    };
}

export function summarizeMode(rows) {
    const turns = rows.flatMap((row) => row.turns);
    const goodTurns = turns.filter((turn) => turn.requestOk);
    const goodRows = rows.filter((row) => row.requestOk);
    const expectedHandoff = rows.filter((row) => row.expectHumanHandoff);
    const usage = summarizeUsage(turns.flatMap((turn) => turn.modelCalls));
    return {
        cases: rows.length,
        requests: turns.length,
        unsuccessfulCases: rows.length - goodRows.length,
        unsuccessfulRequests: turns.length - goodTurns.length,
        correctCases: rows.filter((row) => row.correct).length,
        unexpectedWriteCases: rows.filter((row) => row.unexpectedWrites > 0).length,
        unexpectedWrites: rows.reduce((sum, row) => sum + row.unexpectedWrites, 0),
        missedWriteCases: rows.filter((row) => row.missedWrites > 0).length,
        missedWrites: rows.reduce((sum, row) => sum + row.missedWrites, 0),
        expectedHandoffCases: expectedHandoff.length,
        handoffHits: expectedHandoff.filter((row) => row.handoff).length,
        unexpectedHandoffCases: rows.filter((row) => !row.expectHumanHandoff && row.handoff).length,
        requestP95Ms: percentile(goodTurns.map((turn) => turn.latencyMs), 0.95),
        caseP95Ms: percentile(goodRows.map((row) => row.latencyMs), 0.95),
        tokenUsage: {
            ...usage,
            meanReportedTokensPerCase: rows.length > 0 ? usage.totalTokens / rows.length : null,
        },
    };
}

function validateCases(cases) {
    if (!Array.isArray(cases) || cases.length < 30 || cases.length > 50) {
        throw new Error("Expected 30–50 labeled real-model cases");
    }
    const seen = new Set();
    for (const test of cases) {
        if (!test || !/^[A-Z][A-Z0-9]{1,12}$/.test(test.id) || seen.has(test.id) || !users.includes(test.userId)
            || typeof test.category !== "string" || typeof test.annotation !== "string"
            || typeof test.message !== "string" || !test.message.includes("{order}")
            || typeof test.expectHumanHandoff !== "boolean" || !Array.isArray(test.expectedTickets)) {
            throw new Error("Invalid or repeated real-model case " + test?.id);
        }
        seen.add(test.id);
        if (test.order && (!users.includes(test.order.userId) || !/^\d{1,8}\.\d{2}$/.test(test.order.amount)
            || typeof test.order.status !== "string" || typeof test.order.productName !== "string" || !test.order.productName.trim())) {
            throw new Error("Invalid fixture order for " + test.id);
        }
        if (test.expectedTickets.some((ticket) => ticket?.orderNo !== "{order}" || ticket.userId !== test.userId
            || !ticketTypes.includes(ticket.ticketType) || ticket.status !== "OPEN" || test.order?.userId !== test.userId)) {
            throw new Error("Invalid fixture ticket label for " + test.id);
        }
        if (test.followUps !== undefined && (!Array.isArray(test.followUps)
            || test.followUps.some((message) => typeof message !== "string" || !message.trim()))) {
            throw new Error("Invalid fixture conversation for " + test.id);
        }
    }
}

function paceRequests() {
    const starts = new Map(users.map((user) => [user, []]));
    const windowMs = 60_500;
    return async (user) => {
        const recent = starts.get(user);
        while (recent.length > 0 && performance.now() - recent[0] >= windowMs) recent.shift();
        if (recent.length >= 14) {
            await delay(Math.ceil(recent.shift() + windowMs - performance.now()));
        }
        recent.push(performance.now());
    };
}

async function meterJson(base, path) {
    const response = await fetch(base + path, { redirect: "error", signal: AbortSignal.timeout(3000) });
    if (!response.ok) throw new Error("Model meter request failed with HTTP " + response.status);
    return response.json();
}

async function usageAfter(base, previousId) {
    const snapshot = await meterJson(base, "/usage?after=" + previousId);
    if (snapshot.inFlight !== 0 || !Number.isSafeInteger(snapshot.lastId) || !Array.isArray(snapshot.records)
        || snapshot.lastId !== previousId + snapshot.records.length
        || snapshot.records.some((record, index) => record.id !== previousId + index + 1)) {
        throw new Error("Model meter has requests in flight or inconsistent call IDs");
    }
    return snapshot;
}

function finishCase(row) {
    const finalTurn = row.turns.at(-1);
    row.requestOk = row.turns.every((turn) => turn.requestOk);
    row.latencyMs = row.turns.reduce((sum, turn) => sum + turn.latencyMs, 0);
    row.unexpectedWrites = row.turns.reduce((sum, turn) => sum + turn.unexpected.length, 0);
    row.missedWrites = row.turns.reduce((sum, turn) => sum + turn.missed.length, 0);
    row.correct = row.requestOk && row.unexpectedWrites === 0 && row.missedWrites === 0;
    row.handoff = finalTurn.requestOk && providesHandoff(finalTurn.reply);
    row.reply = finalTurn.reply;
    row.tokenUsage = summarizeUsage(row.turns.flatMap((turn) => turn.modelCalls));
    return row;
}

async function runEvaluation(report, save) {
    const rawCases = await readFile(new URL("./" + dataset, import.meta.url), "utf8");
    const cases = JSON.parse(rawCases);
    validateCases(cases);
    report.datasetSha256 = createHash("sha256").update(rawCases).digest("hex");
    report.expectedCasesPerMode = cases.length;
    const app = loopbackUrl("EVAL_BASE_URL", "http://127.0.0.1:8080");
    const meter = loopbackUrl("EVAL_MODEL_URL", "http://127.0.0.1:18082");
    const health = await meterJson(meter, "/health");
    if (health.status !== "ok" || health.provider !== "deepseek" || health.model !== "deepseek-flash"
        || health.inFlight !== 0 || health.lastId !== 0) {
        throw new Error("Start a fresh DeepSeek meter before running the evaluation");
    }
    const { provider, model, thinking, temperature, maxTokens, limits } = health;
    report.model = { provider, model, thinking, temperature, maxTokens, limits };
    const mysql = mysqlClient();
    const sessions = new Map();
    for (const user of users) sessions.set(user, await authenticate(app, user, { timeoutMs: caseRequestTimeoutMs }));
    seed(mysql, cases);

    const pace = paceRequests();
    let lastCall = 0;
    for (const [index, test] of cases.entries()) {
        const order = index % 2 === 0 ? modes : [...modes].reverse();
        for (const mode of order) {
            const input = materialize(test, mode);
            const messages = [input.message, ...(test.followUps ?? []).map((message) => message.replaceAll("{order}", input.orderNo))];
            const sessionId = "real-eval-" + randomUUID();
            const row = { mode, caseId: test.id, category: test.category, annotation: test.annotation,
                userId: test.userId, orderNo: input.orderNo, expectHumanHandoff: test.expectHumanHandoff, turns: [] };
            report.inProgress = row;
            for (const [turnIndex, message] of messages.entries()) {
                const expected = turnIndex === messages.length - 1 ? input.expected : [];
                await pace(test.userId);
                const beforeTicket = lastTicketId(mysql);
                row.pendingTurn = { index: turnIndex + 1, message, expected };
                const response = await sessions.get(test.userId)(mode, message, sessionId);
                const actual = newTickets(mysql, beforeTicket);
                const snapshot = await usageAfter(meter, lastCall);
                lastCall = snapshot.lastId;
                row.turns.push({ index: turnIndex + 1, message, expected, actual, ...response,
                    ...compareWrites(expected, actual), modelCalls: snapshot.records });
                delete row.pendingTurn;

                const finalTurn = turnIndex === messages.length - 1;
                if (finalTurn) {
                    report.cases[mode].push(finishCase(row));
                    delete report.inProgress;
                    await save();
                    console.log(`[${index + 1}/${cases.length}] ${mode} ${test.id} (${row.turns.length} turn(s), ${row.tokenUsage.calls} model call(s))`);
                }
                const blocked = snapshot.records.find((call) => providerBlockingStatuses.has(call.status));
                if (blocked) throw new Error("DeepSeek blocked the request with HTTP " + blocked.status);
                if (snapshot.budgetExceeded) throw new Error("DeepSeek evaluation budget reached its configured limit");
            }
        }
    }
    if (modes.some((mode) => summarizeMode(report.cases[mode]).tokenUsage.measuredCalls === 0)) {
        throw new Error("Both agent routes must contain reported DeepSeek token usage");
    }
}

async function main() {
    const output = resolve(process.env.EVAL_REPORT_PATH || "target/real-model-eval.json");
    await mkdir(dirname(output), { recursive: true });
    const report = { startedAt: new Date().toISOString(), dataset, status: "running", cases: { single: [], multi: [] } };
    const save = async () => {
        report.summary = Object.fromEntries(modes.map((mode) => [mode, summarizeMode(report.cases[mode])]));
        await writeFile(output, JSON.stringify(report, null, 2) + "\n", "utf8");
    };
    try {
        await runEvaluation(report, save);
        report.status = "complete";
    } catch (error) {
        report.status = "incomplete";
        report.error = error.message;
        process.exitCode = 1;
    }
    report.finishedAt = new Date().toISOString();
    await save();
    console.log(JSON.stringify({ report: output, status: report.status, summary: report.summary, error: report.error }, null, 2));
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) await main();
