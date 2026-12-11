package com.base.admin.robot.order;

import com.base.admin.robot.RobotReply;
import com.base.admin.robot.RobotSessionService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class OrderErpImportRobotHandler {

    private final RobotSessionService sessionService;

    public RobotReply handle(RobotSessionService.Session session, String text, String utteranceType,
                             String conversationType, String conversationId) {
        String t = text == null ? "" : text.trim();
        if ("cancel".equals(utteranceType) || "取消".equals(t) || "算了".equals(t)) {
            sessionService.clear(session.sessionKey());
            return RobotReply.text("已取消导入 ERP。");
        }
        sessionService.clear(session.sessionKey());
        return RobotReply.text("群内不导入 ERP。请使用生成的 ERP-精品门店订单导入表格.xls 或 ERP-冷鲜顺丰导入表格.xls。");
    }
}
