package com.base.admin.robot.order;

import com.base.admin.service.DebaoPopClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderShipDraftTest {

    private final OrderShipDraftService service = new OrderShipDraftService(
            new OrderTextAiAssist(null, new ObjectMapper()),
            new OrderTextParser(),
            new OrderAddressEngine(new TestAddressAi()),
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
        assertTrue(ask.contains("数量"), ask);
        assertFalse(ask.contains("营业员"), ask);
        assertTrue(ask.contains("终止收集"), ask);

        OrderShipDraftService.Result done = service.accept(asked.draft(), """
                会员 王五 13700000000
                全羊 2件
                营业员 小雪
                """, null, true);
        assertTrue(done.ready(), String.join("、", done.missing()));
        assertTrue(service.readyRetailOrder(done.draft(), "营业员 小雪", null, true));
        assertTrue(done.copyText().contains("收件人"), done.copyText());
        assertTrue(done.png().length > 32);
        String remark = done.draft().getBatch().getLines().get(0).getDisplayInfoRemark();
        assertTrue(remark.contains("三明市"), remark);
        assertFalse(remark.contains("手动收集"), remark);
        assertFalse(remark.contains("王五"), remark);
        assertFalse(remark.contains("小雪"), remark);
        String head = done.draft().getBatch().getDisplayCollected();
        assertTrue(head.contains("积分到 王五 13700000000"), head);
        assertTrue(head.contains("营业员 小雪"), head);
        assertFalse(head.contains("手动收集"), head);
        assertEquals("小雪", done.draft().getBatch().getSalesperson());
        assertEquals("小雪", done.draft().getBatch().getLines().get(0).getSalesperson());
        assertTrue(done.copyText().contains("营业员：小雪"), done.copyText());
        String sheet = workbookText(done.excel());
        assertFalse(sheet.contains("信息备注"));
        assertFalse(sheet.contains("手动收集"));
        assertTrue(sheet.contains("营业员：小雪"), sheet);
    }

    @Test
    void missingDistrictIsFilledByRulesAndMarkedOnTheSheetImage() throws Exception {
        String text = """
                发件人：张三13800138000
                收件人1：李四13900000000
                地址：浙江省杭州市文三路100号
                产品：
                全羊 1件
                积分到：王五13700000000
                营业员：小雪
                """;
        OrderShipDraftService.Result done = service.accept(new OrderShipDraftService.Draft(), text, null, false);
        String ask = OrderShipDraftService.askText(done.missing());
        assertFalse(ask.contains("区/县"), ask);
        assertTrue(done.ready(), ask);
        OrderLine line = done.draft().getBatch().getLines().get(0);
        assertTrue(line.getFullAddress().contains("杭州市西湖区"), line.getFullAddress());
        assertTrue(line.getFullAddress().contains("文三路100号"), line.getFullAddress());
    }

    @Test
    void missingDoorDoesNotBlockAndCountyFillsProvince() throws Exception {
        String text = """
                发件人：张三13800138000
                收件人1：鲁非13900000000
                地址：浙江省杭州市西湖区文三路
                产品：
                全羊 1件
                积分到：张三13800138000
                营业员：小雪
                """;
        OrderShipDraftService.Result done = service.accept(new OrderShipDraftService.Draft(), text, null, false);
        assertTrue(done.ready(), OrderShipDraftService.askText(done.missing()));
        assertFalse(OrderShipDraftService.askText(done.missing()).contains("门牌"));
        OrderLine road = done.draft().getBatch().getLines().get(0);
        assertTrue(road.importable(), road.getAddressNote());
        assertTrue(road.getFullAddress().contains("文三路"), road.getFullAddress());
        assertFalse(road.getDisplayInfoRemark().contains("门牌"), road.getDisplayInfoRemark());

        String countyOnly = """
                发件人：张三13800138000
                收件人1：潘女士13900000001
                地址：萧山区瓜沥镇党山路182号
                产品：
                全羊 1件
                积分到：张三13800138000
                营业员：小雪
                """;
        OrderShipDraftService.Result filled = service.accept(new OrderShipDraftService.Draft(), countyOnly, null, false);
        assertTrue(filled.ready(), OrderShipDraftService.askText(filled.missing()));
        OrderLine line = filled.draft().getBatch().getLines().get(0);
        assertEquals("浙江省", line.getProvince());
        assertEquals("杭州市", line.getCity());
        assertEquals("萧山区", line.getDistrict());
        assertFalse(OrderShipDraftService.askText(filled.missing()).contains("省"));
    }

    @Test
    void bigCustomerListSharesSenderAndProductAndDoesNotMentionAi() throws Exception {
        String list = """
                文件名：订羊.docx
                1、浙江省宁波市鄞州区钟公庙街道美邸园小区1-2006
                莫磊13900000001 1只
                2、浙江省杭州市西湖区文三路100号
                吴航13900000002 2只
                """;
        OrderShipDraftService.Result asked = service.accept(new OrderShipDraftService.Draft(), list, null, false);
        assertFalse(asked.ready());
        String ask = OrderShipDraftService.askText(asked.missing());
        assertTrue(ask.contains("发货人"), ask);
        assertFalse(ask.contains("会员积分到哪里"), ask);
        assertFalse(ask.contains("营业员"), ask);
        assertTrue(ask.contains("终止收集"), ask);
        assertTrue(ask.startsWith("该笔订单缺少"));
        assertFalse(ask.contains("还不完整"));
        assertFalse(ask.contains("AI"));
        assertFalse(ask.contains("莫磊的"), ask);
        OrderLine first = asked.draft().getBatch().getLines().get(0);
        assertEquals("羊肉", first.getProductName());
        assertEquals("莫磊", first.getReceiverName());
        assertTrue(first.getFullAddress().contains("浙江省"));
        assertFalse(first.getAddressNote() != null && first.getAddressNote().contains("AI"));

        OrderShipDraftService.Result done = service.accept(asked.draft(),
                "发货人 王利 17200000000\n会员 王利 17200000000\n销售 小雪", null, true);
        assertTrue(done.ready(), String.join("、", done.missing()));
        assertEquals("王利", done.draft().getBatch().getLines().get(1).getSenderName());
        assertEquals("小雪", done.draft().getBatch().getSalesperson());
        assertEquals("小雪", done.draft().getBatch().getLines().get(0).getSalesperson());
        assertEquals("小雪", done.draft().getBatch().getLines().get(1).getSalesperson());
        assertTrue(done.copyText().contains("营业员：小雪"), done.copyText());
        assertTrue(done.draft().getBatch().getDisplayCollected().contains("营业员 小雪"));
        assertFalse(done.draft().getBatch().getLines().get(0).getDisplayInfoRemark().contains("小雪"));
        String sheet = workbookText(done.excel());
        assertFalse(sheet.contains("信息备注"));
        assertTrue(sheet.contains("营业员：小雪"), sheet);
    }

    @Test
    void sharedSheetProductStaysUnlessRowMarksAnother() throws Exception {
        byte[] sheet;
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet rows = wb.createSheet();
            Row title = rows.createRow(0);
            title.createCell(0).setCellValue("寄件人");
            title.createCell(1).setCellValue("王利17200000000");
            Row header = rows.createRow(1);
            header.createCell(0).setCellValue("收件人");
            header.createCell(1).setCellValue("地址");
            header.createCell(2).setCellValue("联系电话");
            header.createCell(3).setCellValue("主礼品份数");
            header.createCell(4).setCellValue("牛羊肉");
            Row a = rows.createRow(2);
            a.createCell(0).setCellValue("张三");
            a.createCell(1).setCellValue("北京市大兴区亦庄富源里5号楼4单元301");
            a.createCell(2).setCellValue("18600000001");
            a.createCell(3).setCellValue(1);
            Row b = rows.createRow(3);
            b.createCell(0).setCellValue("李四");
            b.createCell(1).setCellValue("北京市东城区幸福家园10号楼3单元70");
            b.createCell(2).setCellValue("13400000002");
            b.createCell(3).setCellValue(1);
            b.createCell(4).setCellValue("礼盒");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            wb.write(out);
            sheet = out.toByteArray();
        }
        OrderShipDraftService.Result result = service.accept(new OrderShipDraftService.Draft(),
                "文件名：牛羊肉清单.xlsx", sheet, false);
        assertEquals(2, result.draft().getBatch().getLines().size());
        assertEquals("王利", result.draft().getBatch().getLines().get(0).getSenderName());
        assertEquals("17200000000", result.draft().getBatch().getLines().get(0).getSenderMobile());
        assertEquals("牛羊肉", result.draft().getBatch().getLines().get(0).getProductName());
        assertEquals("礼盒", result.draft().getBatch().getLines().get(1).getProductName());
        assertTrue(result.missing().contains("会员（积分到）"));
        assertTrue(result.missing().contains("营业员"));
        assertFalse(OrderShipDraftService.askText(result.missing()).contains("AI"));
    }

    @Test
    void shorthandProductReplyFillsEverySharedRow() throws Exception {
        String list = """
                文件名：地址.xls
                张三 浙江省杭州市西湖区文三路100号 13900000001
                李四 浙江省宁波市鄞州区钟公庙街道美邸园1-2006 13900000002
                """;
        OrderShipDraftService.Result asked = service.accept(new OrderShipDraftService.Draft(), list, null, false);
        assertTrue(asked.missing().contains("商品名称"));
        OrderShipDraftService.Result filled = service.accept(asked.draft(), "全羊", null, true);
        assertEquals("全羊", filled.draft().getBatch().getLines().get(0).getProductName());
        assertEquals("全羊", filled.draft().getBatch().getLines().get(1).getProductName());
        assertTrue(filled.draft().getBatch().getLines().get(0).isAutoQuantity());
        assertTrue(filled.draft().getBatch().getLines().get(0).getDisplayInfoRemark().contains("数量按1"));
    }

    @Test
    void sameLineSenderAndMemberDoNotGlueIntoSenderName() throws Exception {
        String partial = """
                收件人1：李四13900000000
                地址：浙江省杭州市西湖区文三路100号
                产品：
                全羊 1件
                """;
        OrderShipDraftService.Result asked = service.accept(new OrderShipDraftService.Draft(), partial, null, false);
        assertFalse(asked.ready());
        OrderShipDraftService.Result done = service.accept(asked.draft(),
                "发货人 张三 13800138000 积分到 张三 13800138000 营业员 小雪", null, true);
        assertTrue(done.ready(), OrderShipDraftService.askText(done.missing()));
        OrderLine line = done.draft().getBatch().getLines().get(0);
        assertEquals("张三", line.getSenderName());
        assertEquals("13800138000", line.getSenderMobile());
        assertEquals("张三", done.draft().getBatch().getMemberName());
        assertEquals("13800138000", done.draft().getBatch().getMemberMobile());
        assertEquals("小雪", done.draft().getBatch().getSalesperson());
        assertEquals("小雪", line.getSalesperson());
        String sheet = workbookText(done.excel());
        assertFalse(sheet.contains("积分到"), sheet);
        assertTrue(sheet.contains("张三"), sheet);
    }

    @Test
    void completeRetailOrderReturnsPasteableText() throws Exception {
        String text = """
                发件人：杨继军13970080919
                收件人2：里斯17770089897
                地址：江西省-南昌市-紫金城9幢1单元903室
                产品：
                冰碴全羊 1件

                款已付：16:18/16：19
                积分到：13970080919
                营业员：小雪
                """;
        OrderShipDraftService.Result done = service.accept(new OrderShipDraftService.Draft(), text, null, false);
        assertTrue(done.ready(), OrderShipDraftService.askText(done.missing()));
        String copy = done.copyText();
        assertTrue(copy.contains("发件人：杨继军13970080919"), copy);
        assertTrue(copy.contains("收件人1：里斯17770089897"), copy);
        assertTrue(copy.contains("江西省南昌市东湖区"), copy);
        assertTrue(copy.contains("东湖区"), copy);
        assertTrue(copy.contains("冰碴全羊 1件"), copy);
        assertTrue(copy.contains("款已付：16:18/16：19"), copy);
        assertTrue(copy.contains("积分到：13970080919"), copy);
        assertTrue(copy.contains("营业员：小雪"), copy);
        assertEquals("小雪", done.draft().getBatch().getLines().get(0).getSalesperson());
        String reply = OrderShipDraftService.retailReply(copy);
        assertTrue(reply.startsWith("发件人："));
        assertTrue(reply.contains("可直接复制以上内容到下单群。并@小灵通"));
        assertTrue(service.readyRetailOrder(text, null, false));
        assertFalse(service.readyRetailOrder(text, null, true));
        assertFalse(service.opensNewDraft("发货人 张三 13800138000 积分到 张三 13800138000", null));
        assertFalse(service.opensNewDraft("营业员 小雪", null));
        assertFalse(service.opensNewDraft("销售 小雪", null));
        assertTrue(service.opensNewDraft(text, null));
    }

    @Test
    void retailKeepsPickupStorageAndPaymentWhileFillingAddress() throws Exception {
        String text = """
                发件人：杨继军13970080919
                收件人：里斯17770089897
                地址：江西省-南昌市-紫金城9幢1单元903室
                产品：
                冰碴全羊 1件
                提货：杨继军13970080919；剩余2件
                寄存：门店2件
                扣卡：会员卡8866
                对公支付：已付
                现金：200
                积分到：13970080919
                营业员：小雪
                """;
        OrderShipDraftService.Result done = service.accept(new OrderShipDraftService.Draft(), text, null, false);
        assertTrue(done.ready(), OrderShipDraftService.askText(done.missing()));
        assertEquals(1, done.draft().getBatch().getLines().size());
        assertEquals("冰碴全羊", done.draft().getBatch().getLines().get(0).getProductName());
        String copy = done.copyText();
        assertTrue(copy.contains("东湖区"), copy);
        assertTrue(copy.contains("提货：杨继军13970080919；剩余2件"), copy);
        assertTrue(copy.contains("寄存：门店2件"), copy);
        assertTrue(copy.contains("扣卡：会员卡8866"), copy);
        assertTrue(copy.contains("对公支付：已付"), copy);
        assertTrue(copy.contains("现金：200"), copy);
        assertEquals(copy.indexOf("积分到"), copy.lastIndexOf("积分到"), copy);
        assertFalse(copy.contains("该笔订单缺少"), copy);

        String withoutOptional = """
                发件人：杨继军13970080919
                收件人：里斯17770089897
                地址：江西省-南昌市-紫金城9幢1单元903室
                产品：
                冰碴全羊
                营业员：小雪
                """;
        OrderShipDraftService.Result asked = service.accept(new OrderShipDraftService.Draft(), withoutOptional, null, false);
        String ask = OrderShipDraftService.askText(asked.missing());
        assertTrue(ask.contains("数量"), ask);
        assertFalse(ask.contains("提货"), ask);
        assertFalse(ask.contains("寄存"), ask);
        assertFalse(ask.contains("扣卡"), ask);
        assertFalse(ask.contains("对公"), ask);
        assertFalse(ask.contains("现金"), ask);
        assertFalse(ask.contains("积分"), ask);
    }

    @Test
    void retailReturnsOriginalLinesOutsideTheCollectedFields() throws Exception {
        String text = """
                发件人：杨继军13970080919
                收件人：里斯17770089897
                地址：江西省-南昌市-紫金城9幢1单元903室
                产品：
                冰碴全羊1件
                请放门卫，不要打电话
                门禁密码：2580
                提货：杨继军13970080919；剩余2件
                营业员：小雪
                """;
        OrderShipDraftService.Result done = service.accept(new OrderShipDraftService.Draft(), text, null, false);
        assertTrue(done.ready(), OrderShipDraftService.askText(done.missing()));
        assertEquals(1, done.draft().getBatch().getLines().size());
        assertEquals("冰碴全羊", done.draft().getBatch().getLines().get(0).getProductName());
        String copy = done.copyText();
        assertTrue(copy.contains("东湖区"), copy);
        assertTrue(copy.contains("冰碴全羊 1件"), copy);
        assertFalse(copy.contains("冰碴全羊1件"), copy);
        assertTrue(copy.contains("请放门卫，不要打电话"), copy);
        assertTrue(copy.contains("门禁密码：2580"), copy);
        assertTrue(copy.contains("提货：杨继军13970080919；剩余2件"), copy);
        assertFalse(OrderShipDraftService.askText(done.missing()).contains("门禁"), copy);
        int door = copy.indexOf("请放门卫，不要打电话");
        int code = copy.indexOf("门禁密码：2580");
        int pickup = copy.indexOf("提货：");
        assertTrue(door < code && code < pickup, copy);

        OrderLine replaced = done.draft().getBatch().getLines().get(0);
        replaced.setOriginalProductName("冰碴全羊");
        replaced.setProductName("冰碴驹俐全羊");
        done.draft().getBatch().getKeptNotes().add("冰碴全羊1件");
        OrderRetailExtras.dropRecognizedProducts(done.draft().getBatch());
        String afterReplace = OrderImportService.formatCopyText(done.draft().getBatch());
        assertTrue(afterReplace.contains("冰碴驹俐全羊 1件"), afterReplace);
        assertFalse(afterReplace.contains("冰碴全羊"), afterReplace);
        assertTrue(afterReplace.contains("请放门卫，不要打电话"), afterReplace);
    }

    @Test
    void sheepLegPureMeatIsCollectedAsPremiumLegMeat() throws Exception {
        String pure = """
                发件人：杨继军13970080919
                收件人：里斯17770089897
                地址：江西省-南昌市-紫金城9幢1单元903室
                产品：小羯羊羊腿纯肉 1件
                营业员：小雪
                """;
        OrderShipDraftService.Result pureDone = service.accept(new OrderShipDraftService.Draft(), pure, null, false);
        assertTrue(pureDone.ready(), OrderShipDraftService.askText(pureDone.missing()));
        assertEquals("小羯羊精品羊腿肉", pureDone.draft().getBatch().getLines().get(0).getProductName());
        assertTrue(pureDone.copyText().contains("小羯羊精品羊腿肉"), pureDone.copyText());
        assertFalse(pureDone.copyText().contains("小羯羊羊腿纯肉"), pureDone.copyText());

        String meat = """
                发件人：杨继军13970080919
                收件人：里斯17770089897
                地址：江西省-南昌市-紫金城9幢1单元903室
                产品：小羯羊精品羊腿肉 1件
                营业员：小雪
                """;
        OrderShipDraftService.Result meatDone = service.accept(new OrderShipDraftService.Draft(), meat, null, false);
        assertEquals("小羯羊精品羊腿肉", meatDone.draft().getBatch().getLines().get(0).getProductName());
        assertTrue(meatDone.copyText().contains("小羯羊精品羊腿肉 1件"), meatDone.copyText());

        String other = """
                发件人：杨继军13970080919
                收件人：里斯17770089897
                地址：江西省-南昌市-紫金城9幢1单元903室
                产品：小羯羊精品羊腿 1件
                营业员：小雪
                """;
        OrderShipDraftService.Result otherDone = service.accept(new OrderShipDraftService.Draft(), other, null, false);
        assertEquals("小羯羊精品羊腿", otherDone.draft().getBatch().getLines().get(0).getProductName());
    }

    @Test
    void retailUsesCompletedProductAndAddressWithoutEchoingThem() throws Exception {
        String text = """
                发件人：杨继军13970080919
                收件人：里斯17770089897
                地址：江西省-南昌市-紫金城9幢1单元903室
                紫金城9幢1单元903室
                产品：
                冰碴全羊1件。
                请放门卫，不要打电话
                门禁密码：2580
                提货：杨继军13970080919；剩余2件
                营业员：小雪
                """;
        OrderShipDraftService.Result done = service.accept(new OrderShipDraftService.Draft(), text, null, false);
        assertTrue(done.ready(), OrderShipDraftService.askText(done.missing()));
        OrderLine line = done.draft().getBatch().getLines().get(0);
        assertEquals("冰碴全羊", line.getProductName());
        assertTrue(line.getFullAddress().contains("东湖区"), line.getFullAddress());
        String copy = done.copyText();
        assertTrue(copy.contains("东湖区"), copy);
        assertTrue(copy.contains("冰碴全羊 1件"), copy);
        assertFalse(copy.contains("冰碴全羊1件"), copy);
        assertEquals(1, countOf(copy, "紫金城9幢1单元903室"), copy);
        assertTrue(copy.contains("请放门卫，不要打电话"), copy);
        assertTrue(copy.contains("门禁密码：2580"), copy);
        assertTrue(copy.contains("提货：杨继军13970080919；剩余2件"), copy);
        assertEquals(copy.indexOf("积分到"), copy.lastIndexOf("积分到"), copy);
        assertTrue(copy.contains("营业员：小雪"), copy);

        line.setOriginalProductName("冰碴全羊");
        line.setProductName("冰碴驹俐全羊");
        line.setRemark("请放门卫，不要打电话");
        done.draft().getBatch().getKeptNotes().add("冰碴全羊1件。");
        done.draft().getBatch().getKeptNotes().add("产品：冰碴全羊×1");
        done.draft().getBatch().getKeptNotes().add("紫金城9幢1单元903室");
        OrderRetailExtras.dropConsumed(done.draft().getBatch());
        String replaced = OrderImportService.formatCopyText(done.draft().getBatch());
        assertTrue(replaced.contains("冰碴驹俐全羊 1件"), replaced);
        assertFalse(replaced.contains("冰碴全羊"), replaced);
        assertEquals(1, countOf(replaced, "请放门卫，不要打电话"), replaced);
        assertFalse(replaced.contains("备注：请放门卫"), replaced);
        assertEquals(1, countOf(replaced, "紫金城9幢1单元903室"), replaced);
        assertTrue(replaced.contains("门禁密码：2580"), replaced);
    }

    @Test
    void recognizedMemberLineIsNotEchoed() throws Exception {
        String text = """
                发件人：杨继军13970080919
                收件人：里斯17770089897
                地址：江西省-南昌市-紫金城9幢1单元903室
                产品：
                冰碴全羊 1件
                会员积分：徐中华13382276068
                请放门卫，不要打电话
                门禁密码：2580
                营业员：小雪
                """;
        OrderShipDraftService.Result done = service.accept(new OrderShipDraftService.Draft(), text, null, false);
        assertTrue(done.ready(), OrderShipDraftService.askText(done.missing()));
        assertEquals("徐中华", done.draft().getBatch().getMemberName());
        assertEquals("13382276068", done.draft().getBatch().getMemberMobile());
        String copy = done.copyText();
        assertTrue(copy.contains("积分到：徐中华13382276068"), copy);
        assertEquals(1, countOf(copy, "徐中华"), copy);
        assertEquals(1, countOf(copy, "13382276068"), copy);
        assertFalse(copy.contains("会员积分"), copy);
        assertTrue(copy.contains("请放门卫，不要打电话"), copy);
        assertTrue(copy.contains("门禁密码：2580"), copy);

        done.draft().getBatch().getKeptNotes().add("客户编号：徐中华13382276068");
        done.draft().getBatch().getKeptNotes().add("门禁密码：2580");
        OrderRetailExtras.dropConsumed(done.draft().getBatch());
        String after = OrderImportService.formatCopyText(done.draft().getBatch());
        assertFalse(after.contains("客户编号"), after);
        assertFalse(after.contains("会员积分"), after);
        assertEquals(1, countOf(after, "徐中华"), after);
        assertTrue(after.contains("门禁密码：2580"), after);
        assertTrue(after.contains("请放门卫，不要打电话"), after);
    }

    @Test
    void payLineAndMemberLabelsStayAsWritten() throws Exception {
        String text = """
                发件人：杨继军13970080919
                收件人：里斯17770089897
                地址：江西省-南昌市-紫金城9幢1单元903室
                产品：
                冰碴全羊 1件
                款已付 16:40:11
                新办会员：韦女士15309911525
                请放门卫，不要打电话
                营业员：小雪
                """;
        OrderShipDraftService.Result done = service.accept(new OrderShipDraftService.Draft(), text, null, false);
        assertTrue(done.ready(), OrderShipDraftService.askText(done.missing()));
        assertEquals("16:40:11", done.draft().getBatch().getPayTime());
        assertEquals("韦女士", done.draft().getBatch().getMemberName());
        assertEquals("15309911525", done.draft().getBatch().getMemberMobile());
        String copy = done.copyText();
        assertTrue(copy.contains("款已付 16:40:11"), copy);
        assertEquals(1, countOf(copy, "款已付"), copy);
        assertTrue(copy.contains("新办会员：韦女士15309911525"), copy);
        assertFalse(copy.contains("积分到"), copy);
        assertTrue(copy.contains("请放门卫，不要打电话"), copy);

        String points = """
                发件人：杨继军13970080919
                收件人：里斯17770089897
                地址：江西省-南昌市-紫金城9幢1单元903室
                产品：
                冰碴全羊 1件
                积分：韩新刚15578870101
                营业员：小雪
                """;
        OrderShipDraftService.Result pointsDone = service.accept(new OrderShipDraftService.Draft(), points, null, false);
        assertTrue(pointsDone.ready(), OrderShipDraftService.askText(pointsDone.missing()));
        assertEquals("韩新刚", pointsDone.draft().getBatch().getMemberName());
        assertEquals("15578870101", pointsDone.draft().getBatch().getMemberMobile());
        String pointsCopy = pointsDone.copyText();
        assertTrue(pointsCopy.contains("积分：韩新刚15578870101"), pointsCopy);
        assertFalse(pointsCopy.contains("积分到"), pointsCopy);

        String slash = """
                发件人：杨继军13970080919
                收件人：里斯17770089897
                地址：江西省-南昌市-紫金城9幢1单元903室
                产品：
                冰碴全羊 1件
                新办会员/积分：徐中华13382276068
                营业员：小雪
                """;
        OrderShipDraftService.Result slashDone = service.accept(new OrderShipDraftService.Draft(), slash, null, false);
        assertTrue(slashDone.ready(), OrderShipDraftService.askText(slashDone.missing()));
        assertEquals("徐中华", slashDone.draft().getBatch().getMemberName());
        assertEquals("13382276068", slashDone.draft().getBatch().getMemberMobile());
        String slashCopy = slashDone.copyText();
        assertTrue(slashCopy.contains("新办会员/积分：徐中华13382276068"), slashCopy);
        assertEquals(1, countOf(slashCopy, "新办会员/积分：徐中华13382276068"), slashCopy);
        assertFalse(slashCopy.contains("积分到"), slashCopy);

        String pointsTo = """
                发件人：杨继军13970080919
                收件人：里斯17770089897
                地址：江西省-南昌市-紫金城9幢1单元903室
                产品：
                冰碴全羊 1件
                新办会员/积分到：徐中华13382276068
                营业员：小雪
                """;
        OrderShipDraftService.Result pointsToDone = service.accept(new OrderShipDraftService.Draft(), pointsTo, null, false);
        assertTrue(pointsToDone.ready(), OrderShipDraftService.askText(pointsToDone.missing()));
        assertEquals("徐中华", pointsToDone.draft().getBatch().getMemberName());
        assertEquals("13382276068", pointsToDone.draft().getBatch().getMemberMobile());
        String pointsToCopy = pointsToDone.copyText();
        assertTrue(pointsToCopy.contains("新办会员/积分到：徐中华13382276068"), pointsToCopy);
        assertEquals(1, countOf(pointsToCopy, "新办会员/积分到：徐中华13382276068"), pointsToCopy);
        assertEquals(1, countOf(pointsToCopy, "积分到"), pointsToCopy);
    }

    private static int countOf(String text, String token) {
        int count = 0;
        int from = 0;
        while (from >= 0 && from < text.length()) {
            int at = text.indexOf(token, from);
            if (at < 0) {
                break;
            }
            count++;
            from = at + token.length();
        }
        return count;
    }

    @Test
    void hotlineSenderEntersRetailCopyWithoutAskingPhone() throws Exception {
        String text = """
                发件人：小巴依4000005181
                收件人：周政15074015576
                地址：湖南省-岳阳市-临湘市云湖水岸3栋1502
                产品：
                草膘牛精选 1件
                新疆胡杨鸽  1件
                备注：一起到货

                款扣肉票：23100127  差价已补13:07
                营业员：颖儿
                """;
        OrderShipDraftService.Result done = service.accept(new OrderShipDraftService.Draft(), text, null, false);
        assertTrue(done.ready(), OrderShipDraftService.askText(done.missing()));
        assertTrue(service.readyRetailOrder(text, null, false));
        OrderLine line = done.draft().getBatch().getLines().get(0);
        assertEquals("小巴依", line.getSenderName());
        assertEquals("4000005181", line.getSenderMobile());
        assertEquals("周政", line.getReceiverName());
        assertEquals("15074015576", line.getReceiverMobile());
        assertEquals("颖儿", done.draft().getBatch().getSalesperson());
        assertTrue(line.getFullAddress().contains("岳阳市"), line.getFullAddress());
        assertTrue(line.getFullAddress().contains("临湘市"), line.getFullAddress());
        String reply = OrderShipDraftService.retailReply(done.copyText());
        assertTrue(reply.contains("发件人：小巴依4000005181"), reply);
        assertTrue(reply.contains("收件人1：周政15074015576"), reply);
        assertTrue(reply.contains("草膘牛精选 1件"), reply);
        assertTrue(reply.contains("新疆胡杨鸽 1件"), reply);
        assertTrue(reply.contains("一起到货"), reply);
        assertEquals("23100127", done.draft().getBatch().getMemberMobile());
        assertTrue(reply.contains("积分到：23100127"), reply);
        assertTrue(reply.contains("差价已补13:07"), reply);
        assertFalse(reply.contains("款扣肉票"), reply);
        assertTrue(reply.contains("营业员：颖儿"), reply);
        assertTrue(reply.contains("可直接复制以上内容到下单群。并@小灵通"), reply);
        assertFalse(reply.contains("该笔订单缺少"), reply);
    }

    @Test
    void countyLevelCityAndLandmarkFillDistrict() {
        OrderAddressEngine engine = new OrderAddressEngine(new TestAddressAi());
        OrderLine shaodong = new OrderLine();
        shaodong.setRawAddress("湖南省邵东市华电新苑15栋2单元");
        engine.enrich(shaodong);
        assertEquals("湖南省", shaodong.getProvince());
        assertEquals("邵阳市", shaodong.getCity());
        assertEquals("邵东市", shaodong.getDistrict());
        assertTrue(shaodong.getFullAddress().contains("邵阳市邵东市"), shaodong.getFullAddress());
        assertTrue(shaodong.getAddressStatus() != OrderAddressStatus.BLOCK, shaodong.getAddressNote());

        OrderLine dongjin = new OrderLine();
        dongjin.setRawAddress("湖北省襄阳市东津世纪城14区10栋2002");
        engine.enrich(dongjin);
        assertEquals("襄阳市", dongjin.getCity());
        assertEquals("东津新区", dongjin.getDistrict());
        assertTrue(dongjin.getFullAddress().contains("东津世纪城"), dongjin.getFullAddress());
        assertTrue(dongjin.getAddressStatus() != OrderAddressStatus.BLOCK, dongjin.getAddressNote());
    }

    @Test
    void aiAdminRunsBeforeRules() {
        OrderAddressAiAssist assist = new OrderAddressAiAssist(null, new com.fasterxml.jackson.databind.ObjectMapper()) {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public java.util.Optional<AdminFill> completeAdmin(String rawAddress, String province, String city,
                                                               String district, String detail) {
                return java.util.Optional.of(new AdminFill("湖北省", "襄阳市", "樊城区", "测试小区"));
            }
        };
        OrderAddressEngine engine = new OrderAddressEngine(assist);
        OrderLine line = new OrderLine();
        line.setRawAddress("湖北省襄阳市测试小区88号");
        engine.enrich(line);
        assertEquals("樊城区", line.getDistrict());
        assertTrue(line.getAddressNote().contains("已补区/县"), line.getAddressNote());
        assertFalse(line.getAddressNote().contains("规则"), line.getAddressNote());
        assertTrue(line.getDetailAddress().contains("88号"), line.getDetailAddress());
    }

    @Test
    void exampleReplyReplacesVagueSheepAndLeavesOtherProducts() throws Exception {
        List<DebaoPopClient.SysGoods> catalog = java.util.List.of(
                new DebaoPopClient.SysGoods(1L, "BEEF", "牛肉", "牛肉", "", null),
                new DebaoPopClient.SysGoods(2L, "D1", "熏羊羔羊肉胴体", "熏羊", "", null),
                new DebaoPopClient.SysGoods(3L, "D2", "葱爆羊肉-快手菜", "葱爆", "", null),
                new DebaoPopClient.SysGoods(4L, "D3", "羊排抓饭-快手菜", "羊排抓饭", "", null),
                new DebaoPopClient.SysGoods(5L, "D4", "黄焖羊排-快手菜", "黄焖羊排", "", null),
                new DebaoPopClient.SysGoods(6L, "D5", "清炖羊肉-快手菜", "清炖", "", null),
                new DebaoPopClient.SysGoods(7L, "D6", "爆炒熏羊肉-220g", "爆炒", "", null),
                new DebaoPopClient.SysGoods(8L, "D7", "椒麻羊肉", "椒麻", "", null),
                new DebaoPopClient.SysGoods(9L, "D8", "椒麻羊肉汤原料", "椒麻汤", "", null),
                new DebaoPopClient.SysGoods(10L, "LAMB", "冰碴驹俐全羊", "冰碴全羊", "", null)
        );
        OrderShipDraftService asking = new OrderShipDraftService(
                new OrderTextAiAssist(null, new com.fasterxml.jackson.databind.ObjectMapper()),
                new OrderTextParser(),
                new OrderAddressEngine(new TestAddressAi()),
                new OrderExcelWriter(),
                new OrderShipCompletedImageRenderer(),
                new OrderFileContentParser(new OrderShipSheetParser(), new OrderTextParser()),
                new CatalogGoods(catalog));
        String first = """
                发件人：张三13800138000
                收件人1：李四13900000000
                地址：浙江省杭州市西湖区文三路100号
                产品：
                牛肉 1件
                羊 1件
                积分到：张三13800138000
                营业员：小雪
                """;
        OrderShipDraftService.Result asked = asking.accept(new OrderShipDraftService.Draft(), first, null, false);
        String ask = OrderShipDraftService.askText(asked.missing());
        assertTrue(ask.contains("羊具体是哪种商品"), ask);
        assertFalse(ask.contains("牛肉具体是哪种商品"), ask);
        assertFalse(ask.contains("发货人"), ask);

        OrderShipDraftService.Result done = asking.accept(asked.draft(), "冰碴驹俐全羊 1件", null, true);
        String again = OrderShipDraftService.askText(done.missing());
        assertFalse(again.contains("羊具体是哪种商品"), again);
        assertEquals("牛肉", done.draft().getBatch().getLines().get(0).getProductName());
        assertEquals("冰碴驹俐全羊", done.draft().getBatch().getLines().get(1).getProductName());
        assertEquals("张三", done.draft().getBatch().getMemberName());
        assertEquals("小雪", done.draft().getBatch().getSalesperson());
        assertTrue(done.ready(), again);
    }

    @Test
    void exampleReplyFillsProductSittingBetweenMemberAndSales() throws Exception {
        OrderLine line = new OrderLine();
        line.setReceiverName("李四");
        line.setReceiverMobile("13900000000");
        line.setRawAddress("浙江省杭州市西湖区文三路100号");
        line.setProductName("羊");
        line.setQuantity(java.math.BigDecimal.ONE);
        line.setQuantityStated(true);
        line.setGoodsMatchNote("待确认：羊具体是哪种商品（熏羊羔羊肉胴体、葱爆羊肉-快手菜、冰碴驹俐全羊）");
        OrderBatch batch = new OrderBatch();
        batch.setLines(java.util.List.of(line));
        OrderShipDraftService.Draft draft = new OrderShipDraftService.Draft();
        draft.setBatch(batch);

        OrderShipDraftService.Result done = service.accept(draft,
                "发货人 张三 13800138000 积分到 张三 13800138000 冰碴驹俐全羊 1件 营业员 小雪",
                null, true);

        assertTrue(done.ready(), OrderShipDraftService.askText(done.missing()));
        OrderLine filled = done.draft().getBatch().getLines().get(0);
        assertEquals("冰碴驹俐全羊", filled.getProductName());
        assertEquals("张三", filled.getSenderName());
        assertEquals("张三", done.draft().getBatch().getMemberName());
        assertEquals("小雪", done.draft().getBatch().getSalesperson());
        assertFalse(OrderShipDraftService.askText(done.missing()).contains("具体是哪种商品"));
    }

    @Test
    void fiveBigCustomerFilesAskOnlySharedFieldsThenFinish() throws Exception {
        Path dir = Path.of("..", "7db", "发货单测试");
        if (!Files.isDirectory(dir)) {
            dir = Path.of("7db", "发货单测试");
        }
        OrderFileContentParser parser = new OrderFileContentParser(new OrderShipSheetParser(), new OrderTextParser());
        String fill = "发货人 王利 17276734003 积分到 王利 17276734003 营业员 小雪";
        String memberSales = "积分到 王利冕 17276734003 营业员 小雪";

        assertBigCustomer(parser, dir.resolve("春节订羊.docx"), false, "刘加昌", "13306334244", "羊肉", null, fill);
        assertBigCustomer(parser, dir.resolve("牛羊肉-2025年春节客户礼品快递清单20260204-V1(1).xlsx"), true,
                "杨广东", "18698747558", "牛羊肉", null, memberSales);
        assertBigCustomer(parser, dir.resolve("羊肉邮寄地址20260202.xls"), true,
                "吴航", "18673355027", "羊肉", 2, fill);
        assertBigCustomer(parser, dir.resolve("项目(33)(1).xls"), true,
                "李爱秋", "13973578181", "", null, fill + " 全羊 1件");
        assertBigCustomer(parser, dir.resolve("项目(33)(1).xls"), true,
                "王璞", "13886603222", "", null, fill + " 全羊 1件");
    }

    @Test
    void photoTableKeepsEachProductAndQuantity() throws Exception {
        String table = """
                湖北省襄阳市襄州区民发世界城三期学院派潘雪梅13871661923 羊肉 鸽子 单独
                湖北省襄阳市樊城区民发天地15号楼秦清松13406270059 鸽子2盒 送 2
                新疆乌鲁木齐市天山区红十月西二区1单元戴江宁13387210856 鸽子1盒 送 1
                陕西省汉中市城固县世家景城赵13969917862 羊肉 单独
                """;
        OrderShipDraftService.Result asked = service.accept(new OrderShipDraftService.Draft(), table, null, false);
        List<OrderLine> lines = asked.draft().getBatch().getLines();
        OrderLine lamb = lines.stream().filter(line -> "潘雪梅".equals(line.getReceiverName()) && "羊肉".equals(line.getProductName())).findFirst().orElseThrow();
        OrderLine pigeon = lines.stream().filter(line -> "潘雪梅".equals(line.getReceiverName()) && "鸽子".equals(line.getProductName())).findFirst().orElseThrow();
        assertEquals(0, lamb.getQuantity().compareTo(java.math.BigDecimal.ONE));
        assertEquals(0, pigeon.getQuantity().compareTo(java.math.BigDecimal.ONE));
        OrderLine gift = lines.stream().filter(line -> "秦清松".equals(line.getReceiverName())).findFirst().orElseThrow();
        assertEquals("鸽子", gift.getProductName());
        assertEquals(0, gift.getQuantity().compareTo(new java.math.BigDecimal("2")));
        assertEquals("送", gift.getRemark());
        OrderLine one = lines.stream().filter(line -> "戴江宁".equals(line.getReceiverName())).findFirst().orElseThrow();
        assertEquals("鸽子", one.getProductName());
        assertEquals(0, one.getQuantity().compareTo(java.math.BigDecimal.ONE));
        OrderLine zhao = lines.stream().filter(line -> "赵".equals(line.getReceiverName())).findFirst().orElseThrow();
        assertEquals("13969917862", zhao.getReceiverMobile());
        assertEquals("羊肉", zhao.getProductName());
        String ask = OrderShipDraftService.askText(asked.missing());
        assertFalse(ask.contains("收货人"), ask);
        assertFalse(ask.contains("商品名称"), ask);
    }

    @Test
    void bigCustomerCollectsOneFieldAtATimeThenReturnsSheetErpCanRead() throws Exception {
        String list = """
                文件名：订羊.docx
                1、浙江省宁波市鄞州区钟公庙街道美邸园小区1-2006
                莫磊13900000001 1只
                2、浙江省杭州市西湖区文三路100号
                吴航13900000002 2只
                """;
        OrderShipDraftService.Result asked = service.accept(new OrderShipDraftService.Draft(), list, null, false);
        String askSender = OrderShipDraftService.askText(asked.missing());
        assertTrue(askSender.contains("发货人"), askSender);
        assertFalse(askSender.contains("会员"), askSender);
        assertEquals(2, OrderShipDraftService.firstQuestion(asked.missing()).size());

        OrderShipDraftService.Result afterSender = service.accept(asked.draft(),
                "发货人 王利 17200000000", null, true);
        String askMember = OrderShipDraftService.askText(afterSender.missing());
        assertTrue(askMember.contains("会员积分到哪里"), askMember);
        assertFalse(askMember.contains("营业员"), askMember);

        OrderShipDraftService.Result afterMember = service.accept(afterSender.draft(),
                "积分到 王利 17200000000", null, true);
        String askSales = OrderShipDraftService.askText(afterMember.missing());
        assertTrue(askSales.contains("营业员"), askSales);
        assertFalse(askSales.contains("发货人"), askSales);

        OrderShipDraftService.Result done = service.accept(afterMember.draft(), "营业员 小雪", null, true);
        assertTrue(done.ready(), OrderShipDraftService.askText(done.missing()));
        assertFalse(service.readyRetailOrder(done.draft(), "营业员 小雪", null, true));
        assertTrue(done.png().length > 32);
        OrderBatch recognized = new OrderShipSheetParser().parse(done.excel());
        assertEquals(2, recognized.getLines().size());
        assertEquals("莫磊", recognized.getLines().get(0).getReceiverName());
        assertEquals("吴航", recognized.getLines().get(1).getReceiverName());
        assertEquals("羊肉", recognized.getLines().get(0).getProductName());
        assertEquals("王利", recognized.getLines().get(0).getSenderName());
        assertEquals("17200000000", recognized.getLines().get(0).getSenderMobile());
        assertTrue(OrderImportRobotHandler.stopCollecting("终止收集"));
        assertTrue(OrderImportRobotHandler.stopCollecting("取消"));
        assertFalse(OrderImportRobotHandler.stopCollecting("营业员 小雪"));
    }

    @Test
    void rosterScreenshotIsBigCustomerNotRetailCopy() throws Exception {
        String shot = """
                文件名：screenshot.png
                张雯	18875138108	重庆市九龙坡区长大路一号10栋	乳羔羊全羊	1
                王老师	13618263960	重庆市九龙坡区滩子口广厦城蜜宫9栋	乳羔羊全羊	1
                汪女士	18623562890	重庆市渝中区上清寺鑫隆达大厦B座22-1	乳羔羊全羊	1
                张学秋	17830010732	重庆市渝北区人和街道和睦北路2号加新沁园	乳羔羊精品	1
                """;
        OrderShipDraftService.Result asked = service.accept(new OrderShipDraftService.Draft(), shot, null, false);
        assertFalse(asked.ready());
        assertFalse(service.readyRetailOrder(asked.draft(), shot, null, false));
        String ask = OrderShipDraftService.askText(asked.missing());
        assertTrue(ask.contains("发货人"), ask);
        assertFalse(ask.contains("产品和地址已齐"), ask);
        assertEquals(4, asked.draft().getBatch().getLines().size());
        assertEquals("张雯", asked.draft().getBatch().getLines().get(0).getReceiverName());
        assertEquals("乳羔羊全羊", asked.draft().getBatch().getLines().get(0).getProductName());
        assertEquals("乳羔羊精品", asked.draft().getBatch().getLines().get(3).getProductName());
        assertTrue(asked.draft().getBatch().getLines().get(2).getRawAddress().contains("上清寺"));
    }

    @Test
    void senderPhoneFromReplyIsWrittenInsteadOfDefaultHotline() throws Exception {
        String list = """
                文件名：订羊.docx
                1、浙江省宁波市鄞州区钟公庙街道美邸园小区1-2006
                莫磊13900000001 1只
                """;
        OrderShipDraftService.Result asked = service.accept(new OrderShipDraftService.Draft(), list, null, false);
        OrderShipDraftService.Result done = service.accept(asked.draft(),
                "发货人 李四 13800178945 积分到 李四 13800178945 营业员 小雪", null, true);
        assertTrue(done.ready(), OrderShipDraftService.askText(done.missing()));
        String sheet = workbookText(done.excel());
        assertTrue(sheet.contains("13800178945"), sheet);
        assertFalse(sheet.contains("4000005181"), sheet);
        OrderBatch recognized = new OrderShipSheetParser().parse(done.excel());
        assertEquals("李四", recognized.getLines().get(0).getSenderName());
        assertEquals("13800178945", recognized.getLines().get(0).getSenderMobile());
    }

    @Test
    void periodShipFileKeepsEveryCollectedOrder() throws Exception {
        String first = """
                发件人：张三13800138000
                收件人1：李四13900000001
                地址：浙江省杭州市西湖区文三路100号
                产品：
                冰碴全羊 1件
                积分到：张三13800138000
                营业员：小雪
                """;
        String second = """
                发件人：张三13800138000
                收件人1：王五13900000002
                地址：浙江省宁波市鄞州区钟公庙街道美邸园1-2006
                产品：
                牛肉 2件
                积分到：张三13800138000
                营业员：小雪
                """;
        OrderTextParser parser = new OrderTextParser();
        OrderBatch merged = OrderWindowMerger.merge(List.of(first, second), parser::parse);
        new OrderAddressEngine(new TestAddressAi()).enrichAll(merged);
        byte[] excel = new OrderExcelWriter().writeShipSheet(merged);
        OrderBatch back = new OrderShipSheetParser().parse(excel);
        assertEquals(2, back.getLines().size(), workbookText(excel));
        assertEquals("李四", back.getLines().get(0).getReceiverName());
        assertEquals("王五", back.getLines().get(1).getReceiverName());
        assertEquals("冰碴全羊", back.getLines().get(0).getProductName());
        assertEquals("牛肉", back.getLines().get(1).getProductName());
        assertTrue(back.getLines().get(0).getRawAddress().contains("西湖区"));
        assertTrue(back.getLines().get(1).getRawAddress().contains("鄞州区"));
    }

    @Test
    void sharedLambNameDoesNotBlockBigCustomerWhenCatalogHasManySheep() throws Exception {
        List<DebaoPopClient.SysGoods> catalog = List.of(
                new DebaoPopClient.SysGoods(1L, "D1", "熏羊羔羊肉胴体", "熏羊", "", null),
                new DebaoPopClient.SysGoods(2L, "D2", "葱爆羊肉-快手菜", "葱爆", "", null),
                new DebaoPopClient.SysGoods(3L, "LAMB", "冰碴驹俐全羊", "冰碴全羊", "", null)
        );
        OrderShipDraftService asking = new OrderShipDraftService(
                new OrderTextAiAssist(null, new ObjectMapper()),
                new OrderTextParser(),
                new OrderAddressEngine(new TestAddressAi()),
                new OrderExcelWriter(),
                new OrderShipCompletedImageRenderer(),
                new OrderFileContentParser(new OrderShipSheetParser(), new OrderTextParser()),
                new CatalogGoods(catalog));
        String list = """
                文件名：订羊.docx
                1、浙江省宁波市鄞州区钟公庙街道美邸园小区1-2006
                莫磊13900000001 1只
                2、浙江省杭州市西湖区文三路100号
                吴航13900000002 2只
                """;
        OrderShipDraftService.Result asked = asking.accept(new OrderShipDraftService.Draft(), list, null, false);
        String ask = OrderShipDraftService.askText(asked.missing());
        assertFalse(ask.contains("具体是哪种商品"), ask);
        assertFalse(ask.contains("收货人"), ask);
        assertEquals("羊肉", asked.draft().getBatch().getLines().get(0).getProductName());
        OrderShipDraftService.Result done = asking.accept(asked.draft(),
                "发货人 王利 17200000000 积分到 王利 17200000000 营业员 小雪", null, true);
        assertTrue(done.ready(), OrderShipDraftService.askText(done.missing()));
        assertEquals("羊肉", done.draft().getBatch().getLines().get(0).getProductName());
        assertEquals("羊肉", done.draft().getBatch().getLines().get(1).getProductName());
        assertEquals("小雪", done.draft().getBatch().getSalesperson());
    }

    private void assertBigCustomer(OrderFileContentParser parser, Path file, boolean sheet,
                                   String receiver, String phone, String product, Integer qty, String fill) throws Exception {
        assertTrue(Files.exists(file), file.toString());
        byte[] bytes = Files.readAllBytes(file);
        String text = "文件名：" + file.getFileName() + "\n"
                + (sheet ? "" : parser.extractPlain(file.getFileName().toString(), bytes));
        OrderShipDraftService.Result asked = service.accept(new OrderShipDraftService.Draft(), text,
                sheet ? bytes : null, false);
        String ask = OrderShipDraftService.askText(asked.missing());
        List<OrderLine> lines = asked.draft().getBatch().getLines();
        assertFalse(lines.isEmpty(), file.getFileName() + " " + ask);
        OrderLine hit = lines.stream()
                .filter(line -> receiver.equals(line.getReceiverName()))
                .findFirst()
                .orElseThrow(() -> new AssertionError(file.getFileName() + " 没有 " + receiver + " " + ask));
        assertEquals(phone, hit.getReceiverMobile(), file.getFileName().toString());
        if (!product.isEmpty()) {
            assertEquals(product, hit.getProductName(), file.getFileName().toString());
        }
        if (qty != null) {
            assertEquals(0, hit.getQuantity().compareTo(new java.math.BigDecimal(qty)), file.getFileName().toString());
        }
        assertFalse(ask.contains("具体是哪种商品"), ask);
        assertFalse(ask.contains("收货人"), ask);
        String senderName = lines.get(0).getSenderName() == null ? "" : lines.get(0).getSenderName();
        String senderPhone = lines.get(0).getSenderMobile() == null ? "" : lines.get(0).getSenderMobile();
        boolean senderPresent = !senderName.isBlank() && senderPhone.length() >= 7;
        assertTrue(ask.contains("终止收集"), ask);
        if (!senderPresent) {
            assertTrue(ask.contains("发货人"), ask);
            assertFalse(ask.contains("营业员"), ask);
        } else {
            assertTrue(ask.contains("会员积分到哪里"), ask);
            assertFalse(ask.contains("营业员"), ask);
        }
        OrderShipDraftService.Result done = service.accept(asked.draft(), fill, null, true);
        assertTrue(done.ready(), file.getFileName() + " " + OrderShipDraftService.askText(done.missing()));
        String expectedSender = fill.contains("发货人") ? "王利" : senderName;
        assertEquals(expectedSender, done.draft().getBatch().getLines().get(0).getSenderName());
        assertEquals("小雪", done.draft().getBatch().getSalesperson());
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

    @Test
    void labeledShipperTextKeepsProductAndDoesNotLoopOnMember() throws Exception {
        OrderShipDraftService asking = new OrderShipDraftService(
                new OrderTextAiAssist(null, new ObjectMapper()),
                new OrderTextParser(),
                new OrderAddressEngine(new TestAddressAi()),
                new OrderExcelWriter(),
                new OrderShipCompletedImageRenderer(),
                new OrderFileContentParser(new OrderShipSheetParser(), new OrderTextParser()),
                new ForeignCatalog());
        String text = """
                发货人：刘闯13289325555
                收货人：俞老师15355445609
                地址：浙江杭州星洲花园圣陶沙韵33号；
                乳羔羊全羊2件
                款已付 16:40:11
                """;
        OrderShipDraftService.Result done = asking.accept(new OrderShipDraftService.Draft(), text, null, false);
        String ask = OrderShipDraftService.askText(done.missing());
        assertTrue(done.ready(), ask);
        assertFalse(ask.contains("营业员"), ask);
        assertFalse(ask.contains("会员"), ask);
        assertFalse(ask.contains("具体"), ask);
        OrderLine line = done.draft().getBatch().getLines().get(0);
        assertEquals("刘闯", line.getSenderName());
        assertEquals("13289325555", line.getSenderMobile());
        assertEquals("俞老师", line.getReceiverName());
        assertEquals("15355445609", line.getReceiverMobile());
        assertEquals("乳羔羊全羊", line.getProductName());
        assertEquals(0, new java.math.BigDecimal("2").compareTo(line.getQuantity()));
        assertTrue(line.getRawAddress().contains("星洲花园"), line.getRawAddress());
        assertTrue(asking.readyRetailOrder(done.draft(), text, null, false));
        assertTrue(done.copyText().contains("乳羔羊全羊 2件"), done.copyText());
        assertTrue(done.copyText().contains("浙江省杭州市西湖区星洲花园圣陶沙韵33号"), done.copyText());
        assertTrue(done.copyText().contains("俞老师"), done.copyText());
        assertTrue(done.copyText().contains("16:40:11"), done.copyText());
        assertFalse(done.copyText().contains("积分到"), done.copyText());
    }

    @Test
    void retailOrderWithSalespersonYangXiaoniIsNotAskedAgain() throws Exception {
        OrderAddressAiAssist addressAi = new OrderAddressAiAssist(null, new ObjectMapper()) {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public Optional<AdminFill> completeAdmin(String rawAddress, String province, String city,
                                                     String district, String detail) {
                return Optional.of(new AdminFill("四川省", "成都市", "补全区", "called"));
            }

            @Override
            public void completeBatch(List<AdminRequest> requests) {
                if (requests == null) {
                    return;
                }
                for (AdminRequest req : requests) {
                    if (req != null) {
                        remember(req, Optional.of(new AdminFill("四川省", "成都市", "补全区", "called")));
                    }
                }
            }
        };
        OrderShipDraftService service = new OrderShipDraftService(
                new OrderTextAiAssist(null, new ObjectMapper()),
                new OrderTextParser(),
                new OrderAddressEngine(addressAi),
                new OrderExcelWriter(),
                new OrderShipCompletedImageRenderer(),
                new OrderFileContentParser(new OrderShipSheetParser(), new OrderTextParser()),
                new ForeignCatalog());
        String text = """
                发件人:韩新刚15578870101
                收件人:苏先生18908158359
                地址:四川省成都市府青路一段3号石油路家益锦华苑5栋一单元803号
                产品:小羯羊精选2件

                款已付:10:53
                积分:韩新刚15578870101
                营业员:羊小妮
                """;
        OrderShipDraftService.Result result = service.accept(new OrderShipDraftService.Draft(), text, null, false);
        String ask = OrderShipDraftService.askText(result.missing());
        assertFalse(ask.contains("营业员"), ask);
        assertEquals("羊小妮", result.draft().getBatch().getSalesperson());
        assertEquals("韩新刚", result.draft().getBatch().getMemberName());
        assertEquals("15578870101", result.draft().getBatch().getMemberMobile());
        OrderLine line = result.draft().getBatch().getLines().get(0);
        assertEquals("韩新刚", line.getSenderName());
        assertEquals("苏先生", line.getReceiverName());
        assertEquals("18908158359", line.getReceiverMobile());
        assertEquals("小羯羊精选", line.getProductName());
        assertEquals(0, new java.math.BigDecimal("2").compareTo(line.getQuantity()));
        assertEquals("羊小妮", line.getSalesperson());
        assertFalse(ask.contains("区/县"), ask);
        assertTrue(line.getFullAddress().contains("补全区"), line.getFullAddress());
        assertTrue(line.getFullAddress().contains("府青路一段3号"), line.getFullAddress());
        assertTrue(result.copyText().contains("补全区"), result.copyText());
        assertTrue(result.copyText().contains("府青路一段3号"), result.copyText());
    }

    @Test
    void singleMessageRecognizesWithDeepSeekThenCompletesAddressBeforeReply() throws Exception {
        boolean[] addressCalled = {false};
        OrderTextAiAssist textAi = new OrderTextAiAssist(null, new ObjectMapper()) {
            @Override
            public Optional<OrderBatch> parse(String text) {
                return OrderTextAiAssist.parseResponse("""
                        {"ok":true,"kind":"retail","salesperson":"",
                         "lines":[{"seq":1,"senderName":"韩新刚","senderMobile":"15578870101",
                         "receiverName":"苏先生","receiverMobile":"18908158359",
                         "rawAddress":"四川省成都市府青路一段3号",
                         "productName":"小羯羊精选","quantity":2}]}
                        """);
            }
        };
        OrderAddressAiAssist addressAi = new OrderAddressAiAssist(null, new ObjectMapper()) {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public void completeBatch(List<AdminRequest> requests) {
                addressCalled[0] = requests != null && !requests.isEmpty();
                if (requests == null) {
                    return;
                }
                for (AdminRequest req : requests) {
                    if (req != null) {
                        remember(req, Optional.of(new AdminFill("四川省", "成都市", "成华区", "called")));
                    }
                }
            }

            @Override
            public Optional<AdminFill> completeAdmin(String rawAddress, String province, String city,
                                                     String district, String detail) {
                addressCalled[0] = true;
                return Optional.of(new AdminFill("四川省", "成都市", "成华区", "called"));
            }
        };
        OrderShipDraftService asking = new OrderShipDraftService(
                textAi,
                new OrderTextParser(),
                new OrderAddressEngine(addressAi),
                new OrderExcelWriter(),
                new OrderShipCompletedImageRenderer(),
                new OrderFileContentParser(new OrderShipSheetParser(), new OrderTextParser()),
                new ForeignCatalog());
        OrderShipDraftService.Result result = asking.accept(
                new OrderShipDraftService.Draft(), "单条发货消息", null, false);
        assertTrue(addressCalled[0]);
        assertTrue(result.ready(), OrderShipDraftService.askText(result.missing()));
        assertTrue(result.copyText().contains("成华区"), result.copyText());
        assertTrue(result.copyText().contains("府青路一段3号"), result.copyText());
        assertFalse(OrderShipDraftService.askText(result.missing()).contains("营业员"));
        assertFalse(OrderShipDraftService.askText(result.missing()).contains("会员"));
    }

    @Test
    void deepSeekResultDecidesRetailCopyOrWholesaleAsk() throws Exception {
        OrderTextAiAssist ai = new OrderTextAiAssist(null, new ObjectMapper()) {
            @Override
            public Optional<OrderBatch> parse(String text) {
                boolean wholesale = text.contains("大客户名单");
                return OrderTextAiAssist.parseResponse("""
                        {"ok":true,"kind":"%s","payTime":"10:53","memberName":"韩新刚","memberMobile":"15578870101",
                         "salesperson":"%s",
                         "lines":[{"seq":1,"senderName":"韩新刚","senderMobile":"15578870101",
                         "receiverName":"苏先生","receiverMobile":"18908158359",
                         "rawAddress":"四川省成都市成华区府青路一段3号",
                         "productName":"小羯羊精选","quantity":2}]}
                        """.formatted(wholesale ? "wholesale" : "retail", wholesale ? "" : "羊小妮"));
            }
        };
        OrderShipDraftService asking = new OrderShipDraftService(
                ai,
                new OrderTextParser(),
                new OrderAddressEngine(new TestAddressAi()),
                new OrderExcelWriter(),
                new OrderShipCompletedImageRenderer(),
                new OrderFileContentParser(new OrderShipSheetParser(), new OrderTextParser()),
                new ForeignCatalog());
        OrderShipDraftService.Result retail = asking.accept(new OrderShipDraftService.Draft(), "请按模型解析这段散客文字", null, false);
        assertEquals("retail", retail.draft().getCustomerKind());
        assertEquals("小羯羊精选", retail.draft().getBatch().getLines().get(0).getProductName());
        assertEquals("羊小妮", retail.draft().getBatch().getSalesperson());
        assertFalse(OrderShipDraftService.askText(retail.missing()).contains("营业员"),
                OrderShipDraftService.askText(retail.missing()));
        assertTrue(asking.readyRetailOrder(retail.draft(), "请按模型解析这段散客文字", null, false));

        String wholesaleText = "大客户名单\n积分到：韩新刚15578870101";
        OrderShipDraftService.Result wholesale = asking.accept(new OrderShipDraftService.Draft(), wholesaleText, null, false);
        assertEquals("wholesale", wholesale.draft().getCustomerKind());
        assertFalse(asking.readyRetailOrder(wholesale.draft(), wholesaleText, null, false));
        assertTrue(OrderShipDraftService.askText(wholesale.missing()).contains("营业员"),
                OrderShipDraftService.askText(wholesale.missing()));
    }

    @Test
    void wholesaleMissingAskDoesNotEchoOrdersWhileRetailStillReturnsFilledAddress() {
        String ask = "该笔订单缺少 营业员？\n例如：营业员 小雪\n回复「终止收集」则这张单作废。";
        String retailOrder = """
                发件人：韩新刚15578870101
                收件人：苏先生18908158359
                地址：四川省成都市成华区府青路一段3号
                产品：小羯羊精选2件
                """;
        String retailReply = OrderImportRobotHandler.missingInfoReply(true, retailOrder, ask);
        assertTrue(retailReply.contains("成华区"), retailReply);
        assertTrue(retailReply.contains("府青路一段3号"), retailReply);
        assertTrue(retailReply.contains("该笔订单缺少"), retailReply);

        String roster = retailOrder + """
                收件人：李四13900000000
                地址：浙江省杭州市西湖区文三路1号
                产品：全羊1件
                """;
        String wholesaleReply = OrderImportRobotHandler.missingInfoReply(false, roster, ask);
        assertEquals(ask, wholesaleReply);
        assertFalse(wholesaleReply.contains("收件人"), wholesaleReply);
        assertFalse(wholesaleReply.contains("文三路"), wholesaleReply);
    }

    /** 商品库里没有这个全称时，发货单仍收下已经写明的品名。 */
    private static final class ForeignCatalog extends OrderGoodsCodeService {
        private ForeignCatalog() {
            super(null, null);
        }

        @Override
        List<DebaoPopClient.SysGoods> loadCatalog() {
            return List.of(new DebaoPopClient.SysGoods(1L, "A001", "冰碴驹俐全羊", "", "", null));
        }
    }

    /** 按企得宝命中规则回填：全称对上就收，过短且多种候选就追问。 */
    private static final class CatalogGoods extends OrderGoodsCodeService {
        private final List<DebaoPopClient.SysGoods> catalog;

        private CatalogGoods(List<DebaoPopClient.SysGoods> catalog) {
            super(null, null);
            this.catalog = catalog;
        }

        @Override
        public void enrichForShipCopy(OrderBatch batch) {
            if (batch == null || batch.getLines() == null) {
                return;
            }
            for (OrderLine line : batch.getLines()) {
                String name = line.getProductName() == null ? "" : line.getProductName().trim();
                List<DebaoPopClient.SysGoods> hits = OrderGoodsCodeService.searchHits(name, catalog);
                DebaoPopClient.SysGoods exact = null;
                boolean exactClash = false;
                String needle = OrderGoodsCodeService.normalize(name);
                for (DebaoPopClient.SysGoods goods : hits) {
                    if (goods == null) {
                        continue;
                    }
                    boolean same = needle.equals(OrderGoodsCodeService.normalize(goods.goodsName()))
                            || needle.equals(OrderGoodsCodeService.normalize(goods.shortGoodsName()));
                    if (!same) {
                        continue;
                    }
                    if (exact != null && !exact.goodsCode().equals(goods.goodsCode())) {
                        exactClash = true;
                        break;
                    }
                    exact = goods;
                }
                if (!exactClash && exact != null) {
                    line.setGoodsCode(exact.goodsCode());
                    line.setProductName(exact.goodsName());
                    line.setGoodsMatchNote("已匹配：" + exact.goodsName());
                    continue;
                }
                if (hits.size() == 1) {
                    line.setGoodsCode(hits.get(0).goodsCode());
                    line.setProductName(hits.get(0).goodsName());
                    line.setGoodsMatchNote("已匹配：" + hits.get(0).goodsName());
                    continue;
                }
                line.setGoodsCode("");
                if (needle.length() <= 1 && hits.size() > 1) {
                    line.setGoodsMatchNote(OrderGoodsCodeService.confirmNote(name, hits));
                } else if (hits.size() > 1 || needle.length() > 1) {
                    line.setGoodsMatchNote(hits.size() > 1 ? "简称保留" : "原文保留");
                } else {
                    line.setGoodsMatchNote(OrderGoodsCodeService.confirmNote(name, hits));
                }
            }
        }
    }
}
