import http from "k6/http";
import { sleep } from "k6";
import { browser } from "k6/browser";
import { vu } from "k6/execution";
import { Counter, Rate, Trend } from "k6/metrics";
import { benchmarkSummary, envInteger, trendStats } from "./summary.js";

const baseUrl = (__ENV.BASE_URL || "http://127.0.0.1:8080").replace(/\/+$/, "");
const customers = ["U1001", "U1002"];
const requestsPerVu = envInteger("SSE_REQUESTS_PER_VU", 12, 1);
const warmupPerVu = envInteger("SSE_WARMUP_PER_VU", 2, 0);
if (requestsPerVu + warmupPerVu > 15) {
    throw new Error("Measured and warm-up requests must stay within the 15-request window per user");
}

const attempts = new Counter("chat_sse_requests");
const firstEvent = new Trend("chat_sse_first_event_ms", true);
const errors = new Rate("chat_sse_error_rate");

export const options = {
    scenarios: {
        chat_stream: {
            executor: "per-vu-iterations",
            vus: customers.length,
            iterations: 1,
            maxDuration: "2m",
            options: { browser: { type: "chromium" } },
        },
    },
    summaryTrendStats: trendStats,
    thresholds: { chat_sse_requests: ["count==" + customers.length * requestsPerVu], chat_sse_error_rate: ["rate==0"] },
};

function login(username) {
    const password = __ENV["COPILOT_CUSTOMER_" + username.slice(1) + "_PASSWORD"];
    if (!password) throw new Error("Set the benchmark password for " + username);

    const jar = new http.CookieJar();
    const params = { jar, timeout: "10s", redirects: 0 };
    const csrfResponse = http.get(baseUrl + "/api/auth/csrf", params);
    if (csrfResponse.status !== 200) throw new Error("Could not begin login for " + username);
    const loginCsrf = csrfResponse.json("data");
    const loginResponse = http.post(baseUrl + "/login", {
        username, password, [loginCsrf.parameterName]: loginCsrf.token,
    }, params);
    if (loginResponse.status !== 302) throw new Error("Login request failed for " + username);

    const sessionResponse = http.get(baseUrl + "/api/auth/session", params);
    if (sessionResponse.status !== 200) throw new Error("Could not read the signed-in session for " + username);
    const { userId, csrfHeader, csrfToken } = sessionResponse.json("data");
    const cookie = jar.cookiesForURL(baseUrl + "/")["JSESSIONID"]?.[0];
    if (userId !== username || !cookie || !csrfHeader || !csrfToken) {
        throw new Error("Unexpected signed-in session for " + username);
    }
    return { userId, cookie, csrfHeader, csrfToken };
}

export function setup() {
    const accounts = customers.map(login);
    return { accounts, startAt: Date.now() + 5000 };
}

async function readStream(page, account, sessionId) {
    return page.evaluate(async (serialized) => {
        const { csrfHeader, csrfToken, sessionId } = JSON.parse(serialized);
        const start = performance.now();
        let status = 0;
        let firstEventMs = null;
        let text = "";

        try {
            const response = await fetch("/api/chat/stream", {
                method: "POST",
                headers: { Accept: "text/event-stream", "Content-Type": "application/json", [csrfHeader]: csrfToken },
                body: JSON.stringify({ sessionId, message: "你好，请介绍你自己。" }),
                signal: AbortSignal.timeout(10_000),
            });
            status = response.status;
            if (status !== 200 || !response.body || !response.headers.get("content-type")?.includes("text/event-stream")) {
                return { succeeded: false, status, firstEventMs };
            }
            const reader = response.body.getReader();
            const decoder = new TextDecoder();
            let pending = "";

            for (;;) {
                const { done, value } = await reader.read();
                pending += decoder.decode(value, { stream: !done });
                let boundary;
                while ((boundary = pending.match(/\r?\n\r?\n/))) {
                    const data = pending.slice(0, boundary.index).split(/\r?\n/)
                        .filter((line) => line.startsWith("data:"))
                        .map((line) => line.slice(5).replace(/^ /, ""))
                        .join("\n");
                    pending = pending.slice(boundary.index + boundary[0].length);
                    if (data.trim().length > 0 && firstEventMs === null) {
                        firstEventMs = performance.now() - start;
                    }
                    text += data;
                }
                if (done) {
                    const succeeded = firstEventMs !== null && text === "Fixed benchmark reply." && pending.length === 0;
                    return { succeeded, status, firstEventMs };
                }
            }
        } catch (error) {
            return { succeeded: false, status, firstEventMs, reason: error.name };
        }
    }, JSON.stringify({ csrfHeader: account.csrfHeader, csrfToken: account.csrfToken, sessionId }));
}

export default async function ({ accounts, startAt }) {
    const account = accounts[vu.idInTest - 1];
    const context = await browser.newContext();
    try {
        await context.addCookies([{ name: "JSESSIONID", value: account.cookie, url: baseUrl + "/", httpOnly: true }]);
        const page = await context.newPage();
        const pageResponse = await page.goto(baseUrl + "/api/auth/session", { waitUntil: "domcontentloaded" });
        if (pageResponse.status() !== 200) throw new Error("Browser session failed for " + account.userId);

        const sessionPrefix = "bench-" + Date.now() + "-" + account.userId + "-";
        for (let index = 0; index < warmupPerVu; index++) {
            const result = await readStream(page, account, sessionPrefix + "warm-" + index);
            if (!result.succeeded) {
                throw new Error("SSE warm-up failed for " + account.userId + " (HTTP " + result.status + ")");
            }
        }
        const delaySeconds = (startAt - Date.now()) / 1000;
        if (delaySeconds > 0) sleep(delaySeconds);

        for (let index = 0; index < requestsPerVu; index++) {
            const result = await readStream(page, account, sessionPrefix + index);
            attempts.add(1);
            errors.add(!result.succeeded);
            if (result.succeeded) {
                firstEvent.add(result.firstEventMs);
            } else {
                console.error("Invalid SSE response for " + account.userId + " (HTTP " + result.status + ")");
            }
        }
    } finally {
        await context.close();
    }
}

export function handleSummary(data) {
    return benchmarkSummary(data, "Chat SSE first event", "chat_sse_requests", "chat_sse_first_event_ms", "chat_sse_error_rate");
}
