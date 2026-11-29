export const trendStats = ["count", "avg", "min", "med", "p(95)", "max"];

export function envInteger(name, defaultValue, minimum) {
    const value = Number(__ENV[name] ?? defaultValue);
    if (!Number.isInteger(value) || value < minimum) {
        throw new Error(name + " must be an integer >= " + minimum);
    }
    return value;
}

export function benchmarkSummary(data, title, attemptsMetric, latencyMetric, errorsMetric) {
    const attempts = data.metrics[attemptsMetric]?.values.count ?? 0;
    const latency = data.metrics[latencyMetric]?.values;
    const errorRate = data.metrics[errorsMetric]?.values.rate;
    const result = {
        stdout: title + "\n"
            + "  attempted requests: " + attempts + "\n"
            + "  successful latency samples: " + (latency?.count ?? 0) + "\n"
            + "  latency P95: " + (latency ? latency["p(95)"].toFixed(2) + " ms" : "n/a") + "\n"
            + "  error rate: " + (errorRate === undefined ? "n/a" : (100 * errorRate).toFixed(2) + "%") + "\n",
    };
    if (__ENV.SUMMARY_PATH) result[__ENV.SUMMARY_PATH] = JSON.stringify(data, null, 2) + "\n";
    return result;
}
