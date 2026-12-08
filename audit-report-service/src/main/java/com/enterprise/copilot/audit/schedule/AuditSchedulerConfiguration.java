package com.enterprise.copilot.audit.schedule;

import com.enterprise.copilot.audit.report.DailyReportWriter;
import org.apache.curator.framework.CuratorFramework;
import org.apache.curator.framework.CuratorFrameworkFactory;
import org.apache.curator.framework.recipes.leader.LeaderLatch;
import org.apache.curator.framework.recipes.leader.LeaderLatchListener;
import org.apache.curator.retry.ExponentialBackoffRetry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.util.Assert;

import java.time.Clock;
import java.time.ZoneId;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(prefix = "copilot.audit.scheduler", name = "enabled", havingValue = "true")
class AuditSchedulerConfiguration {

    private static final Logger log = LoggerFactory.getLogger(AuditSchedulerConfiguration.class);

    @Bean(initMethod = "start", destroyMethod = "close")
    CuratorFramework auditZooKeeperClient(
            @Value("${copilot.audit.scheduler.zookeeper-connect:}") String connectString) {
        Assert.hasText(connectString, "copilot.audit.scheduler.zookeeper-connect is required when scheduling is enabled");
        return CuratorFrameworkFactory.builder()
                .connectString(connectString)
                .sessionTimeoutMs(10_000)
                .connectionTimeoutMs(5_000)
                .retryPolicy(new ExponentialBackoffRetry(500, 5))
                .build();
    }

    @Bean(initMethod = "start", destroyMethod = "close")
    LeaderLatch auditReportLeader(CuratorFramework auditZooKeeperClient,
                                  @Value("${copilot.audit.scheduler.leader-path:/copilot/audit/daily-report}") String path) {
        var leader = new LeaderLatch(auditZooKeeperClient, path);
        leader.addListener(new LeaderLatchListener() {
            @Override
            public void isLeader() {
                log.info("Acquired audit report leadership on {}", path);
            }

            @Override
            public void notLeader() {
                log.info("Lost audit report leadership on {}", path);
            }
        });
        return leader;
    }

    @Bean
    DailyAuditRollup dailyAuditRollup(DailyReportWriter writer, CuratorFramework auditZooKeeperClient,
                                     LeaderLatch auditReportLeader) {
        return new DailyAuditRollup(writer, auditZooKeeperClient, auditReportLeader,
                Clock.system(ZoneId.of("Asia/Shanghai")));
    }
}
