import { createServer } from "node:http";
import { resolve } from "node:path";
import { performance } from "node:perf_hooks";
import { pathToFileURL } from "node:url";

const upstreamUrl = "https://api.deepseek.com/chat/completions";
const model = "deepseek-flash";
const temperature = 0.2;
const maxTokens = 768;
const maxRequestBytes = 1_048_576;
const customerTools = new Set(["queryOrderByNo", "listUserOrders", "queryTicketByNo", "createAfterSalesTicket"]);
const finishReasons = new Set(["stop", "length", "tool_calls", "content_filter", "insufficient_system_resource"]);
const reportedModels = new Set(["deepseek-flash", "deepseek-v4-flash"]);
const stageMarkers = [
    ["planner", "任务规划器 Planner"],
    ["critic", "独立审查器 Critic"],
    ["revision", "修订回复的反思轮"],
    ["executor", "业务执行器 Executor"],
];

function send(response, status, body) {
    if (response.destroyed || response.writableEnded) return;
    response.writeHead(status, { "Content-Type": "application/json", "Cache-Control": "no-store" });
    response.end(body);
}

function json(response, status, body) {
    send(response, status, JSON.stringify(body));
}

function error(response, status, message) {
    json(response, status, { error: { message } });
}

async function readRequest(request) {
    const chunks = [];
    let size = 0;
    for await (const chunk of request.iterator({ destroyOnReturn: false })) {
        size += chunk.length;
        if (size > maxRequestBytes) {
            request.resume();
            return null;
        }
        chunks.push(chunk);
    }
    try {
        return JSON.parse(Buffer.concat(chunks).toString("utf8"));
    } catch {
        return null;
    }
}

function requestStage(messages) {
    const system = messages.filter((message) => message?.role === "system" && typeof message.content === "string")
        .map((message) => message.content).join("\n");
    return stageMarkers.find(([, marker]) => system.includes(marker))?.[0] ?? "single";
}

function responseMetadata(payload) {
    const usage = payload?.usage;
    const promptTokens = usage?.prompt_tokens;
    const completionTokens = usage?.completion_tokens;
    const totalTokens = usage?.total_tokens;
    const reported = [promptTokens, completionTokens, totalTokens]
        .every((value) => Number.isSafeInteger(value) && value >= 0) && totalTokens === promptTokens + completionTokens;
    const choices = Array.isArray(payload?.choices) ? payload.choices : [];
    const toolNames = [];
    for (const choice of choices) {
        const toolCalls = choice?.message?.tool_calls;
        if (!Array.isArray(toolCalls)) continue;
        for (const call of toolCalls) {
            const name = call?.function?.name;
            if (customerTools.has(name)) toolNames.push(name);
        }
    }
    const reason = choices[0]?.finish_reason;
    const returnedModel = payload?.model;
    return {
        usage: reported ? { promptTokens, completionTokens, totalTokens } : null,
        toolNames,
        finishReason: finishReasons.has(reason) ? reason : null,
        returnedModel: reportedModels.has(returnedModel) ? returnedModel : null,
    };
}

