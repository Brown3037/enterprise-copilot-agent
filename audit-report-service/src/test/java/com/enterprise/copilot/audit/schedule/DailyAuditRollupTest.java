package com.enterprise.copilot.audit.schedule;

import com.enterprise.copilot.audit.report.DailyReportWriter;
import org.apache.curator.framework.CuratorFramework;
import org.apache.curator.framework.recipes.leader.LeaderLatch;
import org.apache.curator.test.KillSession;
import org.apache.curator.test.TestingServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

class DailyAuditRollupTest {

    @Test
    void leavesCoordinationDisabledByDefault() {
        try (var context = new AnnotationConfigApplicationContext(AuditSchedulerConfiguration.class)) {
            assertThat(context.getBeansOfType(CuratorFramework.class)).isEmpty();
            assertThat(context.getBeansOfType(DailyAuditRollup.class)).isEmpty();
        }
    }

    @Test
    @Timeout(45)
    void electsASingleSchedulerAndHandsOffAfterSessionLoss() throws Exception {
        var primaryWriter = mock(DailyReportWriter.class);
        var standbyWriter = mock(DailyReportWriter.class);
        try (var zooKeeper = new TestingServer(); var primary = startReplica(zooKeeper, primaryWriter)) {
            var primaryLeader = primary.getBean(LeaderLatch.class);
            assertThat(primaryLeader.await(15, TimeUnit.SECONDS)).isTrue();
            verify(primaryWriter, timeout(5_000).atLeastOnce()).refresh(previousDay());

            try (var standby = startReplica(zooKeeper, standbyWriter)) {
                var standbyClient = standby.getBean(CuratorFramework.class);
                var standbyLeader = standby.getBean(LeaderLatch.class);
                assertThat(standbyClient.blockUntilConnected(10, TimeUnit.SECONDS)).isTrue();
                verify(standbyWriter, after(300).never()).refresh(any());

                var primaryClient = primary.getBean(CuratorFramework.class);
                KillSession.kill(primaryClient.getZookeeperClient().getZooKeeper());

                assertThat(standbyLeader.await(15, TimeUnit.SECONDS)).isTrue();
                verify(standbyWriter, timeout(5_000).atLeastOnce()).refresh(previousDay());
                assertThat(primaryLeader.hasLeadership()).isFalse();
                clearInvocations(primaryWriter);
                verify(primaryWriter, after(300).never()).refresh(any());
            }

            assertThat(primaryLeader.await(15, TimeUnit.SECONDS)).isTrue();
            verify(primaryWriter, timeout(5_000).atLeastOnce()).refresh(previousDay());
        }
    }

    private static AnnotationConfigApplicationContext startReplica(TestingServer server, DailyReportWriter writer) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test-scheduler", Map.of(
                "copilot.audit.scheduler.enabled", "true",
                "copilot.audit.scheduler.zookeeper-connect", server.getConnectString(),
                "copilot.audit.scheduler.poll-interval-ms", "75")));
        context.registerBean(DailyReportWriter.class, () -> writer);
        context.register(AuditSchedulerConfiguration.class);
        context.refresh();
        return context;
    }

    private static LocalDate previousDay() {
        return LocalDate.now(ZoneId.of("Asia/Shanghai")).minusDays(1);
    }
}
