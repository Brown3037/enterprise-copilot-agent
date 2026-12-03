import { sleep } from "k6";
import { scenario } from "k6/execution";
import http from "k6/http";
import { Counter, Rate, Trend } from "k6/metrics";
import { benchmarkSummary, envInteger, trendStats } from "./summary.js";

const baseUrl = (__ENV.BASE_URL || "http://127.0.0.1:8080").replace(/\/+$/, "");
const token = __ENV.COPILOT_LANGGRAPH_TOKEN;
if (!token) throw new Error("Set COPILOT_LANGGRAPH_TOKEN to the benchmark application's callback token");

const workload = __ENV.TICKET_WORKLOAD || "independent";
if (!["independent", "hot", "warmup"].includes(workload)) {
    throw new Error("TICKET_WORKLOAD must be independent, hot, or warmup");
}

const batchSize = envInteger("TICKET_BATCH_SIZE", 20, 1);
const batches = envInteger("TICKET_BATCHES", workload === "warmup" ? 5 : 90, 1);
const batchIntervalMs = envInteger("TICKET_BATCH_INTERVAL_MS", 500, 1);
const orderOffset = envInteger("TICKET_ORDER_OFFSET", 0, 0);
const requestCount = batchSize * batches;
const isHot = workload === "hot";
const independentOrderCount = workload === "warmup" ? 200 : 3000;
if (!isHot && orderOffset + requestCount > independentOrderCount) {
    throw new Error(`The ${workload} order range exceeds the ${independentOrderCount} rows in seed-ticket-contention.sql`);
}

const attempts = new Counter("ticket_contention_requests");
const created = new Counter("ticket_contention_created");
const existing = new Counter("ticket_contention_existing");
const duration = new Trend("ticket_contention_duration_ms", true);
const errors = new Rate("ticket_contention_error_rate");
const completedBatches = new Counter("ticket_contention_batches");
const overruns = new Counter("ticket_contention_overrun_batches");

export const options = {
    // Raise both limits so k6 does not serialize a wave on this single host.
    batch: batchSize,
    batchPerHost: batchSize,
    scenarios: {
        ticket_contention: {
            executor: "per-vu-iterations",
            vus: 1,
            iterations: batches,
            maxDuration: `${Math.ceil(batches * batchIntervalMs / 1000) + 60}s`,
        },
    },
    summaryTrendStats: trendStats,
    thresholds: {
        ticket_contention_requests: [`count==${requestCount}`],
        ticket_contention_created: [`count==${isHot ? 1 : requestCount}`],
        ticket_contention_existing: [`count==${isHot ? requestCount - 1 : 0}`],
        ticket_contention_error_rate: ["rate==0"],
        ticket_contention_batches: [`count==${batches}`],
    },
};

const endpoint = baseUrl + "/api/internal/tickets";
const requestParams = {
    // Measure order-level locking and OPEN-ticket deduplication without an Idempotency-Key.
    headers: { Authorization: "Bearer " + token, "Content-Type": "application/json" },
    timeout: "10s",
    redirects: 0,
};

let hotTicketNo;

export default function () {
    const startedAt = Date.now();
    const batchNumber = scenario.iterationInTest;
    const orderPrefix = workload === "warmup" ? "ORD-CONT-WARM-" : "ORD-CONT-";
    const orders = Array.from({ length: batchSize }, (_, index) => {
        const orderNumber = orderOffset + batchNumber * batchSize + index + 1;
        return isHot ? "ORD-CONT-HOT" : orderPrefix + String(orderNumber).padStart(6, "0");
    });
    const responses = http.batch(orders.map(orderNo => ["POST", endpoint, JSON.stringify({
        userId: "U1001", orderNo, ticketType: "REFUND", reason: "Ticket contention benchmark",
    }), requestParams]));

    responses.forEach((response, index) => record(response, orders[index], batchNumber));
    completedBatches.add(1);

    const remainingMs = batchIntervalMs - (Date.now() - startedAt);
    overruns.add(remainingMs < 0 ? 1 : 0);
    if (remainingMs > 0) sleep(remainingMs / 1000);
}

function record(response, orderNo, batchNumber) {
    let body;
    if (response.status === 200) {
        try {
            body = response.json();
        } catch {
            // A body that is not valid JSON is a benchmark failure.
        }
    }
    const outcome = body?.data?.status;
    const ticketNo = body?.data?.ticketNo;
    const expectedOutcome = isHot
        ? outcome === "EXISTING" || (outcome === "CREATED" && batchNumber === 0)
        : outcome === "CREATED";
    let succeeded = response.status === 200 && body?.code === 200 && expectedOutcome
        && typeof ticketNo === "string" && ticketNo.length > 0;
    if (succeeded && isHot) {
        if (hotTicketNo === undefined) hotTicketNo = ticketNo;
        succeeded = ticketNo === hotTicketNo;
    }

    attempts.add(1);
    created.add(succeeded && outcome === "CREATED" ? 1 : 0);
    existing.add(succeeded && outcome === "EXISTING" ? 1 : 0);
    errors.add(!succeeded);
    if (succeeded) {
        duration.add(response.timings.duration);
    } else {
        console.error(`Ticket submission failed for ${orderNo} (HTTP ${response.status}, outcome ${outcome}, ticket ${ticketNo})`);
    }
}

export function handleSummary(data) {
    const result = benchmarkSummary(data, `Ticket contention (${workload})`, "ticket_contention_requests",
        "ticket_contention_duration_ms", "ticket_contention_error_rate");
    const count = name => data.metrics[name]?.values.count ?? 0;
    result.stdout += `  CREATED: ${count("ticket_contention_created")}
  EXISTING: ${count("ticket_contention_existing")}
  completed waves: ${count("ticket_contention_batches")}
  waves over target interval: ${count("ticket_contention_overrun_batches")}
`;
    return result;
}
