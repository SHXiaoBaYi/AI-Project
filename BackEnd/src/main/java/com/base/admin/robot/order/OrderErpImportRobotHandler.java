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
        if (!StringUtils.hasText(conversationId) || !"2".equals(conversationType)) {
            return RobotReply.text("请在下单群内 @我 发送「已核对发货单」。");
        }

        boolean checked = isChecked(t) || "confirm".equals(utteranceType);
        if (checked) {
            return doImport(session, conversationId);
        }
        if (RobotProductRules.STATE_WAIT_ERP_CONFIRM.equals(session.state()) && "unclear".equals(utteranceType)) {
            return RobotReply.text("发货单核对无误后，请 @我 发送「已核对发货单」。将按 ERP 精品表和冷鲜顺丰表写入企得宝。取消请回复「取消」。");
        }

        try {
            OrderErpImportService.Preview preview = erpImportService.previewForGroup(conversationId);
            if (preview.alreadyImported() || preview.importable() <= 0) {
                sessionService.clear(session.sessionKey());
                return RobotReply.text(preview.summary());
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
            if (preview.alreadyImported() || preview.importable() <= 0) {
                sessionService.clear(session.sessionKey());
                return RobotReply.text(StringUtils.hasText(preview.summary()) ? preview.summary() : "没有可导入行，已取消。");
            }
            if (preview.shopId() == null) {
                sessionService.clear(session.sessionKey());
                return RobotReply.text(preview.summary());
            }
            OrderErpImportService.ImportResult result = erpImportService.importCheckedFiles(conversationId);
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

    static boolean isChecked(String t) {
        String s = t == null ? "" : t.replaceAll("\\s+", "");
        return s.equals("已核对发货单") || s.equals("发货单已核对") || s.equals("核对好了")
                || s.equals("已核对") || s.equals("确认导入ERP") || s.equals("确认导入");
    }
}
