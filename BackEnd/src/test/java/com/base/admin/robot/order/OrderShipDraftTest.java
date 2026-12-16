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
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
        assertTrue(ask.contains("营业员"));
        assertTrue(ask.contains("数量"));

        OrderShipDraftService.Result done = service.accept(asked.draft(), """
                会员 王五 13700000000
                全羊 2件
                营业员 小雪
                """, null, true);
        assertTrue(done.ready(), String.join("、", done.missing()));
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
        assertTrue(done.ready(), OrderShipDraftService.askText(done.missing()));
        assertFalse(OrderShipDraftService.askText(done.missing()).contains("区/县"));
        OrderLine line = done.draft().getBatch().getLines().get(0);
        assertTrue(line.getFullAddress().contains("杭州"), line.getFullAddress());
        assertTrue(line.getDisplayInfoRemark().contains("区/县"), line.getDisplayInfoRemark());
        assertFalse(workbookText(done.excel()).contains("信息备注"));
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
        String remark = done.draft().getBatch().getLines().get(0).getDisplayInfoRemark();
        assertTrue(remark.contains("门牌"), remark);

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
        assertTrue(ask.contains("发货人"));
        assertTrue(ask.contains("会员积分到哪里"));
        assertTrue(ask.contains("营业员"));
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
        assertTrue(copy.contains("东湖区"), copy);
        assertTrue(copy.contains("冰碴全羊 1件"), copy);
        assertTrue(copy.contains("款已付：16:18/16：19"), copy);
        assertTrue(copy.contains("积分到：13970080919"), copy);
        assertTrue(copy.contains("营业员：小雪"), copy);
        assertEquals("小雪", done.draft().getBatch().getLines().get(0).getSalesperson());
        String reply = OrderShipDraftService.retailReply(copy);
        assertTrue(reply.startsWith("发件人："));
        assertTrue(reply.contains("可直接复制以上内容到下单群"));
        assertTrue(service.readyRetailOrder(text, null, false));
        assertFalse(service.readyRetailOrder(text, null, true));
        assertFalse(service.opensNewDraft("发货人 张三 13800138000 积分到 张三 13800138000", null));
        assertFalse(service.opensNewDraft("营业员 小雪", null));
        assertFalse(service.opensNewDraft("销售 小雪", null));
        assertTrue(service.opensNewDraft(text, null));
    }

    @Test
    void countyLevelCityAndLandmarkFillDistrict() {
        OrderAddressEngine engine = new OrderAddressEngine();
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
                new OrderAddressEngine(),
                new OrderExcelWriter(),
                new OrderShipCompletedImageRenderer(),
                new OrderFileContentParser(new OrderShipSheetParser(), new OrderTextParser()),
                new CatalogGoods(catalog));
        String first = """
                收件人1：李四13900000000
                地址：浙江省杭州市西湖区文三路100号
                产品：
                牛肉 1件
                羊 1件
                """;
        OrderShipDraftService.Result asked = asking.accept(new OrderShipDraftService.Draft(), first, null, false);
        String ask = OrderShipDraftService.askText(asked.missing());
        assertTrue(ask.contains("羊具体是哪种商品"), ask);
        assertFalse(ask.contains("牛肉具体是哪种商品"), ask);

        OrderShipDraftService.Result done = asking.accept(asked.draft(),
                "发货人 张三 13800138000 积分到 张三 13800138000 冰碴驹俐全羊 1件 营业员 小雪",
                null, true);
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
                line.setGoodsMatchNote(OrderGoodsCodeService.confirmNote(name, hits));
            }
        }
    }
}
