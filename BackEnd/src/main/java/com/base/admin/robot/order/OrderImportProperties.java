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
     * 拉群消息命令：{@code auto}（默认）会探测常见路径；也可写绝对路径。
     * Windows 常见：{@code %USERPROFILE%\.qwenworkcn\bin\ext\dws-core-windows-amd64.exe}
     * ECS 建议：{@code /opt/xby-admin/bin/dws}
     */
    private String chatPullCommand = "auto";

    /**
     * dws 使用的 HOME（读取 {@code ~/.dws} 登录态）。
     * systemd 下可显式设为存放 token 的用户家目录，例如 {@code /root}。
     */
    private String chatPullHome = "";

    /** 可选：传给 dws 的 --profile */
    private String chatPullProfile = "";

    /** 单次拉消息最多翻页数（page-limit） */
    private int chatPullPageLimit = 80;

    /** 拉消息进程超时秒数 */
    private int chatPullTimeoutSeconds = 120;

    /**
     * 企得宝店铺 ID（foonsu.erp.orders.save 必填）。
     * 也可写在 sys_debao_app.shop_id；本配置优先。都未配置时，从店铺查询接口取一家启用店铺。
     */
    private Long debaoShopId;

    /**
     * 读取群文件的操作人 unionId。须为群成员。为空时使用已绑定员工的 unionId。
     */
    private String groupFileOperatorUnionId = "";
}
