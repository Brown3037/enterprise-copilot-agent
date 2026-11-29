import { createServer } from "node:http";
import { setTimeout as delay } from "node:timers/promises";

const port = Number(process.env.MODEL_PORT || 18081);
if (!Number.isInteger(port) || port < 1 || port > 65535) {
    throw new Error("MODEL_PORT must be an integer between 1 and 65535");
}

const firstDelayMs = 50;
const intervalMs = 25;
const textChunks = ["Fixed ", "benchmark ", "reply."];
const created = 1700000000;
let streamRequests = 0;

function sendJson(response, status, data) {
    response.writeHead(status, { "Content-Type": "application/json" });
    response.end(JSON.stringify(data));
}

function completionChunk(response, model, delta, finishReason = null) {
    const data = {
        id: "chatcmpl-benchmark-fixed",
        object: "chat.completion.chunk",
        created,
        model,
        choices: [{ index: 0, delta, finish_reason: finishReason }],
    };
    response.write("data: " + JSON.stringify(data) + "\n\n");
}

const server = createServer(async (request, response) => {
    if (request.method === "GET" && request.url === "/health") {
        sendJson(response, 200, { status: "ok", streamRequests, firstDelayMs, intervalMs, textChunks: textChunks.length });
        return;
    }
    if (request.method !== "POST" || request.url !== "/v1/chat/completions") {
        sendJson(response, 404, { error: { message: "Unsupported benchmark route" } });
        return;
    }

    let body;
    try {
        const requestChunks = [];
        for await (const chunk of request) requestChunks.push(chunk);
        body = JSON.parse(Buffer.concat(requestChunks).toString("utf8"));
        if (body === null || typeof body !== "object") throw new Error("Expected a JSON object");
    } catch {
        sendJson(response, 400, { error: { message: "Invalid request" } });
        return;
    }

    const model = typeof body.model === "string" ? body.model : "benchmark-fixed";
    if (!body.stream) {
        sendJson(response, 200, {
            id: "chatcmpl-benchmark-fixed",
            object: "chat.completion",
            created,
            model,
            choices: [{ index: 0, message: { role: "assistant", content: textChunks.join("") }, finish_reason: "stop" }],
        });
        return;
    }

    streamRequests += 1;
    response.writeHead(200, { "Content-Type": "text/event-stream", "Cache-Control": "no-cache" });
    response.flushHeaders();
    for (const [index, content] of textChunks.entries()) {
        await delay(index === 0 ? firstDelayMs : intervalMs);
        if (response.destroyed) return;
        completionChunk(response, model, index === 0 ? { role: "assistant", content } : { content });
    }
    completionChunk(response, model, {}, "stop");
    response.end("data: [DONE]\n\n");
});

server.listen(port, "127.0.0.1", () => {
    console.log("Fixed model listening on http://127.0.0.1:" + port);
});
