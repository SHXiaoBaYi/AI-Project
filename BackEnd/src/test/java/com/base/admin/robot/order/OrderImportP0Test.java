package com.base.admin.robot.order;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0：杨继军双地址样例 + 地址引擎 OK/FIXED/BLOCK；仅拆字段出表，不调企得宝商品接口。
 */
class OrderImportP0Test {

    private static final String YANG_SAMPLE = """
            发件人：杨继军13970080919
            收件人1：金福军13757595010
            地址：浙江省-杭州市-萧山区瓜沥镇党山路182号
            产品：
            冰碴驹俐全羊 1件

            发件人：杨继军13970080919
            收件人2：王文17770002626
            地址：江西省-南昌市-东湖区紫金城9幢1单元903室
            产品：
            冰碴驹俐全羊 1件

            款已付：16:18/16：19
            积分到：13970080919
            营业员：小雪
            """;

    @Test
    void parseYangSampleIntoTwoReceivers() {
        OrderTextParser parser = new OrderTextParser();
        assertTrue(parser.looksLikeOrderText(YANG_SAMPLE));
        OrderBatch batch = parser.parse(YANG_SAMPLE);
        assertEquals(2, batch.getLines().size());
        assertEquals("小雪", batch.getSalesperson());
        assertEquals("13970080919", batch.getMemberMobile());
        assertEquals("16:18/16：19", batch.getPayTime());

        OrderLine a = batch.getLines().get(0);
        assertEquals("杨继军", a.getSenderName());
        assertEquals("13970080919", a.getSenderMobile());
        assertEquals("金福军", a.getReceiverName());
        assertEquals("13757595010", a.getReceiverMobile());
        assertEquals("冰碴驹俐全羊", a.getProductName());
        assertEquals(0, new BigDecimal("1").compareTo(a.getQuantity()));
        assertTrue(a.getRawAddress().contains("萧山区"));

        OrderLine b = batch.getLines().get(1);
        assertEquals("王文", b.getReceiverName());
        assertEquals("17770002626", b.getReceiverMobile());
        assertTrue(b.getRawAddress().contains("东湖区"));
    }

    @Test
    void addressEngineMarksOkFixedBlock() {
        OrderAddressEngine engine = new OrderAddressEngine();

        OrderLine ok = new OrderLine();
        ok.setRawAddress("浙江省杭州市萧山区瓜沥镇党山路182号");
        engine.enrich(ok);
        assertEquals(OrderAddressStatus.OK, ok.getAddressStatus());
        assertEquals("浙江省", ok.getProvince());
        assertEquals("杭州市", ok.getCity());
        assertEquals("萧山区", ok.getDistrict());

        OrderLine fixed = new OrderLine();
        fixed.setRawAddress("杭州市萧山区瓜沥镇党山路182号");
        engine.enrich(fixed);
        assertEquals(OrderAddressStatus.FIXED, fixed.getAddressStatus());
        assertEquals("浙江省", fixed.getProvince());

        OrderLine blockNoDoor = new OrderLine();
        blockNoDoor.setRawAddress("浙江省杭州市萧山区瓜沥镇党山路");
        engine.enrich(blockNoDoor);
        assertEquals(OrderAddressStatus.BLOCK, blockNoDoor.getAddressStatus());

        OrderLine blockNoDistrict = new OrderLine();
        blockNoDistrict.setRawAddress("浙江省杭州市党山路182号");
        engine.enrich(blockNoDistrict);
        assertEquals(OrderAddressStatus.BLOCK, blockNoDistrict.getAddressStatus());

        // 缺区但市+已知地标可唯一补全 → FIXED
        OrderLine fixedByLandmark = new OrderLine();
        fixedByLandmark.setRawAddress("江西省-南昌市紫金城9幢1单元903室");
        engine.enrich(fixedByLandmark);
        assertEquals(OrderAddressStatus.FIXED, fixedByLandmark.getAddressStatus());
        assertEquals("东湖区", fixedByLandmark.getDistrict());
        assertTrue(fixedByLandmark.getAddressNote().contains("地标"));

        OrderLine shanghaiRoad = new OrderLine();
        shanghaiRoad.setRawAddress("上海拱极路3335弄");
        engine.enrich(shanghaiRoad);
        assertEquals(OrderAddressStatus.FIXED, shanghaiRoad.getAddressStatus());
        assertEquals("上海市", shanghaiRoad.getProvince());
        assertEquals("上海市", shanghaiRoad.getCity());
        assertEquals("浦东新区", shanghaiRoad.getDistrict());
        assertTrue(shanghaiRoad.getDetailAddress().contains("拱极路3335弄"));
    }

