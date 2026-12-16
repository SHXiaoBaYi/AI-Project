package com.base.admin.robot.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderShipDraftTest {

    private final OrderShipDraftService service = new OrderShipDraftService(
            new OrderTextAiAssist(null, new ObjectMapper()),
            new OrderTextParser(),
            new OrderAddressEngine(),
            new OrderExcelWriter(),
            new OrderShipCompletedImageRenderer(),
            new OrderFileContentParser(new OrderShipSheetParser(), new OrderTextParser()),
            null);

    @Test
    void asksUntilRequiredFieldsArePresentThenShipsWithoutInfoColumn() throws Exception {
        String partial = """
                发件人：张三13800138000
                收件人1：李四13900000000
                地址：福建宁化县中沙镇政府办公1楼
                产品：
                全羊
                """;
        OrderShipDraftService.Result asked = service.accept(new OrderShipDraftService.Draft(), partial, null, false);
        assertFalse(asked.ready());
        String ask = OrderShipDraftService.askText(asked.missing());
        assertTrue(ask.contains("会员"));
        assertTrue(ask.contains("积分到"));
        assertTrue(ask.contains("数量"));

        OrderShipDraftService.Result done = service.accept(asked.draft(), """
                会员 王五 13700000000
                全羊 2件
                """, null, true);
        assertTrue(done.ready(), String.join("、", done.missing()));
        assertTrue(done.png().length > 32);
        String remark = done.draft().getBatch().getLines().get(0).getDisplayInfoRemark();
        assertTrue(remark.contains("三明市"), remark);
        assertTrue(remark.contains("手动收集"), remark);
        assertFalse(workbookText(done.excel()).contains("信息备注"));
        assertFalse(workbookText(done.excel()).contains("手动收集"));
    }

    private static String workbookText(byte[] excel) throws Exception {
        DataFormatter fmt = new DataFormatter();
        StringBuilder sb = new StringBuilder();
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(excel))) {
            Sheet sheet = wb.getSheet("Sheet3");
            if (sheet == null) {
                sheet = wb.getSheetAt(0);
            }
            for (Row row : sheet) {
                if (row == null) {
                    continue;
                }
                for (Cell cell : row) {
                    sb.append(fmt.formatCellValue(cell)).append('\n');
                }
            }
        }
        return sb.toString();
    }
}
