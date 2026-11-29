import http from "k6/http";
import { scenario } from "k6/execution";
import { Counter, Rate, Trend } from "k6/metrics";
import { benchmarkSummary, envInteger, trendStats } from "./summary.js";

const baseUrl = (__ENV.BASE_URL || "http://127.0.0.1:8080").replace(/\/+$/, "");
const token = __ENV.COPILOT_LANGGRAPH_TOKEN;
if (!token) throw new Error("Set COPILOT_LANGGRAPH_TOKEN to the benchmark application's callback token");

const vus = envInteger("TICKET_VUS", 20, 1);
const iterations = envInteger("TICKET_ITERATIONS", 50, 1);
const orderOffset = envInteger("TICKET_ORDER_OFFSET", 50, 0);
if (orderOffset + vus * iterations > 1050) {
    throw new Error("The requested order range exceeds the 1,050 rows in seed-orders.sql");
}

const attempts = new Counter("ticket_create_requests");
const duration = new Trend("ticket_create_duration_ms", true);
const errors = new Rate("ticket_create_error_rate");

export const options = {
    scenarios: {
        create_ticket: { executor: "per-vu-iterations", vus, iterations, maxDuration: "2m" },
    },
    summaryTrendStats: trendStats,
    thresholds: { ticket_create_requests: ["count==" + vus * iterations], ticket_create_error_rate: ["rate==0"] },
};

export default function () {
    const orderNumber = orderOffset + scenario.iterationInTest + 1;
    const orderNo = "ORD-BENCH-" + String(orderNumber).padStart(6, "0");
    const response = http.post(baseUrl + "/api/internal/tickets", JSON.stringify({
        userId: "U1001", orderNo, ticketType: "REFUND", reason: "Benchmark fixture",
    }), {
        headers: { Authorization: "Bearer " + token, "Content-Type": "application/json" },
        timeout: "10s",
        redirects: 0,
    });

    attempts.add(1);
    let outcome;
    if (response.status === 200) {
        try {
            outcome = response.json("data.status");
        } catch {
            outcome = "INVALID_JSON";
        }
    }
    const succeeded = response.status === 200 && outcome === "CREATED";
    errors.add(!succeeded);
    if (succeeded) {
        duration.add(response.timings.duration);
    } else {
        console.error("Ticket creation failed for " + orderNo + " (HTTP " + response.status + ", outcome " + outcome + ")");
    }
}

export function handleSummary(data) {
    return benchmarkSummary(data, "Ticket creation", "ticket_create_requests", "ticket_create_duration_ms", "ticket_create_error_rate");
}
