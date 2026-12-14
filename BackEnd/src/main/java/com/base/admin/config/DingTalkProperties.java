package com.base.admin.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "dingtalk")
public class DingTalkProperties {

    /** 未配置企业内部应用时保持 false，邀约会记失败存档，不会假装成功 */
    private boolean enabled = false;

    private String clientId = "";

    private String clientSecret = "";

    /** 企业 CorpId；库表为空时作兜底（免登 JSAPI 必填） */
    private String corpId = "";

    /** 机器人 Stream 入站（单聊日程助手） */
    private Robot robot = new Robot();

    /** 生成发货单专用机器人 */
    private ShipRobot shipRobot = new ShipRobot();

    /** ERP 订单助手专用机器人 */
    private ErpRobot erpRobot = new ErpRobot();

    /**
     * 面试邀约简历上传的企业钉盘 spaceId（强烈建议配置）。
     * 留空则尝试自动选用企业盘 org space；不再回退 APP 空间（APP 授权仅约 1 小时）。
     */
    private String resumeSpaceId = "";

    /**
     * 机器人 ActionCard 打开的 H5 根地址（含部署前缀，无尾斜杠）。
     * 例：https://47.117.113.28/shxby 。留空则尝试从 xby.upload-public-base 去掉 /api 推导。
     */
    private String h5BaseUrl = "";

    /**
     * 王方扬选「本机」时 ActionCard 打开的 H5 根。
     * 例：http://127.0.0.1:3000 。留空则用 h5-base-url，再空则用 http://127.0.0.1:3000。
     */
    private String localH5BaseUrl = "";

    @Data
    public static class Robot {
        /** 是否启动 Stream 长连接；本地可关，生产常驻服务建议开 */
        private boolean streamEnabled = true;
    }

    @Data
    public static class ShipRobot {
        /** 生成发货单机器人的 ClientId / robotCode */
        private String clientId = "dingnx93bzawd1ufgfkk";
        /** 该机器人的 Client Secret，用于 Stream、下载文件和发送发货单 */
        private String clientSecret = "";
    }

    @Data
    public static class ErpRobot {
        /** ERP 订单助手 ClientId / robotCode */
        private String clientId = "dingka8wptf8pbhlahxu";
        /** 该机器人的 Client Secret，用于 Stream 与单聊发文件 */
        private String clientSecret = "";
    }
}