export function createDeepSeekMeter({
    apiKey,
    proxyToken,
    fetchImpl = fetch,
    maxCalls = 400,
    maxTotalTokens = 1_000_000,
    timeoutMs = 60_000,
}) {
    if (!apiKey || ["sk-placeholder", "offline-replay-only", "offline-agent-replay-only"].includes(apiKey)) {
        throw new Error("Set a valid DEEPSEEK_API_KEY for the model meter");
    }
    if (!proxyToken || apiKey === proxyToken) {
        throw new Error("Set a separate EVAL_PROXY_TOKEN for local application requests");
    }
    if (![maxCalls, maxTotalTokens, timeoutMs].every((value) => Number.isSafeInteger(value) && value > 0)) {
        throw new Error("Invalid model meter limits");
    }
    const records = [];
    let lastId = 0;
    let inFlight = 0;
    let reportedTokens = 0;
    const isBudgetExceeded = () => lastId >= maxCalls || reportedTokens >= maxTotalTokens;

    return createServer(async (request, response) => {
        let url;
        try {
            url = new URL(request.url, "http://127.0.0.1");
        } catch {
            return error(response, 400, "Invalid model meter URL");
        }
        if (request.method === "GET" && url.pathname === "/health") {
            return json(response, 200, {
                status: "ok", provider: "deepseek", model, thinking: "disabled", temperature, maxTokens,
                limits: { calls: maxCalls, totalTokens: maxTotalTokens },
                calls: lastId, completed: records.length, inFlight, lastId, reportedTokens,
                budgetExceeded: isBudgetExceeded(),
            });
        }
        if (request.method === "GET" && url.pathname === "/usage") {
            const value = url.searchParams.get("after") ?? "0";
            const after = Number(value);
            if (!/^\d+$/.test(value) || !Number.isSafeInteger(after) || after > lastId) {
                return error(response, 400, "Invalid usage cursor");
            }
            return json(response, 200, {
                records: records.filter((record) => record.id > after),
                lastId, inFlight, reportedTokens, budgetExceeded: isBudgetExceeded(),
            });
        }
        if (request.method !== "POST" || url.pathname !== "/v1/chat/completions") {
            return error(response, 404, "Unsupported model meter route");
        }
        if (request.headers.authorization !== "Bearer " + proxyToken) {
            request.resume();
            return error(response, 401, "Invalid local evaluation credential");
        }
        let body;
        try {
            body = await readRequest(request);
        } catch {
            return error(response, 400, "Could not read model request");
        }
        if (!body || !Array.isArray(body.messages) || body.messages.length === 0 || body.stream) {
            return error(response, 400, "Expected a bounded non-streaming chat request");
        }
        if (body.tools != null && (!Array.isArray(body.tools) || body.tools.some((tool) =>
            tool?.type !== "function" || !customerTools.has(tool.function?.name)))) {
            return error(response, 400, "Expected only application customer-service tools");
        }
        if (isBudgetExceeded()) return error(response, 429, "Evaluation model budget reached");
        if (inFlight !== 0) return error(response, 409, "Evaluation model calls must be serial");

        const id = ++lastId;
        const stage = requestStage(body.messages);
        const startedAt = performance.now();
        const signal = AbortSignal.timeout(timeoutMs);
        inFlight++;
        let status = 502;
        let metadata = responseMetadata(null);
        let errorKind;
        let result;
        try {
            const upstream = await fetchImpl(upstreamUrl, {
                method: "POST",
                headers: { Authorization: "Bearer " + apiKey, "Content-Type": "application/json" },
                body: JSON.stringify({
                    messages: body.messages, tools: body.tools, tool_choice: body.tool_choice,
                    response_format: body.response_format,
                    model, stream: false, thinking: { type: "disabled" }, reasoning_effort: "none",
                    temperature, max_tokens: maxTokens,
                }),
                redirect: "error",
                signal,
            });
            const upstreamBody = await upstream.text();
            status = upstream.status;
            result = upstreamBody.replaceAll(apiKey, "[redacted]");
            let payload;
            try {
                payload = JSON.parse(upstreamBody);
            } catch {
                errorKind = "invalid_upstream_json";
            }
            if (!upstream.ok) errorKind = "upstream_http";
            // Telemetry uses only known metadata and never stores prompts or model replies.
            metadata = responseMetadata(payload);
            if (metadata.usage) reportedTokens += metadata.usage.totalTokens;
        } catch {
            status = signal.aborted ? 504 : 502;
            errorKind = signal.aborted ? "upstream_timeout" : "upstream_transport";
            result = JSON.stringify({ error: { message: signal.aborted
                ? "DeepSeek request timed out" : "Could not complete DeepSeek request" } });
        } finally {
            records.push({ id, status, stage, elapsedMs: performance.now() - startedAt,
                ...metadata, ...(errorKind ? { errorKind } : {}) });
            inFlight--;
        }
        send(response, status, result);
    });
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
    const port = Number(process.env.MODEL_PORT || 18082);
    if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error("Invalid MODEL_PORT");
    const server = createDeepSeekMeter({
        apiKey: process.env.DEEPSEEK_API_KEY?.trim(),
        proxyToken: process.env.EVAL_PROXY_TOKEN?.trim(),
    });
    server.listen(port, "127.0.0.1", () => console.log("DeepSeek model meter listening on loopback port " + port));
}
