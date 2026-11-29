package com.enterprise.copilot.controller;

import com.enterprise.copilot.common.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/health")
@RequiredArgsConstructor
public class HealthController {
    private final JdbcTemplate jdbc;
    private final StringRedisTemplate redisTemplate;

    @GetMapping("/check")
    public Result<Map<String, String>> checkInfrastructure() {
        Integer mysqlStatus = jdbc.queryForObject("SELECT 1", Integer.class);
        String redisStatus = redisTemplate.execute((RedisCallback<String>) connection -> connection.commands().ping());
        if (!Integer.valueOf(1).equals(mysqlStatus) || !"PONG".equals(redisStatus)) {
            throw new IllegalStateException("健康检查未收到 MySQL 或 Redis 的预期响应");
        }

        return Result.success(Map.of("service", "UP", "mysqlStatus", "OK", "redisStatus", "OK"));
    }
}
