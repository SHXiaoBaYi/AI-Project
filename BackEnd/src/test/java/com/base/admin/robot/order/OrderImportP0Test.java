package com.base.admin.robot.order;

import com.base.admin.service.DebaoPopClient.SysGoods;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0：杨继军双地址样例 + 地址引擎 OK/FIXED/BLOCK。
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
    }

    @Test
    void stripAtMentionsKeepsNewlinesSoOrderStillParses() throws Exception {
        String withAt = "@小灵通\n" + YANG_SAMPLE;
        String cleaned = com.base.admin.robot.RobotIngressService.stripAtMentions(withAt);
        assertTrue(cleaned.contains("\n"), "must keep newlines");
        assertTrue(!cleaned.contains("@小灵通"));

        // 旧逻辑会把全文压成一行 → 0 行；修复后应仍能解析
        String collapsed = withAt.replaceAll("@[\\w\\u4e00-\\u9fa5\\-]+", " ").replaceAll("\\s+", " ").trim();
        OrderTextParser parser = new OrderTextParser();
        assertEquals(0, parser.parse(collapsed).getLines().size());

        assertEquals(2, newService().generateFromText(cleaned).batch().getLines().size());
    }

    @Test
    void matchByNameFillsCodeAndPriceFromCatalog() {
        List<SysGoods> catalog = List.of(
                new SysGoods(1L, "Y001", "冰碴驹俐全羊", "全羊", "", new BigDecimal("268")),
                new SysGoods(2L, "Y002", "乳羔羊半羊", "半羊", "", new BigDecimal("168")));
        var hit = OrderDebaoGoodsResolver.matchByName("冰碴驹俐全羊", catalog);
        assertNotNull(hit);
        assertFalse(hit.ambiguous());
        assertEquals("Y001", hit.goods().goodsCode());
        assertEquals(0, new BigDecimal("268").compareTo(hit.goods().salePrice()));

        var fuzzy = OrderDebaoGoodsResolver.matchByName("驹俐全羊", catalog);
        assertNotNull(fuzzy);
        assertEquals("Y001", fuzzy.goods().goodsCode());

        assertNull(OrderDebaoGoodsResolver.matchByName("不存在的商品XYZ", catalog));
    }

    private static OrderImportService newService() {
        // 单测不连企得宝：用空实现，只跑解析/地址/出表
        OrderDebaoGoodsResolver noop = new OrderDebaoGoodsResolver(null, null) {
            @Override
            public void enrich(OrderBatch batch) {
                // skip remote
            }
        };
        return new OrderImportService(
                new OrderTextParser(),
                new OrderShipSheetParser(),
                new OrderAddressEngine(),
                noop,
                new OrderExcelWriter());
    }
}
