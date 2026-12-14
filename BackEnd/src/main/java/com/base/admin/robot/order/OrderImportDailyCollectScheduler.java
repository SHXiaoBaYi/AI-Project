package com.base.admin.robot.order;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 旧「按规则 collect_time 每日汇总」已由 {@link OrderPeriodExportScheduler} 按 A/B 时段边界接管。
 * 保留空壳避免其它配置引用报错。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderImportDailyCollectScheduler {
    // 逻辑已迁移到 OrderPeriodExportScheduler
}
