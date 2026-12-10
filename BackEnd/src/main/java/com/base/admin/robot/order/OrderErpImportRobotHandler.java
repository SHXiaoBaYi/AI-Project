package com.base.admin.robot.order;

import com.base.admin.robot.RobotProductRules;
import com.base.admin.robot.RobotReply;
import com.base.admin.robot.RobotSessionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.HashMap;
import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class OrderErpImportRobotHandler {

    private final OrderErpImportService erpImportService;
    private final RobotSessionService sessionService;
    private final OrderInboxService orderInboxService;

    public RobotReply handle(RobotSessionService.Session session, String text, String utteranceType,
                             String conversationType, String conversationId) {
        String t = text == null ? "" : text.trim();
        if ("cancel".equals(utteranceType) || "取消".equals(t) || "算了".equals(t)) {
            sessionService.clear(session.sessionKey());
            return RobotReply.text("已取消导入 ERP。");
        }

        boolean confirm = "confirm".equals(utteranceType) || isConfirm(t);
        if (RobotProductRules.STATE_WAIT_ERP_CONFIRM.equals(session.state())) {
            if (confirm) {
                return doImport(session, conversationId);
            }
            if ("unclear".equals(utteranceType)) {
                return RobotReply.text("请回复「确认导入ERP」继续，或「取消」退出。");
            }
        }
        if (!StringUtils.hasText(conversationId) || !"2".equals(conversationType)) {
            return RobotReply.text("请在下单群内 @我 发送「导入ERP」。");
        }

        try {
            OrderErpImportService.Preview preview = erpImportService.previewForGroup(conversationId);
            if (preview.importable() <= 0) {
                sessionService.clear(session.sessionKey());
                return RobotReply.text("窗口内没有可导入行（地址需 OK/FIXED）。"
                        + "请先 @我 发送「生成发货单」核对，补齐地址后再导入。");
            }
            Map<String, Object> slots = new HashMap<>();
            slots.put("erpPreviewAt", System.currentTimeMillis());
            sessionService.save(session.sessionKey(), RobotProductRules.STATE_WAIT_ERP_CONFIRM,
                    RobotProductRules.INTENT_ORDER_ERP, slots);
            return RobotReply.text(preview.summary());
        } catch (Exception ex) {
            log.warn("erp import preview failed: {}", ex.getMessage(), ex);
            return RobotReply.text("导入预览失败：" + (ex.getMessage() == null ? "请稍后重试" : ex.getMessage()));
        }
    }

    private RobotReply doImport(RobotSessionService.Session session, String conversationId) {
        try {
            OrderErpImportService.Preview preview = erpImportService.previewForGroup(conversationId);
            if (preview.importable() <= 0) {
                sessionService.clear(session.sessionKey());
                return RobotReply.text("没有可导入行，已取消。");
            }
            if (preview.shopId() == null) {
                sessionService.clear(session.sessionKey());
                return RobotReply.text(preview.summary());
            }
            OrderErpImportService.ImportResult result = erpImportService.importBatch(preview.batch());
            if (result.success() > 0) {
                orderInboxService.markSuccess(conversationId,
                        "erp ok=" + result.success() + ",fail=" + result.failed());
            }
            sessionService.clear(session.sessionKey());
            return RobotReply.text(result.summary());
        } catch (Exception ex) {
            log.warn("erp import failed: {}", ex.getMessage(), ex);
            sessionService.clear(session.sessionKey());
            return RobotReply.text("导入 ERP 失败：" + (ex.getMessage() == null ? "请稍后重试" : ex.getMessage()));
        }
    }

    private static boolean isConfirm(String t) {
        String s = t.replaceAll("\\s+", "");
        return s.equals("确认导入ERP") || s.equals("确认导入") || s.equals("确认")
                || s.equals("是") || s.equals("好的") || s.equals("导入");
    }
}
