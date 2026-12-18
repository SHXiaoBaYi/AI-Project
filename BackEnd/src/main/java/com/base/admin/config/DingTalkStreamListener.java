package com.base.admin.config;

import com.base.admin.robot.order.OrderCollectedRecallService;
import com.base.admin.robot.order.OrderErpRobotService;
import com.base.admin.robot.order.OrderShipRobotService;
import com.dingtalk.open.app.stream.protocol.event.EventAckStatus;
import com.base.admin.service.DingTalkAppService;
import com.base.admin.service.DingTalkRobotAssistantService;
import com.dingtalk.open.app.api.OpenDingTalkClient;
import com.dingtalk.open.app.api.OpenDingTalkStreamClientBuilder;
import com.dingtalk.open.app.api.callback.DingTalkStreamTopics;
import com.dingtalk.open.app.api.callback.OpenDingTalkCallbackListener;
import com.dingtalk.open.app.api.models.bot.ChatbotMessage;
import com.dingtalk.open.app.api.security.AuthClientCredential;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 钉钉 Stream：主应用（小灵通）+ 发货单机器人 + ERP 订单助手。
 */
@Slf4j
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
@RequiredArgsConstructor
public class DingTalkStreamListener implements ApplicationRunner {

    private final DingTalkProperties dingTalkProperties;
    private final DingTalkAppService dingTalkAppService;
    private final DingTalkRobotAssistantService robotAssistantService;
    private final OrderShipRobotService orderShipRobotService;
    private final OrderErpRobotService orderErpRobotService;
    private final OrderCollectedRecallService orderCollectedRecallService;

    private volatile OpenDingTalkClient client;
    private volatile OpenDingTalkClient shipClient;
    private volatile OpenDingTalkClient erpClient;

    @Override
    public void run(ApplicationArguments args) {
        if (dingTalkProperties.getRobot() == null || !dingTalkProperties.getRobot().isStreamEnabled()) {
            log.info("钉钉机器人 Stream 已关闭（dingtalk.robot.stream-enabled=false）");
            return;
        }
        DingTalkAppService.Credential credential = dingTalkAppService.credential();
        if (credential == null) {
            log.info("钉钉应用未启用或缺少 ClientId/Secret，跳过机器人 Stream 连接");
            return;
        }
        Set<String> started = new HashSet<>();
        try {
            this.client = startStream(credential.clientId(), credential.clientSecret(), credential.clientId());
            started.add(credential.clientId().toLowerCase());
            log.info("钉钉机器人 Stream 已连接（topic={}）robotCode={}",
                    DingTalkStreamTopics.BOT_MESSAGE_TOPIC, credential.clientId());
        } catch (Exception ex) {
            log.error("钉钉机器人 Stream 启动失败: {}", ex.getMessage(), ex);
        }

        DingTalkAppService.Credential ship = orderShipRobotService.credential();
        if (ship == null) {
            log.warn("生成发货单机器人 {} 未配置 Client Secret，无法接入该机器人的消息",
                    orderShipRobotService.robotCode());
        } else if (!started.contains(ship.clientId().toLowerCase())) {
            try {
                this.shipClient = startStream(ship.clientId(), ship.clientSecret(), ship.clientId());
                started.add(ship.clientId().toLowerCase());
                log.info("生成发货单机器人 Stream 已连接 robotCode={}", ship.clientId());
            } catch (Exception ex) {
                log.error("生成发货单机器人 Stream 启动失败: {}", ex.getMessage(), ex);
            }
        }

        DingTalkAppService.Credential erp = orderErpRobotService.credential();
        if (erp == null) {
            log.warn("ERP订单助手 {} 未配置 Client Secret，无法接入该机器人的消息",
                    orderErpRobotService.robotCode());
        } else if (!started.contains(erp.clientId().toLowerCase())) {
            try {
                this.erpClient = startStream(erp.clientId(), erp.clientSecret(), erp.clientId());
                log.info("ERP订单助手 Stream 已连接 robotCode={}", erp.clientId());
            } catch (Exception ex) {
                log.error("ERP订单助手 Stream 启动失败: {}", ex.getMessage(), ex);
            }
        } else if (!StringUtils.hasText(orderErpRobotService.robotCode())) {
            log.warn("ERP订单助手 ClientId 未配置");
        }
    }

    private OpenDingTalkClient startStream(String clientId, String clientSecret, String streamRobotCode)
            throws Exception {
        OpenDingTalkClient streamClient = OpenDingTalkStreamClientBuilder.custom()
                .credential(new AuthClientCredential(clientId, clientSecret))
                .registerAllEventListener(event -> {
                    try {
                        String type = event.getEventType() == null ? "" : event.getEventType();
                        Object data = event.getData();
                        String json = data == null ? "" : data.toString();
                        if (OrderCollectedRecallService.eventLooksLikeRecall(type, json)) {
                            int rows = orderCollectedRecallService.withdrawEvent(type, json);
                            log.info("dingtalk recall event type={} withdrawn={}", type, rows);
                        } else if (StringUtils.hasText(type)) {
                            log.info("dingtalk event type={}", type);
                        }
                    } catch (Exception ex) {
                        log.warn("dingtalk recall event failed: {}", ex.getMessage());
                    }
                    return EventAckStatus.SUCCESS;
                })
                .registerCallbackListener(
                        DingTalkStreamTopics.BOT_MESSAGE_TOPIC,
                        (OpenDingTalkCallbackListener<ChatbotMessage, Map<String, Object>>) message -> {
                            try {
                                robotAssistantService.handleBotMessage(message, streamRobotCode);
                            } catch (Exception ex) {
                                log.warn("钉钉机器人消息处理异常: {}", ex.getMessage(), ex);
                            }
                            return new HashMap<>();
                        })
                .build();
        streamClient.start();
        return streamClient;
    }

    @PreDestroy
    public void stop() {
        stopOne(this.client);
        stopOne(this.shipClient);
        stopOne(this.erpClient);
    }

    private void stopOne(OpenDingTalkClient c) {
        if (c == null) {
            return;
        }
        try {
            c.stop();
            log.info("钉钉机器人 Stream 已断开");
        } catch (Exception ex) {
            log.warn("钉钉机器人 Stream 断开异常: {}", ex.getMessage());
        }
    }
}
