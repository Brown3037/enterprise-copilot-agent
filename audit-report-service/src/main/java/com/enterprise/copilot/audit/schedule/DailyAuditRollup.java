package com.enterprise.copilot.audit.schedule;

import com.enterprise.copilot.audit.report.DailyReportWriter;
import org.apache.curator.framework.CuratorFramework;
import org.apache.curator.framework.recipes.leader.LeaderLatch;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Clock;
import java.time.LocalDate;

final class DailyAuditRollup {

    private final DailyReportWriter writer;
    private final CuratorFramework zooKeeper;
    private final LeaderLatch leader;
    private final Clock clock;

    DailyAuditRollup(DailyReportWriter writer, CuratorFramework zooKeeper, LeaderLatch leader, Clock clock) {
        this.writer = writer;
        this.zooKeeper = zooKeeper;
        this.leader = leader;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${copilot.audit.scheduler.poll-interval-ms:60000}")
    void refreshPreviousDay() {
        if (!zooKeeper.getZookeeperClient().isConnected() || !leader.hasLeadership()) {
            return;
        }
        // A session can be lost during the write. The report's date key makes a handoff safe to retry.
        writer.refresh(LocalDate.now(clock).minusDays(1));
    }
}
