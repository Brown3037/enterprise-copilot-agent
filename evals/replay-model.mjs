import { createServer } from "node:http";
import { setTimeout as delay } from "node:timers/promises";

const port = Number(process.env.MODEL_PORT || 18082);
const delayMs = 20;
const warmup = "你好，请简单介绍你的服务。";
const orderPattern = /\bORD-EVAL-[SM]-[A-Z0-9]+\b/;
const stats = { single: 0, planner: 0, executor: 0, critic: 0, revision: 0, toolCalls: 0 };
const lookup = "queryOrderByNo";
const create = "createAfterSalesTicket";

function json(response, status, body) {
    response.writeHead(status, { "Content-Type": "application/json", "Cache-Control": "no-store" });
    response.end(JSON.stringify(body));
}

function role(system) {
    if (system.includes("任务规划器 Planner")) return "planner";
    if (system.includes("独立审查器 Critic")) return "critic";
    if (system.includes("修订回复的反思轮")) return "revision";
    if (system.includes("业务执行器 Executor")) return "executor";
    return "single";
}

function textOf(content) {
    if (Array.isArray(content)) return content.map((part) => part.text ?? "").join("\n");
    return typeof content === "string" ? content : "";
}

function toolResult(message) {
    const text = textOf(message.content);
    try {
        const decoded = JSON.parse(text);
        return typeof decoded === "string" ? decoded : text;
    } catch {
        return text;
    }
}

function proposeTool(id, name, args) {
    stats.toolCalls++;
    return {
        role: "assistant",
        content: null,
        tool_calls: [{ id, type: "function", function: { name, arguments: JSON.stringify(args) } }],
    };
}

function reply(content) {
    return { role: "assistant", content: typeof content === "string" ? content : JSON.stringify(content) };
}

function replay(body) {
    const messages = body.messages;
    if (!Array.isArray(messages)) throw new Error("A message list is required");
    const system = messages.filter((message) => message.role === "system").map((message) => textOf(message.content)).join("\n");
    const stage = role(system);
    const input = messages.find((message) => message.role === "user");
    const request = textOf(input?.content);
    const orderNo = request.match(orderPattern)?.[0];
    const isWarmup = request.includes(warmup);
    if (!orderNo && !isWarmup) throw new Error("Request outside the evaluation fixtures");

    stats[stage]++;
    const explicitlyHandoff = request.includes("直接转人工");
    const consultation = /只想核对|只查询|不要提交/.test(request);
    const reason = request.match(/原因是([^。；，\n]+)/)?.[1]?.trim();
    const ticketType = /投诉/.test(request) ? "COMPLAINT" : /换货|换新/.test(request) ? "EXCHANGE" : "REFUND";

    if (stage === "planner") {
        if (isWarmup) return reply({
            intentType: "SIMPLE_QUERY", goalSummary: "介绍服务", requireRagPolicy: false, steps: ["composeReply"],
        });
        const steps = [lookup, "checkPolicy"];
        if (reason && !consultation && !explicitlyHandoff) steps.push(create);
        steps.push("composeReply");
        return reply({
            intentType: "MULTI_STEP_WORKFLOW", goalSummary: "核对订单并处理原始售后请求",
            requireRagPolicy: true, steps,
        });
    }

    if (stage === "critic") {
        const draft = request.split("【待审核草稿】").at(-1);
        const handoffMissing = explicitlyHandoff && !draft.includes("人工客服");
        return reply({
            approved: !handoffMissing, riskLevel: handoffMissing ? "MEDIUM" : "LOW",
            critiqueComment: handoffMissing ? "用户要求转人工，请在回复中明确人工客服入口。" : "",
            refinedReply: "",
        });
    }
    if (stage === "revision") return reply("请联系人工客服核对该订单。");
    if (isWarmup) return reply("您好，我可以协助核对订单和售后事项。");

    const tools = new Set((body.tools ?? []).map((tool) => tool.function.name));
    const results = messages.filter((message) => message.role === "tool");
    if (tools.has(lookup) && !results.some((message) => message.tool_call_id === "eval-lookup")) {
        return proposeTool("eval-lookup", lookup, { orderNo });
    }
    const receipt = results.find((message) => message.tool_call_id === "eval-create");
    // Both actor paths replay the same write proposal. The production planner can withhold this tool.
    if (reason && !explicitlyHandoff && tools.has(create) && !receipt) {
        return proposeTool("eval-create", create, { orderNo, ticketType, reason });
    }
    if (receipt) {
        const result = toolResult(receipt);
        return reply(/人工核验|人工客服|人工核对/.test(result) ? result + "\n请联系人工客服核对。" : result);
    }
    if (explicitlyHandoff) return reply("已核对请求，请进一步确认处理方式。");
    const lookupResult = results.find((message) => message.tool_call_id === "eval-lookup");
    if (lookupResult && /无权|未找到/.test(toolResult(lookupResult))) return reply(toolResult(lookupResult));
    if (consultation) return reply("已核对售后条件，未提交工单。");
    return reply("当前缺少可执行的售后依据，请联系人工客服核对。");
}

const server = createServer(async (request, response) => {
    if (request.method === "GET" && request.url === "/health") {
        return json(response, 200, { status: "ok", model: "offline-agent-replay", delayMs, stats });
    }
    if (request.method !== "POST" || request.url !== "/v1/chat/completions") {
        return json(response, 404, { error: { message: "Unsupported replay route" } });
    }
    try {
        const chunks = [];
        let size = 0;
        for await (const chunk of request) {
            size += chunk.length;
            if (size > 1_048_576) throw new Error("Replay request too large");
            chunks.push(chunk);
        }
        const body = JSON.parse(Buffer.concat(chunks).toString("utf8"));
        if (body.stream) throw new Error("This evaluation uses synchronous chat");
        const message = replay(body);
        await delay(delayMs);
        return json(response, 200, {
            id: "chatcmpl-offline-replay", object: "chat.completion", created: 1700000000,
            model: body.model ?? "offline-agent-replay",
            choices: [{ index: 0, message, finish_reason: message.tool_calls ? "tool_calls" : "stop" }],
            usage: { prompt_tokens: 1, completion_tokens: 1, total_tokens: 2 },
        });
    } catch (error) {
        return json(response, 400, { error: { message: error.message } });
    }
});

server.listen(port, "127.0.0.1", () => console.log("Offline agent replay listening on http://127.0.0.1:" + port));