    @Test
    void addressAiJsonFillDistrictWithoutInventingDoor() {
        Optional<OrderAddressAiAssist.AdminFill> ok = OrderAddressAiAssist.parseResponse(
                "{\"ok\":true,\"province\":\"上海市\",\"city\":\"上海市\",\"district\":\"浦东新区\",\"reason\":\"拱极路在浦东\"}",
                "上海市", "上海市", "", "拱极路3335弄");
        assertTrue(ok.isPresent());
        assertEquals("浦东新区", ok.get().district());

        Optional<OrderAddressAiAssist.AdminFill> reject = OrderAddressAiAssist.parseResponse(
                "{\"ok\":true,\"province\":\"上海市\",\"city\":\"上海市\",\"district\":\"浦东新区\",\"detail\":\"拱极路9999弄\",\"reason\":\"x\"}",
                "上海市", "上海市", "", "拱极路3335弄");
        assertTrue(reject.isEmpty());

        Optional<OrderAddressAiAssist.AdminFill> unsure = OrderAddressAiAssist.parseResponse(
                "{\"ok\":false,\"reason\":\"无法唯一确定\"}",
                "上海市", "上海市", "", "某某路");
        assertTrue(unsure.isEmpty());
    }

    @Test
    void yangSampleGeneratesSheetsAndImportableRows() throws Exception {
        OrderImportService service = newService();
        OrderImportService.GeneratedFiles files = service.generateFromText(YANG_SAMPLE);
        assertEquals(2, files.batch().getLines().size());
        assertEquals(2, files.batch().importableCount());
        assertEquals(0, files.batch().blockedCount());
        assertTrue(files.shipSheet().length > 100);
        assertTrue(files.reviewSheet().length > 100);
        assertTrue(files.erpSheet().length > 100);
        assertTrue(files.summaryMarkdown().contains("可导入"));
        assertTrue(files.summaryMarkdown().contains("留空"));
    }

    @Test
    void stripAtMentionsKeepsNewlinesSoOrderStillParses() throws Exception {
        String withAt = "@小灵通\n" + YANG_SAMPLE;
        String cleaned = com.base.admin.robot.RobotIngressService.stripAtMentions(withAt);
        assertTrue(cleaned.contains("\n"), "must keep newlines");
        assertTrue(!cleaned.contains("@小灵通"));

        String collapsed = withAt.replaceAll("@[\\w\\u4e00-\\u9fa5\\-]+", " ").replaceAll("\\s+", " ").trim();
        OrderTextParser parser = new OrderTextParser();
        assertEquals(0, parser.parse(collapsed).getLines().size());

        assertEquals(2, newService().generateFromText(cleaned).batch().getLines().size());
    }

    private static OrderImportService newService() {
        OrderImportConfigService config = new OrderImportConfigService(null) {
            @Override
            public String resolveResultHint() {
                return "提示：群名含「下单」的下单群，每天 16:00 会统一复查";
            }
        };
        return new OrderImportService(
                new OrderTextParser(),
                new OrderShipSheetParser(),
                new OrderAddressEngine(),
                new OrderExcelWriter(),
                config);
    }
}
