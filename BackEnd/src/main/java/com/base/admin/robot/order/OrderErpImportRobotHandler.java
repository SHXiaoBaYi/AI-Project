package com.base.admin.robot.order;

import com.base.admin.robot.RobotReply;
import com.base.admin.robot.RobotSessionService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 旧「导入企得宝」意图：P0 已关闭自动导入（C3）。
 */
@Component
@RequiredArgsConstructor
public class OrderErpImportRobotHandler {

    private final RobotSessionService sessionService;

    public RobotReply handle(RobotSessionService.Session session, String text, String utteranceType,
                             String conversationType, String conversationId) {
        sessionService.clear(session.sessionKey());
        return RobotReply.text("已关闭自动导入企得宝。请下载 ERP 导入表格后，在企得宝中手工导入。\n"
                + "下单群会在每日 A/B 两个时间段自动推送导入文件；也可在 ERP 订单助手单聊中下载。");
    }
}
