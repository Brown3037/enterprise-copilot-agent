[CmdletBinding()]
param(
    [Parameter(Mandatory)] [ValidateRange(1, 65535)] [int] $MySqlPort,
    [string] $MySqlUser = 'root',
    [string] $MySqlExe = 'mysql',
    [string] $K6Exe = 'k6',
    [Uri] $BaseUrl = 'http://127.0.0.1:8080',
    [ValidateRange(2, 50)] [int] $BatchSize = 20,
    [ValidateRange(1, 1500)] [int] $Batches = 90,
    [ValidateRange(100, 10000)] [int] $BatchIntervalMs = 500,
    [string] $OutputDirectory = (Join-Path $PSScriptRoot '../target/ticket-contention')
)

$ErrorActionPreference = 'Stop'
$expectedRequests = $BatchSize * $Batches
if ($expectedRequests -gt 3000) { throw 'The fixture supports at most 3,000 independent orders.' }
if (-not $BaseUrl.IsLoopback -or $BaseUrl.Scheme -notin 'http', 'https' -or $BaseUrl.AbsolutePath -ne '/') {
    throw 'Use a loopback address for the isolated benchmark application.'
}
if (-not $env:COPILOT_LANGGRAPH_TOKEN) { throw 'Set the benchmark application callback token in COPILOT_LANGGRAPH_TOKEN.' }

$reportDirectory = [IO.Path]::GetFullPath($OutputDirectory)
[void](New-Item -ItemType Directory -Force -Path $reportDirectory)
$mysqlArguments = @('--protocol=TCP', '--host=127.0.0.1', "--port=$MySqlPort", "--user=$MySqlUser",
    '--connect-timeout=5', '--default-character-set=utf8mb4', '--batch', '--raw', '--skip-column-names',
    'enterprise_copilot')

function Invoke-BenchmarkSql([string] $Sql) {
    & $MySqlExe @mysqlArguments '--execute' $Sql
    if ($LASTEXITCODE -ne 0) { throw "MySQL command exited with $LASTEXITCODE." }
}

function Read-LockCounters {
    $counters = @{}
    $rows = Invoke-BenchmarkSql @'
SHOW GLOBAL STATUS
WHERE Variable_name IN ('Innodb_row_lock_waits', 'Innodb_row_lock_time', 'Uptime');
'@
    foreach ($row in $rows) {
        $name, $value = $row -split "`t"
        $counters[$name] = [long] $value
    }
    foreach ($name in 'Innodb_row_lock_waits', 'Innodb_row_lock_time', 'Uptime') {
        if (-not $counters.ContainsKey($name)) { throw "MySQL did not report $name." }
    }
    return [ordered] @{
        waits = $counters['Innodb_row_lock_waits']
        waitMs = $counters['Innodb_row_lock_time']
        uptimeSeconds = $counters['Uptime']
    }
}

function Read-TicketCounts([string] $Condition) {
    $row = Invoke-BenchmarkSql @"
SELECT COUNT(*), COUNT(DISTINCT order_no), COALESCE(SUM(status = 'OPEN'), 0),
       COALESCE(MIN(ticket_no), '')
FROM service_ticket WHERE $Condition;
"@
    $tickets, $orders, $open, $firstTicketNo = $row -split "`t"
    return [ordered] @{
        tickets = [long] $tickets
        distinctOrders = [long] $orders
        openTickets = [long] $open
        firstTicketNo = $firstTicketNo
    }
}

