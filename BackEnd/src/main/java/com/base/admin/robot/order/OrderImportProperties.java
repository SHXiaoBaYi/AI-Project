package com.base.admin.robot.order;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 导单汇总：主动拉群消息等。
 */
@Data
@Component
@ConfigurationProperties(prefix = "robot.order-import")
public class OrderImportProperties {

    /**
     * 是否在导单时主动拉取群聊天记录（默认 true）。
     * 钉钉 Stream 不会推送未 @ 的群消息，须走 DWS/会话读能力。
     */
    private boolean chatPullEnabled = true;

    /**
     * 拉群消息命令：默认 {@code dws}，可写成绝对路径。
     * 实际执行：{@code dws chat message list --group <cid> --time ... --direction newer --page-all ...}
     */
    private String chatPullCommand = "dws";

    /** 可选：传给 dws 的 --profile */
    private String chatPullProfile = "";

    /** 单次拉消息最多翻页数（page-limit） */
    private int chatPullPageLimit = 80;

    /** 拉消息进程超时秒数 */
    private int chatPullTimeoutSeconds = 120;

    /**
     * 企得宝店铺 ID（foonsu.erp.orders.save 必填）。
     * 也可写在 sys_debao_app.shop_id；本配置优先。
     */
    private Long debaoShopId;
}