function Invoke-TicketWorkload([string] $Workload, [string] $Name, [int] $Waves, [int] $Parallel, [int] $OrderOffset) {
    $summary = Join-Path $reportDirectory "$Name.json"
    $elapsed = [Diagnostics.Stopwatch]::StartNew()
    & $K6Exe run --quiet --no-color --no-usage-report `
        --batch $Parallel --batch-per-host $Parallel --summary-trend-stats 'count,avg,min,med,p(95),max' `
        -e "BASE_URL=$($BaseUrl.AbsoluteUri)" -e "SUMMARY_PATH=$summary" -e "TICKET_WORKLOAD=$Workload" `
        -e "TICKET_BATCHES=$Waves" -e "TICKET_BATCH_SIZE=$Parallel" -e "TICKET_ORDER_OFFSET=$OrderOffset" `
        -e "TICKET_BATCH_INTERVAL_MS=$BatchIntervalMs" (Join-Path $PSScriptRoot 'ticket-contention.js') | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "The $Name k6 workload exited with $LASTEXITCODE." }
    $elapsed.Stop()
    $data = Get-Content -Raw -LiteralPath $summary | ConvertFrom-Json
    $latency = $data.metrics.ticket_contention_duration_ms.values
    if ($null -eq $latency.'p(95)' -or $latency.count -ne ($Waves * $Parallel)) {
        throw "The $Name summary does not contain P95 and the full set of successful samples."
    }
    return [ordered] @{
        durationSeconds = if ($null -ne $data.state.testRunDurationMs) {
            $data.state.testRunDurationMs / 1000.0
        } else { $elapsed.Elapsed.TotalSeconds }
        requests = [int] $data.metrics.ticket_contention_requests.values.count
        created = [int] $data.metrics.ticket_contention_created.values.count
        existing = [int] $data.metrics.ticket_contention_existing.values.count
        p95Ms = [double] $latency.'p(95)'
        errorRate = [double] $data.metrics.ticket_contention_error_rate.values.rate
        batches = [int] $data.metrics.ticket_contention_batches.values.count
        overrunBatches = [int] $data.metrics.ticket_contention_overrun_batches.values.count
    }
}

$preexisting = Read-TicketCounts "order_no LIKE 'ORD-CONT-%'"
if ($preexisting.tickets -ne 0) { throw 'Use a fresh benchmark database without prior ORD-CONT tickets.' }
$seedPath = (Join-Path $PSScriptRoot 'seed-ticket-contention.sql').Replace('\', '/')
Invoke-BenchmarkSql "source $seedPath" | Out-Null

$report = [ordered] @{
    startedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
    batchSize = $BatchSize
    batchesPerWorkload = $Batches
    batchIntervalMs = $BatchIntervalMs
    warmupRequestsBeforeEach = 100
    results = [ordered] @{}
}
foreach ($workload in 'hot', 'independent') {
    $warmOffset = if ($workload -eq 'hot') { 0 } else { 100 }
    [void](Invoke-TicketWorkload 'warmup' "warmup-$workload" 5 20 $warmOffset)
    $before = Read-LockCounters
    $measurement = Invoke-TicketWorkload $workload $workload $Batches $BatchSize 0
    $after = Read-LockCounters
    if ($after.uptimeSeconds -lt $before.uptimeSeconds -or $after.waits -lt $before.waits -or
        $after.waitMs -lt $before.waitMs) {
        throw "MySQL uptime or lock counters moved backwards during $workload."
    }

    $condition = if ($workload -eq 'hot') { "order_no = 'ORD-CONT-HOT'" }
        else { "order_no REGEXP '^ORD-CONT-[0-9]{6}$'" }
    $database = Read-TicketCounts $condition
    $expectedTickets = if ($workload -eq 'hot') { 1 } else { $expectedRequests }
    if ($measurement.requests -ne $expectedRequests -or $measurement.batches -ne $Batches -or
        $measurement.errorRate -ne 0 -or $measurement.created -ne $expectedTickets -or
        $measurement.existing -ne ($expectedRequests - $expectedTickets) -or
        $database.tickets -ne $expectedTickets -or $database.distinctOrders -ne $expectedTickets -or
        $database.openTickets -ne $expectedTickets) {
        throw "The $workload counts did not match: k6 $($measurement | ConvertTo-Json -Compress), database $($database | ConvertTo-Json -Compress)."
    }
    $report.results[$workload] = [ordered] @{
        k6 = $measurement
        database = $database
        beforeLockCounters = $before
        afterLockCounters = $after
        rowLockWaits = $after.waits - $before.waits
        rowLockWaitMs = $after.waitMs - $before.waitMs
    }
}

$report | ConvertTo-Json -Depth 8 | Set-Content -Encoding utf8 -LiteralPath (Join-Path $reportDirectory 'report.json')
$report.results | ConvertTo-Json -Depth 7
