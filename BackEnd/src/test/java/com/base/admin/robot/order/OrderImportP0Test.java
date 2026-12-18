package com.base.admin.robot.order;

import com.base.admin.service.DebaoPopClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import org.springframework.core.io.ClassPathResource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0：杨继军双地址样例 + 地址引擎 OK/FIXED/BLOCK；模板样式出表；冷鲜分流。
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

    private static final String COLD_SAMPLE = """
            发件人：测试4000005181
            收件人1：张三13800138000
            地址：海南省-海口市-秀英区滨海大道102号居然之家7楼
            产品：
            大号泡沫箱装肉品 1件

            款已付：10:00
            积分到：4000005181
            营业员：小雪
            """;

    @Test
    void addonOrderIsKeptApartAndDoneCommandClosesThePeriod() {
        String text = """
                此单申请加单

                发货人：小巴依4000005181
                收货人：何文13923476640
                地址：湖南省长沙市长沙县环球世纪未来城  长沙施柏阁大观酒店（长沙国际会议中心）
                冰碴驹俐全羊2件
                12月18日15:00之前到货
                款已付21:12  新办会员何文13923476640
                """;
        assertTrue(OrderAddonIntent.isAddonOrder(text));
        assertFalse(OrderAddonIntent.isDoneCommand(text));
        assertTrue(OrderAddonIntent.isDoneCommand("加单完毕"));
        assertTrue(OrderAddonIntent.isDoneCommand("加单完成"));
        assertFalse(OrderAddonIntent.isAddonOrder("加单完毕"));
        assertFalse(OrderAddonIntent.isAddonOrder("此单不加单"));
        String plain = """
                发货人：小巴依4000005181
                收货人：蒋同焕18851113499
                地址：江苏省南京市玄武区孝陵卫双拜巷101号
                乳羔羊全羊1件
                """;
        assertFalse(OrderAddonIntent.isAddonOrder(plain));
        String cleaned = """
                发货人：小巴依4000005181
                收货人：何文13923476640
                地址：湖南省长沙市长沙县环球世纪未来城  长沙施柏阁大观酒店（长沙国际会议中心）
                冰碴驹俐全羊2件
                12月18日15:00之前到货
                款已付21:12  新办会员何文13923476640
                """;
        assertFalse(OrderAddonIntent.isAddonOrder(cleaned));
        assertEquals(OrderAddonIntent.orderBodyKey(text), OrderAddonIntent.orderBodyKey(cleaned));
        OrderBatch batch = new OrderTextParser().parse(text);
        assertEquals(1, batch.getLines().size());
        assertEquals("何文", batch.getLines().get(0).getReceiverName());
        assertEquals("13923476640", batch.getLines().get(0).getReceiverMobile());
        assertTrue(batch.getLines().get(0).getRawAddress().contains("长沙县"));
        assertEquals("冰碴驹俐全羊", batch.getLines().get(0).getProductName());
        assertEquals(0, new BigDecimal("2").compareTo(batch.getLines().get(0).getQuantity()));
        assertEquals("21:12", batch.getPayTime());
        assertEquals("何文", batch.getMemberName());
        assertEquals("13923476640", batch.getMemberMobile());

        LocalDateTime duringAfternoon = LocalDateTime.of(2026, 12, 18, 17, 21);
        OrderShipPeriod.Range closedMorning = OrderAddonIntent.targetPeriod(duringAfternoon, List.of());
        assertEquals("A", closedMorning.code());
        assertEquals(LocalDateTime.of(2026, 12, 17, 20, 0), closedMorning.start());
        assertEquals(LocalDateTime.of(2026, 12, 18, 14, 0), closedMorning.endExclusive());
        OrderShipPeriod.Range morningAddon = OrderAddonIntent.window(closedMorning, List.of());
        assertEquals(LocalDateTime.of(2026, 12, 17, 20, 0), morningAddon.start());
        assertEquals(LocalDateTime.of(2026, 12, 18, 20, 0), morningAddon.endExclusive());
        assertTrue(OrderAddonIntent.contains(morningAddon, duringAfternoon));
        OrderShipPeriod.Range numbered = OrderAddonIntent.tradeRange(closedMorning, List.of());
        assertEquals("AJD", OrderShipPeriod.addonPeriodCode(numbered));
        assertEquals(java.time.LocalDate.of(2026, 12, 18), OrderShipPeriod.addonTradeDate(numbered));
        assertEquals("kfb2026-12-18AJD-001", OrderTradeNoService.format(
                "kfb", OrderShipPeriod.addonTradeDate(numbered), OrderShipPeriod.addonPeriodCode(numbered), 1));

        LocalDateTime duringGrace = LocalDateTime.of(2026, 12, 17, 20, 30);
        OrderShipPeriod.Range afternoon = OrderAddonIntent.targetPeriod(duringGrace, List.of());
        assertEquals("B", afternoon.code());
        OrderShipPeriod.Range afternoonAddon = OrderAddonIntent.window(afternoon, List.of());
        assertEquals(LocalDateTime.of(2026, 12, 17, 14, 0), afternoonAddon.start());
        assertEquals(LocalDateTime.of(2026, 12, 18, 14, 0), afternoonAddon.endExclusive());

        LocalDateTime afternoonGrace = LocalDateTime.of(2026, 12, 17, 20, 30);
        assertTrue(OrderAddonIntent.contains(afternoonAddon, afternoonGrace));
        assertFalse(OrderAddonIntent.contains(afternoonAddon, duringAfternoon));
        OrderShipPeriod.Range currentAtGrace = OrderShipPeriod.current(afternoonGrace, List.of());
        assertEquals("A", currentAtGrace.code());
        assertTrue(OrderAddonIntent.contains(currentAtGrace, afternoonGrace));
        assertFalse(OrderAddonIntent.contains(afternoon, afternoonGrace));
    }

    @Test
    void newMemberIsRecognizedAsMember() {
        assertTrue(OrderTextAiAssist.systemPrompt().contains("新办会员"));
        String text = """
                发件人：韦女士15309911525
                收件人：小隐18210441828
                地址：北京市怀柔区九渡河镇黄花镇村226号
                产品：乳羔羊全羊1件

                款已付：12:37
                新办会员：韦女士15309911525
                营业员：小巴依丹丹
                """;
        OrderBatch batch = new OrderTextParser().parse(text);
        assertEquals("韦女士", batch.getMemberName());
        assertEquals("15309911525", batch.getMemberMobile());
        assertEquals("12:37", batch.getPayTime());
        assertEquals("小巴依丹丹", batch.getSalesperson());
        assertEquals("小隐", batch.getLines().get(0).getReceiverName());
        assertEquals("乳羔羊全羊", batch.getLines().get(0).getProductName());
        assertFalse(batch.getLines().get(0).getProductName().contains("新办"));
    }

    @Test
    void retailTextWithTrailingPicturesStillLooksLikeAnOrder() {
        String text = """
                发货人：小巴依4000005181
                收货人：蒋同焕18851113499
                地址：江苏省南京市玄武区孝陵卫双拜巷101号3幢103室；
                乳羔羊全羊1件
                扣款25001368
                """;
        OrderTextParser parser = new OrderTextParser();
        assertTrue(parser.looksLikeOrderText(text));
        OrderBatch batch = parser.parse(text);
        assertEquals("蒋同焕", batch.getLines().get(0).getReceiverName());
        assertEquals("18851113499", batch.getLines().get(0).getReceiverMobile());
        assertTrue(batch.getLines().get(0).getRawAddress().contains("双拜巷101号"));
        assertEquals(1, batch.getLines().size());
        assertEquals("乳羔羊全羊", batch.getLines().get(0).getProductName());
        assertEquals("25001368", batch.getMemberMobile());
        assertTrue(batch.getLines().stream().noneMatch(line -> line.getProductName() != null
                && line.getProductName().contains("扣款")));

        String meatTicket = """
                发货人：小巴依4000005181
                收货人：蒋同焕18851113499
                地址：江苏省南京市玄武区孝陵卫双拜巷101号3幢103室；
                乳羔羊全羊1件
                款扣肉票22175447
                """;
        OrderBatch meat = parser.parse(meatTicket);
        assertEquals(1, meat.getLines().size());
        assertEquals("乳羔羊全羊", meat.getLines().get(0).getProductName());
        assertEquals("22175447", meat.getMemberMobile());
        assertTrue(meat.getLines().stream().noneMatch(line -> line.getProductName() != null
                && line.getProductName().contains("款扣")));
    }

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
        OrderAddressEngine engine = new OrderAddressEngine(new TestAddressAi());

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

        OrderLine roadOnly = new OrderLine();
        roadOnly.setRawAddress("浙江省杭州市萧山区党山路");
        engine.enrich(roadOnly);
        assertEquals(OrderAddressStatus.OK, roadOnly.getAddressStatus());
        assertTrue(roadOnly.importable());

        OrderLine phase = new OrderLine();
        phase.setRawAddress("四川省 绵阳市 江油市诗仙路联想科技城2期");
        engine.enrich(phase);
        assertEquals("四川省", phase.getProvince());
        assertEquals("绵阳市", phase.getCity());
        assertEquals("江油市", phase.getDistrict());
        assertTrue(phase.getDetailAddress().contains("诗仙路联想科技城2期"), phase.getDetailAddress());
        assertTrue(phase.importable(), phase.getAddressNote());

        OrderLine blockNoDistrict = new OrderLine();
        blockNoDistrict.setRawAddress("浙江省杭州市党山路182号");
        engine.enrich(blockNoDistrict);
        assertEquals(OrderAddressStatus.BLOCK, blockNoDistrict.getAddressStatus());

        OrderLine fixedByLandmark = new OrderLine();
        fixedByLandmark.setRawAddress("江西省-南昌市紫金城9幢1单元903室");
        engine.enrich(fixedByLandmark);
        assertEquals(OrderAddressStatus.FIXED, fixedByLandmark.getAddressStatus());
        assertEquals("东湖区", fixedByLandmark.getDistrict());
        assertTrue(fixedByLandmark.getAddressNote().contains("已补区/县"));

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

        List<OrderAddressAiAssist.DroppedFill> dropped = OrderAddressAiAssist.parseDropped("""
                {"items":[{"receiverMobile":"18908158359","province":"四川省","city":"成都市","district":"成华区","detail":"家益锦华苑5栋一单元803号"}]}
                """);
        assertEquals(1, dropped.size());
        assertEquals("成华区", dropped.get(0).district());
        assertEquals("家益锦华苑5栋一单元803号", dropped.get(0).detail());
        assertTrue(OrderAddressAiAssist.parseDropped("{\"ok\":false}").isEmpty());
    }

    @Test
    void addressAiBatchFillsDistrictFromRawAddressOnce() {
        List<OrderAddressAiAssist.AdminRequest> requests = List.of(
                new OrderAddressAiAssist.AdminRequest(
                        "鞍山市湖南街道胜利路18号", "辽宁省", "鞍山市", "", "湖南街道胜利路18号"),
                new OrderAddressAiAssist.AdminRequest(
                        "鞍山市立山街道自由路20号", "辽宁省", "鞍山市", "", "立山街道自由路20号"));
        Map<Integer, Optional<OrderAddressAiAssist.AdminFill>> parsed = OrderAddressAiAssist.parseBatchResponse("""
                {"items":[
                  {"i":0,"ok":true,"province":"辽宁省","city":"鞍山市","district":"铁东区","reason":"湖南街道"},
                  {"i":1,"ok":true,"province":"辽宁省","city":"鞍山市","district":"立山区","reason":"立山街道"}
                ]}
                """, requests);
        assertEquals("铁东区", parsed.get(0).orElseThrow().district());
        assertEquals("立山区", parsed.get(1).orElseThrow().district());

        class BatchAssist extends OrderAddressAiAssist {
            int batches;

            BatchAssist() {
                super(null, new ObjectMapper());
            }

            @Override
            public boolean available() {
                return true;
            }

            @Override
            public void completeBatch(List<AdminRequest> incoming) {
                batches++;
                assertEquals(2, incoming.size());
                remember(incoming.get(0), parsed.get(0));
                remember(incoming.get(1), parsed.get(1));
            }
        }
        BatchAssist assist = new BatchAssist();
        OrderAddressEngine engine = new OrderAddressEngine(assist);
        OrderBatch batch = new OrderBatch();
        OrderLine east = new OrderLine();
        east.setRawAddress("鞍山市湖南街道胜利路18号");
        OrderLine li = new OrderLine();
        li.setRawAddress("鞍山市立山街道自由路20号");
        batch.setLines(List.of(east, li));
        engine.enrichAll(batch);
        assertEquals(1, assist.batches);
        assertEquals("辽宁省", east.getProvince());
        assertEquals("鞍山市", east.getCity());
        assertEquals("铁东区", east.getDistrict());
        assertEquals("立山区", li.getDistrict());
        assertTrue(east.getFullAddress().contains("铁东区"));
        assertTrue(east.getFullAddress().contains("胜利路18号"));
        assertTrue(east.getAddressStatus() != OrderAddressStatus.BLOCK, east.getAddressNote());
    }

    @Test
    void goodsAiBatchParsesManyNames() {
        Map<String, String> codes = OrderGoodsCodeService.parseGoodsCodes("""
                {"items":[{"name":"冰碴全羊","goodsCode":"G001"},{"name":"未知","goodsCode":""}]}
                """);
        assertEquals("G001", codes.get("冰碴全羊"));
        assertEquals("", codes.get("未知"));
    }

    @Test
    void unfilledAddressesFromBothScreenshotsComplete() {
        OrderAddressEngine engine = new OrderAddressEngine(new TestAddressAi());
        String[][] rows = {
                {"山东省日照市东港区日照街道望海路利华小区1号楼", "山东省", "日照市", "东港区"},
                {"江苏省徐州市云龙区绿地商务城翠庭107楼2单元1801室", "江苏省", "徐州市", "云龙区"},
                {"甘肃省武威市凉州区盘旋路平安小区7号楼1单元101", "甘肃省", "武威市", "凉州区"},
                {"江苏省徐州市云龙区和平壹号6号楼", "江苏省", "徐州市", "云龙区"},
                {"安徽省天长市万寿南路丰乐园1号楼一单元901", "安徽省", "滁州市", "天长市"},
                {"安徽省天长市凤凰山庄东4-5", "安徽省", "滁州市", "天长市"},
                {"安徽省滁州市天长市千秋街道福泽苑3号楼", "安徽省", "滁州市", "天长市"},
                {"安徽省天长市永福路香樟园", "安徽省", "滁州市", "天长市"},
                {"江苏省宝应县泾河镇张坝组", "江苏省", "扬州市", "宝应县"},
                {"新疆维吾尔自治区喀什市学府大道师范小区", "新疆维吾尔自治区", "喀什地区", "喀什市"},
                {"新疆维吾尔自治区喀什市学院路喀什大学高台校区", "新疆维吾尔自治区", "喀什地区", "喀什市"},
                {"安徽省天长市上城风景小区西门", "安徽省", "滁州市", "天长市"},
                {"新疆维吾尔自治区乌鲁木齐市沙区红庙子路376号胜佳小区", "新疆维吾尔自治区", "乌鲁木齐市", "沙依巴克区"},
                {"北京市大兴区旧宫镇德贤路11号院1号楼1单元101", "北京市", "北京市", "大兴区"},
                {"辽宁省鞍山市铁东区湖南街道胜利路18号", "辽宁省", "鞍山市", "铁东区"},
                {"辽宁省沈阳市铁西区兴华街道南十中路20号", "辽宁省", "沈阳市", "铁西区"},
                {"河北省石家庄市长安区中山东路188号", "河北省", "石家庄市", "长安区"},
                {"黑龙江省哈尔滨市南岗区西大直街92号", "黑龙江省", "哈尔滨市", "南岗区"}
        };
        for (String[] row : rows) {
            OrderLine line = new OrderLine();
            line.setRawAddress(row[0]);
            engine.enrich(line);
            assertEquals(row[1], line.getProvince(), row[0] + " => " + line.getFullAddress() + " / " + line.getAddressNote());
            assertEquals(row[2], line.getCity(), line.getFullAddress());
            assertEquals(row[3], line.getDistrict(), line.getFullAddress());
            assertTrue(line.getAddressStatus() != OrderAddressStatus.BLOCK,
                    row[0] + " => " + line.getAddressStatus() + " / " + line.getAddressNote());
        }
        OrderLine shaqv = new OrderLine();
        shaqv.setRawAddress("新疆维吾尔自治区乌鲁木齐市沙区红庙子路376号胜佳小区");
        engine.enrich(shaqv);
        assertFalse(shaqv.getDetailAddress().startsWith("沙区"), shaqv.getFullAddress());
    }

    @Test
    void roadAddressesFollowTheSameCompletionPattern() {
        OrderAddressEngine rules = new OrderAddressEngine(new TestAddressAi());

        OrderLine jing = new OrderLine();
        jing.setRawAddress("山东省威海市经区蓝星万象城15栋1单元");
        rules.enrich(jing);
        assertEquals("山东省", jing.getProvince());
        assertEquals("威海市", jing.getCity());
        assertEquals("经济技术开发区", jing.getDistrict());
        assertEquals("蓝星万象城15栋1单元", jing.getDetailAddress());
        assertTrue(jing.getAddressStatus() != OrderAddressStatus.BLOCK, jing.getAddressNote());

        OrderLine urban = new OrderLine();
        urban.setRawAddress("辽宁省朝阳市区林泉街8号院，7-3-101");
        rules.enrich(urban);
        assertEquals("辽宁省", urban.getProvince());
        assertEquals("朝阳市", urban.getCity());
        assertEquals("", urban.getDistrict());
        assertTrue(urban.getDetailAddress().startsWith("林泉街"), urban.getDetailAddress());
        assertEquals("区/县未唯一确定", urban.getAddressNote());

        OrderLine china = new OrderLine();
        china.setRawAddress("中国江西省南昌市广州路69号");
        rules.enrich(china);
        assertEquals("江西省", china.getProvince());
        assertEquals("南昌市", china.getCity());
        assertEquals("", china.getDistrict());
        assertEquals("广州路69号", china.getDetailAddress());

        OrderAddressAiAssist silent = new OrderAddressAiAssist(null, new ObjectMapper()) {
            @Override
            public Optional<AdminFill> completeAdmin(String rawAddress, String province, String city,
                                                     String district, String detail) {
                return Optional.empty();
            }

            @Override
            public void completeBatch(List<AdminRequest> requests) {
            }
        };
        OrderAddressEngine written = new OrderAddressEngine(silent);
        OrderLine chenghua = new OrderLine();
        chenghua.setRawAddress("四川省成都市成华区府青路一段3号石油路家益锦华苑5栋一单元803号");
        written.enrich(chenghua);
        assertEquals("", chenghua.getDistrict());
        assertFalse(chenghua.importable(), chenghua.getAddressNote());

        class PlaceAssist extends OrderAddressAiAssist {
            PlaceAssist() {
                super(null, new com.fasterxml.jackson.databind.ObjectMapper());
            }

            @Override
            public boolean available() {
                return true;
            }

            @Override
            Optional<AdminFill> callModel(String raw, String province, String city, String district, String detail) {
                return switch (raw) {
                    case "四川省成都市金粮路599号西江月1栋1601" ->
                            Optional.of(new AdminFill("四川省", "成都市", "郫都区", "路名或小区"));
                    case "上海市河间路827弄36号2304室" ->
                            Optional.of(new AdminFill("上海市", "上海市", "杨浦区", "路名或小区"));
                    case "江西省南昌市广州路69号" ->
                            Optional.of(new AdminFill("江西省", "南昌市", "西湖区", "路名或小区"));
                    case "辽宁省朝阳市区林泉街8号院，7-3-101" ->
                            Optional.of(new AdminFill("辽宁省", "朝阳市", "双塔区", "路名或小区"));
                    case "河南省商丘市神火大道南段和谐景苑小区" ->
                            Optional.of(new AdminFill("河南省", "商丘市", "睢阳区", "路名或小区"));
                    default -> Optional.empty();
                };
            }
        }
        OrderAddressEngine engine = new OrderAddressEngine(new PlaceAssist());
        String[][] rows = {
                {"四川省成都市金粮路599号西江月1栋1601", "四川省", "成都市", "郫都区", "金粮路599号西江月1栋1601"},
                {"上海市河间路827弄36号2304室", "上海市", "上海市", "杨浦区", "河间路827弄36号2304室"},
                {"中国江西省南昌市广州路69号", "江西省", "南昌市", "西湖区", "广州路69号"},
                {"辽宁省朝阳市区林泉街8号院，7-3-101", "辽宁省", "朝阳市", "双塔区", "林泉街8号院，7-3-101"},
                {"河南省商丘市神火大道南段和谐景苑小区", "河南省", "商丘市", "睢阳区", "神火大道南段和谐景苑小区"}
        };
        for (String[] row : rows) {
            OrderLine line = new OrderLine();
            line.setRawAddress(row[0]);
            engine.enrich(line);
            assertEquals(row[1], line.getProvince(), line.getFullAddress());
            assertEquals(row[2], line.getCity(), line.getFullAddress());
            assertEquals(row[3], line.getDistrict(), line.getAddressNote());
            assertEquals(row[4], line.getDetailAddress(), line.getFullAddress());
            assertTrue(line.getAddressStatus() != OrderAddressStatus.BLOCK, line.getAddressNote());
        }
    }

    @Test
    void vagueSheepProductAsksInsteadOfGuessing() {
        List<DebaoPopClient.SysGoods> hits = List.of(
                new DebaoPopClient.SysGoods(1L, "G001", "冰碴驹俐全羊", "全羊", "", null),
                new DebaoPopClient.SysGoods(2L, "G002", "乳羔羊全羊", "羔羊", "", null)
        );
        String note = OrderGoodsCodeService.confirmNote("羊", hits);
        OrderLine line = new OrderLine();
        line.setSenderName("张三");
        line.setSenderMobile("13800138000");
        line.setReceiverName("刘加昌");
        line.setReceiverMobile("13306334244");
        line.setRawAddress("山东省日照市东港区望海路1号");
        line.setProductName("羊");
        line.setQuantity(BigDecimal.ONE);
        line.setQuantityStated(true);
        line.setGoodsMatchNote(note);
        OrderBatch batch = new OrderBatch();
        batch.setMemberMobile("13800138000");
        batch.setSalesperson("小雪");
        batch.setLines(List.of(line));
        List<String> missing = OrderShipDraftService.missingOf(batch);
        assertTrue(missing.stream().anyMatch(item -> item.contains("羊具体是哪种商品")), missing.toString());
        String ask = OrderShipDraftService.askText(missing);
        assertTrue(ask.contains("冰碴驹俐全羊"), ask);
        assertTrue(ask.contains("乳羔羊全羊"), ask);
    }

    @Test
    void goodsSearchUsesDebaoNamesBeforeAi() {
        List<DebaoPopClient.SysGoods> catalog = List.of(
                new DebaoPopClient.SysGoods(1L, "G001", "冰碴驹俐全羊", "全羊", "", null),
                new DebaoPopClient.SysGoods(2L, "G002", "新疆胡杨鸽", "胡杨鸽", "", null)
        );
        List<DebaoPopClient.SysGoods> lamb = OrderGoodsCodeService.searchHits("冰碴全羊", catalog);
        assertEquals(1, lamb.size());
        assertEquals("G001", lamb.get(0).goodsCode());
        assertTrue(OrderGoodsCodeService.searchHits("不存在的点心", catalog).isEmpty());
    }

    @Test
    void shipSheetOnlyCompletesAddressQuietly() throws Exception {
        String sample = """
                发件人：杨继军13970080919
                收件人1：金福军13757595010
                地址：福建宁化县中沙镇政府办公1楼
                产品：
                冰碴驹俐全羊 1件
                备注：11月22日发货

                款已付：16:18
                积分到：13970080919
                营业员：小雪
                """;
        OrderImportService.GeneratedFiles files = newService().generateShipFromTexts(List.of(sample));
        assertEquals(1, files.batch().getLines().size());
        assertTrue(files.shipSheet().length > 100);
        assertEquals(0, files.boutiqueErp().length);
        assertEquals(0, files.coldErp().length);
        assertFalse(files.hasBoutique());
        assertFalse(files.hasCold());
        assertTrue(files.summaryMarkdown() == null || files.summaryMarkdown().isBlank());
        String full = files.batch().getLines().get(0).getFullAddress();
        assertTrue(full.contains("三明市"), full);
        assertTrue(full.contains("宁化县"), full);
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(files.shipSheet()))) {
            Sheet sheet = wb.getSheet("Sheet3");
            String address = sheet.getRow(2).getCell(5).getStringCellValue();
            assertTrue(address.contains("三明市"), address);
            assertTrue(address.contains("宁化县"), address);
            String remark = sheet.getRow(2).getCell(10) == null ? "" : sheet.getRow(2).getCell(10).getStringCellValue();
            assertEquals("11月22日发货", remark);
            assertFalse(remark.contains("已补"));
            assertFalse(remark.contains("已按"));
        }
    }

    @Test
    void yangSampleGeneratesTemplateStyledSheets() throws Exception {
        OrderImportService service = newService();
        OrderImportService.GeneratedFiles files = service.generateFromText(YANG_SAMPLE);
        assertEquals(2, files.batch().getLines().size());
        assertEquals(2, files.batch().importableCount());
        assertEquals(0, files.batch().blockedCount());
        assertTrue(files.shipSheet().length > 100);
        assertTrue(files.hasBoutique());
        assertFalse(files.hasCold());
        assertTrue(files.boutiqueErp().length > 100);
        assertEquals(0, files.coldErp().length);
        // 无地址问题时：若缺商品编码会出问题摘要；地址全 OK 且编码齐全则为空
        assertTrue(files.summaryMarkdown() == null
                || files.summaryMarkdown().isBlank()
                || files.summaryMarkdown().contains("需处理")
                || files.summaryMarkdown().contains("缺商品编码"));

        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(files.shipSheet()))) {
            assertEquals(1, wb.getNumberOfSheets());
            Sheet sheet = wb.getSheet("Sheet3");
            assertTrue(sheet != null);
            assertTrue(sheet.getNumMergedRegions() >= 1);
            assertEquals("序号", sheet.getRow(1).getCell(0).getStringCellValue());
        }
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(files.boutiqueErp()))) {
            Sheet sheet = wb.getSheet("导入模板");
            assertTrue(sheet != null);
            assertEquals("交易单号", sheet.getRow(0).getCell(0).getStringCellValue());
            assertTrue(sheet.getLastRowNum() >= 2);
        }
    }

    @Test
    void erpSheetsParseBackToImportRows() throws Exception {
        OrderImportService service = newService();
        OrderImportService.GeneratedFiles boutique = service.generateFromText(YANG_SAMPLE);
        OrderErpSheetParser.ParsedErp parsed = new OrderErpSheetParser().parse(boutique.boutiqueErp(), boutique.coldErp());
        assertEquals(2, parsed.boutiqueRows());
        assertEquals(0, parsed.coldRows());
        assertEquals(2, parsed.batch().getLines().size());
        assertEquals("金福军", parsed.batch().getLines().get(0).getReceiverName());
        assertEquals("13757595010", parsed.batch().getLines().get(0).getReceiverMobile());
        assertTrue(parsed.batch().getLines().get(0).getTradeNo().matches("kfb\\d{4}-\\d{2}-\\d{2}[A-Z0-9]+-\\d{3}"));
        assertFalse(parsed.batch().getLines().get(0).getTradeNo()
                .equals(parsed.batch().getLines().get(1).getTradeNo()));
        assertEquals(Boolean.FALSE, parsed.batch().getLines().get(0).getColdFresh());

        OrderImportService.GeneratedFiles cold = service.generateFromText(COLD_SAMPLE);
        OrderErpSheetParser.ParsedErp coldParsed = new OrderErpSheetParser().parse(cold.boutiqueErp(), cold.coldErp());
        assertEquals(1, coldParsed.coldRows());
        assertEquals(Boolean.TRUE, coldParsed.batch().getLines().get(0).getColdFresh());
        assertTrue(coldParsed.batch().getLines().get(0).getTradeNo().matches("kfSF\\d{4}-\\d{2}-\\d{2}[A-Z0-9]+-\\d{3}"));
    }

    @Test
    void erpImportKeepsRealRemarkAndLeavesSpecFreightBlank() throws Exception {
        String sample = """
                发件人：杨继军13970080919
                收件人1：金福军13757595010
                地址：浙江省-杭州市-萧山区瓜沥镇党山路182号
                产品：
                冰碴驹俐全羊 1件
                备注：11月22日发货

                款已付：16:18
                积分到：13970080919
                营业员：小雪
                """;
        OrderImportService.GeneratedFiles files = newService().generateFromText(sample);
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(files.boutiqueErp()))) {
            Sheet sheet = wb.getSheet("导入模板");
            assertEquals("卖家备注", sheet.getRow(0).getCell(17).getStringCellValue());
            assertEquals("11月22日发货", sheet.getRow(1).getCell(17).getStringCellValue());
            assertFalse(sheet.getRow(1).getCell(17).getStringCellValue().contains("补全"));
            String spec = sheet.getRow(1).getCell(10) == null ? "" : sheet.getRow(1).getCell(10).toString();
            String freight = sheet.getRow(1).getCell(13) == null ? "" : sheet.getRow(1).getCell(13).toString();
            String payHeader = sheet.getRow(0).getCell(14).getStringCellValue();
            String payTime = sheet.getRow(1).getCell(14) == null ? "" : sheet.getRow(1).getCell(14).toString();
            String payAmount = sheet.getRow(1).getCell(15) == null ? "" : sheet.getRow(1).getCell(15).toString();
            assertTrue(payHeader.contains("支付"), payHeader);
            assertTrue(spec.isBlank());
            assertTrue(freight.isBlank());
            assertTrue(payTime.isBlank());
            assertTrue(payAmount.isBlank());
            assertTrue(sheet.getRow(0).getCell(25) == null
                    || sheet.getRow(0).getCell(25).toString().isBlank());
            assertTrue(sheet.getRow(1).getCell(25) == null);
            assertEquals("发票金额", sheet.getRow(0).getCell(24).getStringCellValue());
        }
    }

    @Test
    void erpMemberAndBuyerFollowEachCollectedOrder() throws Exception {
        String first = """
                发件人：韩新刚15578870101
                收件人：苏先生18908158359
                地址：四川省成都市成华区府青路一段3号
                产品：小羯羊精选2件
                款已付：10:53
                积分到：韩新刚15578870101
                营业员：羊小妮
                """;
        String second = """
                发件人：小巴依4000005181
                收件人：小隐18210441828
                地址：北京市怀柔区九渡河镇黄花镇村226号
                产品：乳羔羊全羊1件
                款已付：12:37
                新办会员：韦女士15309911525
                营业员：小巴依丹丹
                """;
        OrderImportService.GeneratedFiles files = newService().generateFromWindow(List.of(first, second));
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(files.boutiqueErp()))) {
            Sheet sheet = wb.getSheet("导入模板");
            assertEquals("会员名称", sheet.getRow(0).getCell(1).getStringCellValue());
            assertEquals("买家昵称", sheet.getRow(0).getCell(2).getStringCellValue());
            assertEquals("韩新刚", sheet.getRow(1).getCell(1).getStringCellValue());
            assertEquals("15578870101", sheet.getRow(1).getCell(2).getStringCellValue());
            assertEquals("苏先生", sheet.getRow(1).getCell(3).getStringCellValue());
            assertEquals("小巴依", sheet.getRow(2).getCell(1).getStringCellValue());
            assertEquals("4000005181", sheet.getRow(2).getCell(2).getStringCellValue());
            assertEquals("小隐", sheet.getRow(2).getCell(3).getStringCellValue());
            assertEquals("4000005181", sheet.getRow(2).getCell(7).getStringCellValue());
        }
    }

    @Test
    void erpMemberNameUsesSenderWhenMemberNameMissing() throws Exception {
        OrderLine line = new OrderLine();
        line.setSenderName("小巴依");
        line.setSenderMobile("4000005181");
        line.setBuyerNick("17780659293");
        line.setReceiverName("罗先生");
        line.setReceiverMobile("17780659293");
        line.setRawAddress("四川省成都市青羊区贝双街111号");
        line.setFullAddress("四川省成都市青羊区贝双街111号");
        line.setProductName("小羯羊全羊");
        line.setQuantity(new BigDecimal("2"));
        line.setAddressStatus(OrderAddressStatus.OK);
        OrderBatch batch = new OrderBatch();
        batch.getLines().add(line);
        byte[] erp = new OrderExcelWriter().writeBoutiqueErp(batch, List.of(line));
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(erp))) {
            Sheet sheet = wb.getSheet("导入模板");
            assertEquals("小巴依", sheet.getRow(1).getCell(1).getStringCellValue());
            assertEquals("4000005181", sheet.getRow(1).getCell(2).getStringCellValue());
        }
        OrderLine named = new OrderLine();
        named.setSenderName("小巴依");
        named.setSenderMobile("4000005181");
        named.setMemberName("罗彦鹏");
        named.setBuyerNick("17780659293");
        named.setReceiverName("罗先生");
        named.setReceiverMobile("17780659293");
        named.setRawAddress("四川省成都市青羊区贝双街111号");
        named.setFullAddress("四川省成都市青羊区贝双街111号");
        named.setProductName("小羯羊全羊");
        named.setQuantity(BigDecimal.ONE);
        named.setAddressStatus(OrderAddressStatus.OK);
        byte[] namedErp = new OrderExcelWriter().writeBoutiqueErp(batch, List.of(named));
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(namedErp))) {
            assertEquals("小巴依", wb.getSheet("导入模板").getRow(1).getCell(1).getStringCellValue());
        }
        assertEquals("罗彦鹏", named.getMemberName());
        assertEquals("17780659293", named.getBuyerNick());
    }

    @Test
    void erpPayTimeValueIsOrderCollectedAtAndHeaderStays() throws Exception {
        String sample = """
                发件人：杨继军13970080919
                收件人1：金福军13757595010
                地址：浙江省-杭州市-萧山区瓜沥镇党山路182号
                产品：
                冰碴驹俐全羊 1件
                款已付：16:18
                """;
        OrderImportService.GeneratedFiles files = newService().generateFromWindow(
                List.of(sample), List.of(LocalDateTime.of(2026, 12, 17, 9, 58, 12)), "B");
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(files.boutiqueErp()))) {
            Sheet sheet = wb.getSheet("导入模板");
            assertEquals("支付时间 (精确到分)", sheet.getRow(0).getCell(14).getStringCellValue());
            assertEquals("2026-12-17 09:58", sheet.getRow(1).getCell(14).getStringCellValue());
            assertEquals("16:18", files.batch().getPayTime());
        }
    }

    @Test
    void tradePeriodLetterFollowsConfiguredRange() {
        assertEquals("A", OrderTradeNoService.defaultPeriod(java.time.LocalTime.of(13, 59)));
        assertEquals("B", OrderTradeNoService.defaultPeriod(java.time.LocalTime.of(14, 0)));
        assertEquals("B", OrderTradeNoService.defaultPeriod(java.time.LocalTime.of(19, 59)));
        assertEquals("A", OrderTradeNoService.defaultPeriod(java.time.LocalTime.of(20, 0)));
        assertEquals("A", OrderTradeNoService.defaultPeriod(java.time.LocalTime.of(23, 30)));
        assertEquals("A", OrderTradeNoService.defaultPeriod(java.time.LocalTime.of(0, 30)));
        var periods = List.of(period("B", "14:00", "20:00"), period("A", "20:00", "14:00"));
        assertEquals("A", OrderTradeNoService.matchPeriod(java.time.LocalTime.of(13, 30), periods));
        assertEquals("B", OrderTradeNoService.matchPeriod(java.time.LocalTime.of(16, 30), periods));
        assertEquals("A", OrderTradeNoService.matchPeriod(java.time.LocalTime.of(20, 0), periods));
        assertEquals("A", OrderTradeNoService.matchPeriod(java.time.LocalTime.of(23, 30), periods));
        var afternoon = OrderShipPeriod.previous(java.time.LocalDateTime.of(2026, 12, 11, 15, 0), periods);
        assertEquals("A", afternoon.code());
        assertEquals(java.time.LocalDateTime.of(2026, 12, 10, 20, 0), afternoon.start());
        assertEquals(java.time.LocalDateTime.of(2026, 12, 11, 14, 0), afternoon.endExclusive());
        var evening = OrderShipPeriod.previous(java.time.LocalDateTime.of(2026, 12, 11, 21, 0), periods);
        assertEquals("B", evening.code());
        assertEquals(java.time.LocalDateTime.of(2026, 12, 11, 14, 0), evening.start());
        assertEquals(java.time.LocalDateTime.of(2026, 12, 11, 20, 0), evening.endExclusive());
        var morning = OrderShipPeriod.previous(java.time.LocalDateTime.of(2026, 12, 11, 10, 0), periods);
        assertEquals("B", morning.code());
        assertEquals(java.time.LocalDateTime.of(2026, 12, 10, 14, 0), morning.start());
        assertEquals(java.time.LocalDateTime.of(2026, 12, 10, 20, 0), morning.endExclusive());
        var atSplit = OrderShipPeriod.previous(java.time.LocalDateTime.of(2026, 12, 11, 14, 0), periods);
        assertEquals("A", atSplit.code());
        assertEquals(java.time.LocalDateTime.of(2026, 12, 10, 20, 0), atSplit.start());
        assertEquals(java.time.LocalDateTime.of(2026, 12, 11, 14, 0), atSplit.endExclusive());
        var curAfternoon = OrderShipPeriod.current(java.time.LocalDateTime.of(2026, 12, 11, 15, 0), periods);
        assertEquals("B", curAfternoon.code());
        assertEquals(java.time.LocalDateTime.of(2026, 12, 11, 14, 0), curAfternoon.start());
        assertEquals(java.time.LocalDateTime.of(2026, 12, 11, 20, 0), curAfternoon.endExclusive());
        var curEvening = OrderShipPeriod.current(java.time.LocalDateTime.of(2026, 12, 11, 21, 0), periods);
        assertEquals("A", curEvening.code());
        assertEquals(java.time.LocalDateTime.of(2026, 12, 11, 20, 0), curEvening.start());
        assertEquals(java.time.LocalDateTime.of(2026, 12, 12, 14, 0), curEvening.endExclusive());
        var curMorning = OrderShipPeriod.current(java.time.LocalDateTime.of(2026, 12, 11, 10, 0), periods);
        assertEquals("A", curMorning.code());
        assertEquals(java.time.LocalDateTime.of(2026, 12, 10, 20, 0), curMorning.start());
        assertEquals(java.time.LocalDateTime.of(2026, 12, 11, 14, 0), curMorning.endExclusive());
        var curAtSplit = OrderShipPeriod.current(java.time.LocalDateTime.of(2026, 12, 11, 14, 0), periods);
        assertEquals("B", curAtSplit.code());
        assertEquals(java.time.LocalDateTime.of(2026, 12, 11, 14, 0), curAtSplit.start());
        assertEquals(java.time.LocalDate.of(2026, 12, 11), OrderShipPeriod.tradeDate(curAtSplit));
        assertEquals(java.time.LocalDate.of(2026, 12, 11), OrderShipPeriod.tradeDate(curMorning));
        assertEquals(java.time.LocalDate.of(2026, 12, 11), OrderShipPeriod.tradeDate(atSplit));
        var addonAfternoon = new OrderShipPeriod.Range(
                java.time.LocalDateTime.of(2026, 12, 18, 14, 0),
                java.time.LocalDateTime.of(2026, 12, 18, 20, 0),
                "B", "B");
        var addonOvernight = new OrderShipPeriod.Range(
                java.time.LocalDateTime.of(2026, 12, 18, 20, 0),
                java.time.LocalDateTime.of(2026, 12, 19, 14, 0),
                "A", "A");
        assertEquals("AJD", OrderShipPeriod.addonPeriodCode(addonAfternoon));
        assertEquals("BJD", OrderShipPeriod.addonPeriodCode(addonOvernight));
        assertEquals(java.time.LocalDate.of(2026, 12, 18), OrderShipPeriod.addonTradeDate(addonAfternoon));
        assertEquals(java.time.LocalDate.of(2026, 12, 18), OrderShipPeriod.addonTradeDate(addonOvernight));
        assertEquals("kfb2026-12-18AJD-001", OrderTradeNoService.format(
                "kfb", OrderShipPeriod.addonTradeDate(addonAfternoon), OrderShipPeriod.addonPeriodCode(addonAfternoon), 1));
        assertEquals("kfb2026-12-18BJD-001", OrderTradeNoService.format(
                "kfb", OrderShipPeriod.addonTradeDate(addonOvernight), OrderShipPeriod.addonPeriodCode(addonOvernight), 1));
        assertEquals("kfb2026-12-18AJD-002", OrderTradeNoService.format(
                "kfb", OrderShipPeriod.addonTradeDate(addonAfternoon), OrderShipPeriod.addonPeriodCode(addonAfternoon), 2));
        java.time.LocalDateTime firstClose = java.time.LocalDateTime.of(2026, 12, 18, 16, 0);
        java.time.LocalDateTime secondClose = java.time.LocalDateTime.of(2026, 12, 18, 18, 30);
        assertTrue(OrderAddonIntent.inAddonSlice(java.time.LocalDateTime.of(2026, 12, 18, 15, 0), null, firstClose, true));
        assertFalse(OrderAddonIntent.inAddonSlice(java.time.LocalDateTime.of(2026, 12, 18, 15, 0), firstClose, secondClose, false));
        assertFalse(OrderAddonIntent.inAddonSlice(firstClose, firstClose, secondClose, false));
        assertTrue(OrderAddonIntent.inAddonSlice(java.time.LocalDateTime.of(2026, 12, 18, 17, 0), firstClose, secondClose, false));
        assertTrue(OrderAddonIntent.inAddonSlice(secondClose, firstClose, secondClose, false));
        assertFalse(OrderAddonIntent.inAddonSlice(null, firstClose, secondClose, false));
        assertTrue(OrderAddonIntent.inAddonSlice(null, null, firstClose, true));
        assertEquals("加单", OrderProductSummarySheet.periodSubLabel("AJD"));
        assertTrue(OrderAddonIntent.sqlIsAddon("IFNULL(r.content, '')").contains("NOT LIKE '%不加单%'"));
        assertEquals("kfb2026-12-11B-001",
                OrderTradeNoService.format("kfb", java.time.LocalDate.of(2026, 12, 11), "B", 1));
        OrderLine afternoon1 = tradeLine("甲", "13800000001");
        OrderLine afternoon2 = tradeLine("乙", "13800000002");
        OrderLine overnight = tradeLine("丙", "13800000003");
        OrderTradeNoService numbers = new OrderTradeNoService(null, null);
        numbers.assign(List.of(afternoon1, afternoon2), List.of(), "B", java.time.LocalDate.of(2026, 12, 17));
        numbers.assign(List.of(overnight), List.of(), "A", java.time.LocalDate.of(2026, 12, 17));
        assertEquals("kfb2026-12-17B-001", afternoon1.getTradeNo());
        assertEquals("kfb2026-12-17B-002", afternoon2.getTradeNo());
        assertEquals("kfb2026-12-17A-001", overnight.getTradeNo());
        numbers.assign(List.of(afternoon1), List.of(), "B", java.time.LocalDate.of(2026, 12, 17));
        assertEquals("kfb2026-12-17B-001", afternoon1.getTradeNo());
        OrderLine addonLater1 = tradeLine("丁", "13800000004");
        OrderLine addonLater2 = tradeLine("戊", "13800000005");
        numbers.assign(List.of(addonLater1, addonLater2), List.of(), "AJD", java.time.LocalDate.of(2026, 12, 18), 3, 1);
        assertEquals("kfb2026-12-18AJD-003", addonLater1.getTradeNo());
        assertEquals("kfb2026-12-18AJD-004", addonLater2.getTradeNo());
        assertEquals(5, OrderTradeNoService.nextAfter(List.of(addonLater1, addonLater2), 3));
        assertEquals("G001", OrderGoodsCodeService.parseGoodsCode("{\"goodsCode\":\"G001\"}"));
    }

    private static OrderLine tradeLine(String receiver, String mobile) {
        OrderLine line = new OrderLine();
        line.setReceiverName(receiver);
        line.setReceiverMobile(mobile);
        line.setRawAddress(receiver + "地址");
        return line;
    }

    @Test
    void senderIsMemberWhenNoneWasRecognized() throws Exception {
        String sample = """
                发件人：小巴依4000005181
                收件人：王丽彩13900001111
                地址：浙江省-杭州市-萧山区瓜沥镇党山路182号
                产品：乳羔羊全羊1件
                """;
        OrderLine collected = new OrderTextParser().parse(sample).getLines().get(0);
        assertEquals("小巴依", collected.getMemberName());
        assertEquals("4000005181", collected.getBuyerNick());
        OrderImportService.GeneratedFiles files = newService().generateFromWindow(List.of(sample), "B");
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(files.boutiqueErp()))) {
            Sheet sheet = wb.getSheet("导入模板");
            assertTrue(sheet.getRow(1).getCell(0).getStringCellValue().endsWith("B-001"));
            assertEquals("小巴依", sheet.getRow(1).getCell(1).getStringCellValue());
            assertEquals("4000005181", sheet.getRow(1).getCell(2).getStringCellValue());
        }
        String withMember = """
                发件人：小巴依4000005181
                收件人：小隐18210441828
                地址：北京市怀柔区九渡河镇黄花镇村226号
                产品：乳羔羊全羊1件
                新办会员：韦女士15309911525
                """;
        OrderLine kept = new OrderTextParser().parse(withMember).getLines().get(0);
        assertEquals("韦女士", kept.getMemberName());
        assertEquals("15309911525", kept.getBuyerNick());
    }

    @Test
    void severalSenderBlocksSharePayMemberAndSales() {
        String sample = """
                发件人：小巴依4000005181
                收件人：罗先生17780659293
                地址：四川省成都市青羊区贝双街111号二十一世纪花园四期世纪城
                产品：小羯羊全羊2件
                备注：从新疆发货，最新日期

                发件人：小巴依4000005181
                收件人：黄杨13808007422
                地址：四川省成都市天府新区华阳新希望大道2段府河音乐花园
                产品：小羯羊全羊1件
                备注：从新疆发货，最新日期

                发件人：小巴依4000005181
                收件人：樊先生18117908988
                地址：四川省成都市锦江区大观街158号花香苑四区8-3-206
                产品：小羯羊全羊1件
                备注：从新疆发货，最新日期

                款已付：17:58
                积分到：罗彦鹏17780659293
                营业员：小巴依丹丹
                """;
        OrderBatch batch = new OrderTextParser().parse(sample);
        assertEquals(3, batch.getLines().size());
        assertEquals("17:58", batch.getPayTime());
        assertEquals("罗先生", batch.getLines().get(0).getReceiverName());
        assertEquals("17780659293", batch.getLines().get(0).getReceiverMobile());
        assertEquals("小羯羊全羊", batch.getLines().get(0).getProductName());
        assertEquals(new BigDecimal("2"), batch.getLines().get(0).getQuantity());
        assertEquals("黄杨", batch.getLines().get(1).getReceiverName());
        assertEquals(new BigDecimal("1"), batch.getLines().get(1).getQuantity());
        assertEquals("樊先生", batch.getLines().get(2).getReceiverName());
        assertEquals("18117908988", batch.getLines().get(2).getReceiverMobile());
        for (OrderLine line : batch.getLines()) {
            assertEquals("小巴依", line.getSenderName());
            assertEquals("4000005181", line.getSenderMobile());
            assertEquals("从新疆发货，最新日期", line.getRemark());
            assertEquals("罗彦鹏", line.getMemberName());
            assertEquals("17780659293", line.getBuyerNick());
            assertEquals("小巴依丹丹", line.getSalesperson());
            assertTrue(line.getRawAddress().contains("四川省成都市"));
        }
        assertTrue(OrderImportService.keepLabeledMultiOrder(3, 3, 3));
        assertTrue(OrderImportService.keepLabeledMultiOrder(3, 3, 1));
        String copied = OrderImportService.formatCopyText(batch);
        OrderBatch again = new OrderTextParser().parse(copied);
        assertEquals(3, again.getLines().size());
        assertEquals("罗彦鹏", again.getLines().get(2).getMemberName());
        assertEquals("17780659293", again.getLines().get(2).getBuyerNick());
        assertEquals("小巴依丹丹", again.getLines().get(0).getSalesperson());
        assertEquals("17:58", again.getPayTime());
        assertEquals("樊先生", again.getLines().get(2).getReceiverName());
    }

    private static com.base.admin.domain.vo.RobotOrderTradePeriodVO period(String code, String start, String end) {
        var vo = new com.base.admin.domain.vo.RobotOrderTradePeriodVO();
        vo.setPeriodCode(code);
        vo.setStartTime(start);
        vo.setEndTime(end);
        vo.setEnabled(1);
        return vo;
    }

    @Test
    void coldFreshExportsThirdFile() throws Exception {
        OrderImportService service = newService();
        OrderImportService.GeneratedFiles files = service.generateFromText(COLD_SAMPLE);
        assertTrue(files.hasCold());
        assertFalse(files.hasBoutique());
        assertTrue(files.coldErp().length > 100);
        assertEquals(0, files.boutiqueErp().length);
        assertTrue(files.hasCold());
        // 冷鲜样例地址 OK；无编码时摘要可含缺编码，但不强制长文案
    }

    @Test
    void mergeMultipleTextsKeepsAllLines() throws Exception {
        OrderImportService service = newService();
        OrderImportService.GeneratedFiles files = service.generateFromTexts(List.of(YANG_SAMPLE, COLD_SAMPLE));
        assertEquals(3, files.batch().getLines().size());
        assertTrue(files.hasBoutique());
        assertTrue(files.hasCold());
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

    @Test
    void erpGroupPickAcceptsIndexNameOrAll() {
        List<String> titles = List.of("华东下单群", "门店下单群");
        assertEquals(-1, OrderErpAssistRobotHandler.pickGroupChoice("全部", titles));
        assertEquals(-1, OrderErpAssistRobotHandler.pickGroupChoice("全部群", titles));
        assertEquals(0, OrderErpAssistRobotHandler.pickGroupChoice("1", titles));
        assertEquals(1, OrderErpAssistRobotHandler.pickGroupChoice("门店下单群", titles));
        assertEquals(-2, OrderErpAssistRobotHandler.pickGroupChoice("3", titles));
        assertEquals(-2, OrderErpAssistRobotHandler.pickGroupChoice("下单", titles));
        assertEquals(-2, OrderErpAssistRobotHandler.pickGroupChoice("不存在", titles));
        assertEquals(-2, OrderErpAssistRobotHandler.pickGroupChoice("随便说一个", titles));
        assertTrue(OrderErpAssistRobotHandler.isCapabilityQuestion("你能做啥"));
        assertTrue(OrderErpAssistRobotHandler.isCapabilityQuestion("你能做什么"));
    }

    @Test
    void shipCopyFillsAddressAndReturnsPasteableOrder() {
        String raw = """
                发件人：张三13800000000
                收件人1：李四13900000000
                地址：上海市拱极路88号
                产品：
                全羊 1件
                """;
        OrderImportService.ShipCopy copy = newService().completeForCopy(raw);
        assertTrue(copy.orderText().contains("浦东新区"), copy.orderText());
        assertTrue(copy.orderText().contains("全羊 1件"));
        assertTrue(copy.orderText().startsWith("发件人："));
        assertTrue(copy.reply().contains("可直接复制以上内容到下单群。并@小灵通"));
        assertFalse(copy.orderText().contains("可直接复制"));

        String two = """
                发件人：张三13800000000
                收件人1：李四13900000000
                地址：上海市拱极路88号
                产品：
                全羊 1件

                发件人：王五13700000000
                收件人1：赵六13600000000
                地址：上海市拱极路99号
                产品：
                全羊 2件
                """;
        OrderImportService.ShipCopy many = newService().completeMessages(List.of(two));
        assertTrue(many.orderText().contains("李四"));
        assertTrue(many.orderText().contains("赵六"));
        assertTrue(many.reply().contains("共 2 笔"));
        assertEquals(2, many.orderText().split("发件人：").length - 1);
    }

    @Test
    void productClassifierDetectsColdFresh() {
        OrderProductClassifier clf = new OrderProductClassifier();
        OrderLine cold = new OrderLine();
        cold.setProductName("大号泡沫箱装肉品");
        assertTrue(clf.isColdFresh(cold));
        OrderLine boutique = new OrderLine();
        boutique.setProductName("冰碴驹俐全羊");
        assertFalse(clf.isColdFresh(boutique));
    }

    @Test
    void collectedPeriodUsesCurrentBeforePrevious() throws Exception {
        String currentOrder = """
                发件人：甲13900000001
                收件人1：乙13800000001
                地址：浙江省杭州市萧山区瓜沥镇党山路1号
                产品：
                全羊 1件
                """;
        String previousOrder = """
                发件人：甲13900000001
                收件人1：丙13700000002
                地址：江西省南昌市东湖区紫金城9幢1单元903室
                产品：
                全羊 1件
                """;
        OrderShipPeriod.Range current = new OrderShipPeriod.Range(
                java.time.LocalDateTime.of(2026, 12, 14, 14, 0),
                java.time.LocalDateTime.of(2026, 12, 14, 20, 0), "A", "A current");
        OrderShipPeriod.Range previous = new OrderShipPeriod.Range(
                java.time.LocalDateTime.of(2026, 12, 13, 20, 0),
                java.time.LocalDateTime.of(2026, 12, 14, 14, 0), "B", "B previous");
        OrderImportService preferCurrent = serviceWithPeriods(
                new OrderInboxService.PeriodLoad(List.of(currentOrder), current),
                new OrderInboxService.PeriodLoad(List.of(previousOrder), previous));
        OrderImportService.PeriodGeneration now = preferCurrent.generateForCollectedPeriod("cid");
        assertTrue(now.fromCurrent());
        assertEquals("乙", now.files().batch().getLines().get(0).getReceiverName());

        OrderImportService fallback = serviceWithPeriods(
                new OrderInboxService.PeriodLoad(List.of(), current),
                new OrderInboxService.PeriodLoad(List.of(previousOrder), previous));
        OrderImportService.PeriodGeneration back = fallback.generateForCollectedPeriod("cid");
        assertFalse(back.fromCurrent());
        assertEquals("丙", back.files().batch().getLines().get(0).getReceiverName());
        assertTrue(back.files().summaryMarkdown().contains("已按上个时段"));

        OrderImportService none = serviceWithPeriods(
                new OrderInboxService.PeriodLoad(List.of(), current),
                new OrderInboxService.PeriodLoad(List.of(), previous));
        OrderImportService.PeriodGeneration empty = none.generateForCollectedPeriod("cid");
        assertTrue(empty.files().batch().getLines().isEmpty());
        assertTrue(empty.files().summaryMarkdown().contains("都没有"));
    }

    private static OrderImportService serviceWithPeriods(OrderInboxService.PeriodLoad current,
                                                         OrderInboxService.PeriodLoad previous) {
        OrderTextParser parser = new OrderTextParser();
        OrderGroupChatPullService pull = new OrderGroupChatPullService(
                new OrderImportProperties(), parser, new ObjectMapper(), null, null, null, null);
        OrderInboxService inbox = new OrderInboxService(null, parser, pull, null, null, null) {
            @Override
            public PeriodLoad loadCurrentPeriodTexts(String conversationId) {
                return current;
            }

            @Override
            public PeriodLoad loadPreviousPeriodTexts(String conversationId) {
                return previous;
            }
        };
        return assemble(parser, inbox);
    }

    @Test
    void droppedAddressIsCompletedByAddressModelNotBySourceLine() throws Exception {
        List<String> droppedCalls = new java.util.ArrayList<>();
        String sourceAddress = "四川省成都市府青路一段3号石油路家益锦华苑5栋一单元803号";
        OrderAddressAiAssist addressAi = new OrderAddressAiAssist(null, new ObjectMapper()) {
            @Override
            public List<DroppedFill> completeDropped(String orderText) {
                droppedCalls.add(orderText);
                return List.of(new DroppedFill("18908158359", "四川省", "成都市", "成华区",
                        "家益锦华苑5栋一单元803号"));
            }

            @Override
            public Optional<AdminFill> completeAdmin(String rawAddress, String province, String city,
                                                     String district, String detail) {
                return Optional.of(new AdminFill("四川省", "成都市", "成华区", "called"));
            }

            @Override
            public void completeBatch(List<AdminRequest> requests) {
                if (requests == null) {
                    return;
                }
                for (AdminRequest req : requests) {
                    if (req != null) {
                        remember(req, Optional.of(new AdminFill("四川省", "成都市", "成华区", "called")));
                    }
                }
            }
        };
        OrderTextAiAssist textAi = new OrderTextAiAssist(null, new ObjectMapper()) {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public Optional<OrderBatch> parse(String text) {
                OrderLine line = new OrderLine();
                line.setReceiverName("苏先生");
                line.setReceiverMobile("18908158359");
                line.setProductName("小羯羊精选");
                line.setQuantity(new BigDecimal("2"));
                line.setQuantityStated(true);
                OrderBatch batch = new OrderBatch();
                batch.getLines().add(line);
                return Optional.of(batch);
            }
        };
        OrderGoodsCodeService goods = new OrderGoodsCodeService(null, null) {
            @Override
            public void enrich(OrderBatch batch) {
            }
        };
        OrderImportService service = new OrderImportService(
                new OrderTextParser(),
                new OrderShipSheetParser(),
                new OrderAddressEngine(addressAi),
                new OrderExcelWriter(),
                new OrderProductClassifier(),
                new OrderImportConfigService(null),
                new OrderInboxService(null, new OrderTextParser(), null, null, null, null),
                textAi,
                goods);
        String text = """
                发件人：韩新刚15578870101
                收件人1：苏先生18908158359
                地址：四川省成都市府青路一段3号石油路家益锦华苑5栋一单元803号
                产品：
                小羯羊精选 2件
                """;
        OrderImportService.GeneratedFiles files = service.generateFromText(text);
        OrderLine line = files.batch().getLines().get(0);
        assertEquals(1, droppedCalls.size());
        assertFalse(sourceAddress.equals(line.getRawAddress()), line.getRawAddress());
        assertFalse(line.getRawAddress().contains("府青路一段3号石油路"), line.getRawAddress());
        assertEquals("成华区", line.getDistrict());
        assertEquals("家益锦华苑5栋一单元803号", line.getDetailAddress());
        assertTrue(line.getFullAddress().contains("成华区"), line.getFullAddress());
        assertTrue(line.importable());
        assertTrue(files.hasBoutique());
    }

    private static OrderImportService assemble(OrderTextParser parser, OrderInboxService inbox) {
        OrderImportConfigService config = new OrderImportConfigService(null) {
            @Override
            public String resolveResultHint() {
                return "提示：群名含「下单」的下单群，每天 16:00 会统一复查";
            }
        };
        OrderTextAiAssist ai = new OrderTextAiAssist(null, new ObjectMapper()) {
            @Override
            public boolean available() {
                return false;
            }
        };
        OrderGoodsCodeService goods = new OrderGoodsCodeService(null, null) {
            @Override
            public void enrich(OrderBatch batch) {
                // unit test: skip Debao
            }

            @Override
            public void enrichForShipCopy(OrderBatch batch) {
                // unit test: skip Debao；品名保持原文
            }
        };
        return new OrderImportService(
                parser,
                new OrderShipSheetParser(),
                new OrderAddressEngine(new TestAddressAi()),
                new OrderExcelWriter(),
                new OrderProductClassifier(),
                config,
                inbox,
                ai,
                goods);
    }

    private static OrderImportService newService() {
        OrderTextParser parser = new OrderTextParser();
        OrderGroupChatPullService pull = new OrderGroupChatPullService(
                new OrderImportProperties(), parser, new ObjectMapper(), null, null, null, null);
        return assemble(parser, new OrderInboxService(null, parser, pull, null, null, null) {
                    @Override
                    public PeriodLoad loadPreviousPeriodTexts(String conversationId) {
                        OrderShipPeriod.Range range = OrderShipPeriod.previous(
                                java.time.LocalDateTime.now(), List.of());
                        return new PeriodLoad(List.of(), range);
                    }

                    @Override
                    public WindowLoad loadWindowTexts(String openConversationId) {
                        return new WindowLoad(List.of(), java.time.LocalDateTime.now().minusHours(1),
                                "unit-test", true);
                    }

                    @Override
                    public void collect(String openConversationId, String staffId, String content) {
                        // no-op for unit test
                    }

                    @Override
                    public void markSuccess(String openConversationId, String message) {
                        // no-op
                    }
                });
    }

    @Test
    void groupChatPullExtractsOrderBlocksFromJson() {
        OrderGroupChatPullService pull = new OrderGroupChatPullService(
                new OrderImportProperties(), new OrderTextParser(), new com.fasterxml.jackson.databind.ObjectMapper(), null, null, null, null);
        String json = """
                {"messages":[
                  {"text":"你好","senderNick":"小雪","senderType":"user","createTime":1000},
                  {"text":"发件人：甲13900000000\\n收件人1：乙13800000000\\n地址：浙江省杭州市萧山区瓜沥镇党山路182号\\n产品：\\n全羊 1件","senderNick":"小雪","senderType":"user","createTime":2000},
                  {"content":{"content":"发件人：丙13700000000\\n收件人1：丁13600000000\\n地址：江西省南昌市东湖区紫金城9幢1单元903室\\n产品：\\n全羊 1件"},"senderNick":"小雪","senderType":"user","createTime":3000}
                ]}
                """;
        List<String> texts = pull.extractOrderTexts(json);
        assertEquals(2, texts.size());
    }

    @Test
    void groupChatPullKeepsStaffMessageWhenTypeIsText() {
        OrderGroupChatPullService pull = new OrderGroupChatPullService(
                new OrderImportProperties(), new OrderTextParser(), new com.fasterxml.jackson.databind.ObjectMapper(), null, null, null, null);
        String json = """
                {"messages":[
                  {"text":"发件人：甲13900000000\\n收件人1：乙13800000000\\n地址：浙江省杭州市萧山区瓜沥镇党山路182号\\n产品：\\n全羊 1件","type":"text","createTime":2000}
                ],"result":[]}
                """;
        List<String> texts = pull.extractOrderTexts(json);
        assertEquals(1, texts.size());
        assertTrue(texts.get(0).contains("收件人"));
    }

    @Test
    void groupChatPullSkipsBotAndKeepsLastCustomerMessage() {
        OrderGroupChatPullService pull = new OrderGroupChatPullService(
                new OrderImportProperties(), new OrderTextParser(), new com.fasterxml.jackson.databind.ObjectMapper(), null, null, null, null);
        String orderV1 = "发件人：甲13900000001\\n收件人1：乙13800000001\\n地址：浙江省杭州市萧山区瓜沥镇党山路1号\\n产品：\\n全羊 1件\\n积分到：13900000001";
        String orderV2 = "发件人：甲13900000001\\n收件人1：乙13800000001\\n地址：浙江省杭州市萧山区瓜沥镇党山路182号\\n产品：\\n全羊 2件\\n积分到：13900000001";
        String json = """
                {"messages":[
                  {"text":"%s","senderNick":"小雪","senderType":"user","createTime":1000},
                  {"text":"### 生成发货单结果\\n- 总行数：1","senderNick":"小灵通","senderType":"bot","createTime":1500,"robotCode":"dingxxx"},
                  {"text":"%s","senderNick":"小雪","senderType":"user","createTime":2000}
                ]}
                """.formatted(orderV1, orderV2);
        List<String> texts = pull.extractOrderTexts(json);
        assertEquals(2, texts.size());
        OrderBatch merged = OrderWindowMerger.merge(texts, new OrderTextParser()::parse);
        assertEquals(1, merged.getLines().size());
        assertTrue(merged.getLines().get(0).getRawAddress().contains("党山路182号"));
        assertEquals(0, new BigDecimal("2").compareTo(merged.getLines().get(0).getQuantity()));
    }

    @Test
    void windowKeepsDifferentOrdersAndAppliesCorrection() {
        String first = """
                发件人：甲13900000001
                收件人1：乙13800000001
                地址：浙江省杭州市萧山区瓜沥镇党山路1号
                产品：
                全羊 1件
                积分到：13900000001
                """;
        String second = """
                发件人：甲13900000001
                收件人1：丙13700000001
                地址：江西省南昌市东湖区紫金城9幢1单元903室
                产品：
                全羊 1件
                积分到：13900000001
                """;
        String correction = "把乙13800000001的地址改成浙江省杭州市萧山区瓜沥镇党山路182号";
        OrderBatch merged = OrderWindowMerger.merge(List.of(first, second, first, correction), new OrderTextParser()::parse);
        assertEquals(2, merged.getLines().size());
        assertTrue(merged.getLines().stream().anyMatch(line ->
                "乙".equals(line.getReceiverName()) && line.getRawAddress().contains("党山路182号")));
        assertTrue(merged.getLines().stream().anyMatch(line -> "丙".equals(line.getReceiverName())));
        OrderWindowMerger.CorrectionReply reply = OrderWindowMerger.previewCorrection(
                List.of(first, second), correction, new OrderTextParser()::parse);
        assertTrue(reply.applied());
        assertTrue(reply.message().contains("地址改成了"));
        assertTrue(reply.message().contains("党山路182号"));

        String quoted = first + "\n把之前的订单地址改成福建宁化县中沙镇政府办公1楼";
        OrderBatch quotedMerged = OrderWindowMerger.merge(List.of(first, second, quoted), new OrderTextParser()::parse);
        assertTrue(quotedMerged.getLines().stream().anyMatch(line ->
                "乙".equals(line.getReceiverName()) && line.getRawAddress().contains("宁化县")));
        assertTrue(quotedMerged.getLines().stream().anyMatch(line -> "丙".equals(line.getReceiverName())));
    }

    @Test
    void quotedSecondReceiverPieceChangeUpdatesQuantity() {
        String correction = "这里的第二个收件人的产品 改成2件";
        assertTrue(OrderWindowMerger.isCorrectionMessage(correction));
        OrderBatch merged = OrderWindowMerger.merge(List.of(YANG_SAMPLE, correction), new OrderTextParser()::parse);
        assertEquals(2, merged.getLines().size());
        assertEquals("金福军", merged.getLines().get(0).getReceiverName());
        assertEquals(0, BigDecimal.ONE.compareTo(merged.getLines().get(0).getQuantity()));
        assertEquals("王文", merged.getLines().get(1).getReceiverName());
        assertEquals(0, new BigDecimal("2").compareTo(merged.getLines().get(1).getQuantity()));
        assertEquals("冰碴驹俐全羊", merged.getLines().get(1).getProductName());
        OrderWindowMerger.CorrectionReply reply = OrderWindowMerger.previewCorrection(
                List.of(YANG_SAMPLE), correction, new OrderTextParser()::parse);
        assertTrue(reply.applied());
        assertTrue(reply.message().contains("数量改成了2件"));
    }

    @Test
    void aiCorrectionInstructionUpdatesAddressAndSender() {
        var intent = OrderCorrectionAiAssist.parseResponse("""
                {"intent":"correct","receiverIndex":0,"receiverName":"","receiverMobile":"",
                 "wholeOrder":true,"changes":[{"field":"senderName","value":"李雷"},
                 {"field":"address","value":"福建宁化县中沙镇政府办公1楼"}]}
                """);
        assertTrue(intent.isPresent());
        assertTrue(intent.get().correct());
        List<OrderLine> lines = OrderWindowMerger.snapshot(List.of(YANG_SAMPLE), new OrderTextParser()::parse);
        List<String> ids = OrderWindowMerger.latestOrderIds(List.of(YANG_SAMPLE), new OrderTextParser()::parse);
        List<OrderLine> targets = OrderWindowMerger.selectTargets(lines, intent.get(), ids);
        assertEquals(2, targets.size());
        String json = """
                {"wholeOrder":true,"targets":[
                  {"receiverName":"金福军","receiverMobile":"13757595010"},
                  {"receiverName":"王文","receiverMobile":"17770002626"}],
                 "changes":[{"field":"senderName","value":"李雷"},
                  {"field":"address","value":"福建宁化县中沙镇政府办公1楼"}]}
                """;
        OrderBatch merged = OrderWindowMerger.merge(
                List.of(YANG_SAMPLE, OrderCorrectionAiAssist.MARK + json), new OrderTextParser()::parse);
        assertEquals(2, merged.getLines().size());
        assertTrue(merged.getLines().stream().allMatch(line -> "李雷".equals(line.getSenderName())));
        assertTrue(merged.getLines().stream().allMatch(line -> line.getRawAddress().contains("宁化县")));
        OrderWindowMerger.CorrectionReply reply = OrderWindowMerger.applyInstruction(lines, json, ids);
        assertTrue(reply.applied());
        assertTrue(reply.message().contains("发件人改成了李雷"));
        assertTrue(reply.message().contains("地址改成了"));
    }

    @Test
    void xiangxiangCountyCityStaysDistrictAndTownPlaceIsDeliverable() {
        OrderAddressEngine engine = new OrderAddressEngine(new TestAddressAi());
        OrderLine line = new OrderLine();
        line.setRawAddress("湖南省湘潭市湘乡市金石镇东江亭");
        engine.enrich(line);
        assertEquals("湖南省", line.getProvince());
        assertEquals("湘潭市", line.getCity());
        assertEquals("湘乡市", line.getDistrict());
        assertEquals("金石镇东江亭", line.getDetailAddress());
        assertTrue(line.getAddressStatus() != OrderAddressStatus.BLOCK, line.getAddressNote());
    }

    @Test
    void chongqingShortDistrictAndBareDistrictGetCity() {
        OrderAddressEngine engine = new OrderAddressEngine(new TestAddressAi());
        OrderLine shapingba = new OrderLine();
        shapingba.setRawAddress("重庆市沙坪坝电力小区附97号14");
        engine.enrich(shapingba);
        assertEquals("重庆市", shapingba.getProvince());
        assertEquals("重庆市", shapingba.getCity());
        assertEquals("沙坪坝区", shapingba.getDistrict());
        assertEquals("重庆市沙坪坝区电力小区附97号14", shapingba.getFullAddress());
        assertTrue(shapingba.getAddressStatus() != OrderAddressStatus.BLOCK, shapingba.getAddressNote());

        OrderLine jiulongpo = new OrderLine();
        jiulongpo.setRawAddress("九龙坡区黄桷坪处美林苑D120");
        engine.enrich(jiulongpo);
        assertEquals("重庆市", jiulongpo.getProvince());
        assertEquals("重庆市", jiulongpo.getCity());
        assertEquals("九龙坡区", jiulongpo.getDistrict());
        assertEquals("重庆市九龙坡区黄桷坪处美林苑D120", jiulongpo.getFullAddress());
        assertTrue(jiulongpo.getAddressStatus() != OrderAddressStatus.BLOCK, jiulongpo.getAddressNote());
    }

    @Test
    void completedExcelMarksFilledRowAndAddsRemarkColumn() throws Exception {
        byte[] source;
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet();
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("收件人");
            header.createCell(1).setCellValue("邮寄地址");
            header.createCell(2).setCellValue("产品名称");
            header.createCell(3).setCellValue("数量");
            Row data = sheet.createRow(1);
            data.createCell(0).setCellValue("张三");
            data.createCell(1).setCellValue("福建宁化县中沙镇政府办公1楼");
            data.createCell(2).setCellValue("全羊");
            data.createCell(3).setCellValue(1);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            wb.write(out);
            source = out.toByteArray();
        }
        OrderFileContentParser parser = new OrderFileContentParser(new OrderShipSheetParser(), new OrderTextParser());
        OrderBatch batch = parser.parseOrderBatch(source);
        assertEquals(1, batch.getLines().size());
        new OrderAddressEngine(new TestAddressAi()).enrichAll(batch);
        OrderShipExcelReply reply = new OrderShipExcelReply(
                parser, new OrderAddressEngine(new TestAddressAi()), null, new OrderShipCompletedImageRenderer());
        byte[] written = reply.writeBack(source, batch);
        DataFormatter fmt = new DataFormatter();
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(written))) {
            Row header = wb.getSheetAt(0).getRow(0);
            Row data = wb.getSheetAt(0).getRow(1);
            String headers = fmt.formatCellValue(header.getCell(4));
            assertEquals("信息备注", headers);
            assertTrue(fmt.formatCellValue(data.getCell(1)).contains("三明市"));
            assertTrue(fmt.formatCellValue(data.getCell(4)).contains("三明市"));
            assertEquals(FillPatternType.SOLID_FOREGROUND, data.getCell(1).getCellStyle().getFillPattern());
            assertEquals(IndexedColors.LIGHT_YELLOW.getIndex(), data.getCell(1).getCellStyle().getFillForegroundColor());
        }
        byte[] png = new OrderShipCompletedImageRenderer().render(batch);
        assertTrue(png.length > 32);
        assertEquals("地址：已补城市「三明市」", OrderShipExcelReply.remarkOf(batch.getLines().get(0)));
    }

    @Test
    void shipSheetMergesSameReceiverAndKeepsServiceTitle() throws Exception {
        byte[] template;
        try (InputStream in = new ClassPathResource("order-templates/ship-sheet3.xlsx").getInputStream()) {
            template = in.readAllBytes();
        }
        OrderBatch parsed = new OrderShipSheetParser().parse(template);
        assertEquals("发货单-线下客服丹丹-李巧玉", parsed.getSheetTitle());
        parsed.setSalesperson("小巴依4000005181");
        byte[] written = new OrderExcelWriter().writeShipSheet(parsed);
        DataFormatter fmt = new DataFormatter();
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(written))) {
            Sheet sheet = wb.getSheet("Sheet3");
            String title = fmt.formatCellValue(sheet.getRow(0).getCell(0));
            assertEquals("发货单-线下客服丹丹-李巧玉", title);
            assertEquals("1", fmt.formatCellValue(sheet.getRow(2).getCell(0)));
            assertEquals("乳羔羊全羊", fmt.formatCellValue(sheet.getRow(2).getCell(6)));
            assertEquals("新疆胡杨鸽", fmt.formatCellValue(sheet.getRow(3).getCell(6)));
            assertEquals("", fmt.formatCellValue(sheet.getRow(3).getCell(3)));
            boolean mergedReceiver = false;
            for (CellRangeAddress region : sheet.getMergedRegions()) {
                if (region.getFirstRow() == 2 && region.getLastRow() == 3
                        && region.getFirstColumn() == 3 && region.getLastColumn() == 3) {
                    mergedReceiver = true;
                }
            }
            assertTrue(mergedReceiver);
        }
    }

    @Test
    void ninghuaAddressFillsSanmingCity() {
        OrderAddressEngine engine = new OrderAddressEngine(new TestAddressAi());
        OrderLine line = new OrderLine();
        line.setRawAddress("福建宁化县中沙镇政府办公1楼");
        engine.enrich(line);
        assertEquals("福建省", line.getProvince());
        assertEquals("三明市", line.getCity());
        assertEquals("宁化县", line.getDistrict());
        assertTrue(line.getAddressStatus() != OrderAddressStatus.BLOCK);
    }

    @Test
    void orderTextAiParsesStructuredJson() {
        Optional<OrderBatch> batch = OrderTextAiAssist.parseResponse("""
                {"ok":true,"payTime":"10:00","memberMobile":"13900000000","salesperson":"小雪",
                 "lines":[{"seq":1,"senderName":"甲","senderMobile":"13900000000",
                 "receiverName":"乙","receiverMobile":"13800000000",
                 "rawAddress":"浙江省杭州市萧山区瓜沥镇党山路182号",
                 "productName":"全羊","quantity":1}]}
                """);
        assertTrue(batch.isPresent());
        assertEquals(1, batch.get().getLines().size());
        assertEquals("全羊", batch.get().getLines().get(0).getProductName());
        assertEquals("小雪", batch.get().getSalesperson());
        assertEquals("", batch.get().getCustomerKind());

        Optional<OrderBatch> retail = OrderTextAiAssist.parseResponse("""
                {"ok":true,"kind":"散客","salesperson":"羊小妮",
                 "lines":[{"receiverName":"苏先生","productName":"小羯羊精选","quantity":2}]}
                """);
        assertTrue(retail.isPresent());
        assertEquals("retail", retail.get().getCustomerKind());
        assertEquals("羊小妮", retail.get().getSalesperson());

        Optional<OrderBatch> wholesale = OrderTextAiAssist.parseResponse("""
                {"ok":true,"kind":"wholesale","lines":[{"receiverName":"甲","productName":"全羊","quantity":1}]}
                """);
        assertEquals("wholesale", wholesale.get().getCustomerKind());
    }

    @Test
    void goodsCodeMatchesByProductName() {
        List<com.base.admin.service.DebaoPopClient.SysGoods> catalog = List.of(
                new com.base.admin.service.DebaoPopClient.SysGoods(1L, "G001", "冰碴驹俐全羊", "全羊", "1只",
                        new java.math.BigDecimal("199")),
                new com.base.admin.service.DebaoPopClient.SysGoods(2L, "G002", "大号泡沫箱装肉品", "泡沫箱", "",
                        null)
        );
        OrderGoodsCodeService.MatchResult hit = OrderGoodsCodeService.match("冰碴驹俐全羊", catalog);
        assertTrue(hit.goods() != null);
        assertEquals("G001", hit.goods().goodsCode());

        OrderGoodsCodeService.MatchResult miss = OrderGoodsCodeService.match("不存在的品", catalog);
        assertTrue(miss.goods() == null);
    }

    @Test
    void fileParserTurnsPlainTextAndExcelIntoOrderText() throws Exception {
        OrderFileContentParser parser = new OrderFileContentParser(new OrderShipSheetParser(), new OrderTextParser());
        String sample = """
                发件人：甲13900000001
                收件人1：乙13800000001
                地址：浙江省杭州市萧山区瓜沥镇党山路1号
                产品：
                全羊 1件
                积分到：13900000001
                """;
        List<String> fromTxt = parser.parseToOrderTexts("订单.txt", sample.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(1, fromTxt.size());
        assertTrue(fromTxt.get(0).contains("收件人"));

        org.apache.poi.xssf.usermodel.XSSFWorkbook wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook();
        var sheet = wb.createSheet("订单");
        var header = sheet.createRow(0);
        header.createCell(0).setCellValue("发件人");
        header.createCell(1).setCellValue("电话");
        header.createCell(2).setCellValue("收件人");
        header.createCell(3).setCellValue("电话");
        header.createCell(4).setCellValue("地址");
        header.createCell(5).setCellValue("产品");
        header.createCell(6).setCellValue("数量");
        var row = sheet.createRow(1);
        row.createCell(0).setCellValue("甲");
        row.createCell(1).setCellValue("13900000001");
        row.createCell(2).setCellValue("乙");
        row.createCell(3).setCellValue("13800000001");
        row.createCell(4).setCellValue("浙江省杭州市萧山区瓜沥镇党山路1号");
        row.createCell(5).setCellValue("全羊");
        row.createCell(6).setCellValue("2");
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        wb.write(out);
        wb.close();
        List<String> fromXlsx = parser.parseToOrderTexts("订单.xlsx", out.toByteArray());
        assertFalse(fromXlsx.isEmpty());
        assertTrue(fromXlsx.get(0).contains("党山路1号"));
        assertTrue(fromXlsx.get(0).contains("全羊"));
        assertTrue(fromXlsx.get(0).contains("2件"));
    }

    @Test
    void groupChatPullResolvesLocalDwsCoreOnWindows() {
        String os = System.getProperty("os.name", "").toLowerCase();
        if (!os.contains("win")) {
            return;
        }
        OrderImportProperties props = new OrderImportProperties();
        props.setChatPullCommand("auto");
        OrderGroupChatPullService pull = new OrderGroupChatPullService(
                props, new OrderTextParser(), new com.fasterxml.jackson.databind.ObjectMapper(), null, null, null, null);
        String exe = pull.resolveDwsExecutable();
        assertTrue(exe != null && !exe.isBlank());
        // 本机有 qwenworkcn 时，应解析到 dws-core，而不是裸 dws
        String home = System.getenv("USERPROFILE");
        if (home != null) {
            java.nio.file.Path core = java.nio.file.Path.of(home,
                    ".qwenworkcn", "bin", "ext", "dws-core-windows-amd64.exe");
            if (java.nio.file.Files.isRegularFile(core)) {
                assertTrue(exe.replace('\\', '/').toLowerCase().contains("dws-core-windows"),
                        "expected dws-core, got " + exe);
            }
        }
    }

    @Test
    void productSummaryBuildsExcelAndPortraitPng() throws Exception {
        OrderLine a = new OrderLine();
        a.setProductName("冰碴驹俐全羊");
        a.setQuantity(new BigDecimal("4"));
        OrderLine b = new OrderLine();
        b.setProductName("新疆胡杨鸽");
        b.setQuantity(new BigDecimal("5"));
        OrderLine c = new OrderLine();
        c.setProductName("乳羔羊全羊(南疆)");
        c.setQuantity(new BigDecimal("2"));
        c.setRemark("小票");

        OrderProductSummarySheet sheet = OrderProductSummarySheet.fromLines(List.of(a, b, c), "2026-12-11", "A");
        assertEquals("2026.12.11A", sheet.periodLabel());
        assertEquals("上午", sheet.periodSubLabel());
        assertEquals(0, new BigDecimal("11").compareTo(sheet.grandTotal().total()));
        assertEquals(0, new BigDecimal("4").compareTo(
                sheet.rows().stream().filter(r -> r.displayName().equals("冰碴驹俐全羊")).findFirst().orElseThrow()
                        .qty().a4Qty()));
        assertEquals(0, new BigDecimal("2").compareTo(
                sheet.rows().stream().filter(r -> r.displayName().contains("南疆")).findFirst().orElseThrow()
                        .qty().ticketQty()));

        byte[] xlsx = new OrderProductSummaryExcelWriter().write(sheet);
        assertTrue(xlsx.length > 100);
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(xlsx))) {
            Sheet s = wb.getSheetAt(0);
            assertEquals("小巴依客服部", s.getRow(0).getCell(1).getStringCellValue());
            assertEquals("2026.12.11A", s.getRow(1).getCell(1).getStringCellValue());
            boolean dataMerged = false;
            boolean totalMerged = false;
            for (int i = 0; i < s.getNumMergedRegions(); i++) {
                CellRangeAddress region = s.getMergedRegion(i);
                if (region.getFirstColumn() == 1 && region.getLastColumn() == 3 && region.getFirstRow() == region.getLastRow()) {
                    Row row = s.getRow(region.getFirstRow());
                    if (row != null && row.getCell(0) != null
                            && "冰碴驹俐全羊".equals(row.getCell(0).getStringCellValue())) {
                        dataMerged = true;
                        assertEquals(4d, row.getCell(1).getNumericCellValue());
                    }
                    if (row != null && row.getCell(0) != null && "总件数".equals(row.getCell(0).getStringCellValue())) {
                        totalMerged = true;
                        assertEquals(11d, row.getCell(1).getNumericCellValue());
                    }
                }
            }
            assertTrue(dataMerged);
            assertTrue(totalMerged);
        }

        byte[] png = new OrderProductSummaryImageRenderer().renderPng(sheet);
        assertTrue(png.length > 500);
        assertEquals((byte) 0x89, png[0]);
        assertEquals((byte) 0x50, png[1]);
    }

    @Test
    void shipSheetScreenshotKeepsEveryRowForReportReviewAndErp() {
        OrderFileContentParser parser = new OrderFileContentParser(new OrderShipSheetParser(), new OrderTextParser());
        String labeled = """
                发件人：刘闯13289325555
                收件人：俞老师15355445609
                地址：浙江省杭州市西湖区星洲花园33号
                产品：
                乳羔羊全羊 2件

                发件人：刘闯13289325555
                收件人：周政15074015576
                地址：湖南省岳阳市临湘市云湖水岸3栋1502
                产品：
                草膘牛精选 1件
                营业员：颖儿
                """;
        List<String> texts = parser.parseRecognizedText(labeled);
        OrderBatch merged = OrderWindowMerger.merge(texts, new OrderTextParser()::parse);
        assertTrue(merged.getLines().stream().anyMatch(line ->
                "俞老师".equals(line.getReceiverName()) && "乳羔羊全羊".equals(line.getProductName())
                        && new BigDecimal("2").compareTo(line.getQuantity()) == 0));
        assertTrue(merged.getLines().stream().anyMatch(line ->
                "周政".equals(line.getReceiverName()) && "草膘牛精选".equals(line.getProductName())));

        String table = """
                序号\t发件人\t电话\t收件人\t电话\t邮寄地址\t产品名称\t数量
                1\t刘闯\t13289325555\t俞老师\t15355445609\t浙江省杭州市西湖区星洲花园33号\t乳羔羊全羊\t2
                2\t刘闯\t13289325555\t周政\t15074015576\t湖南省岳阳市临湘市云湖水岸3栋1502\t新疆胡杨鸽\t3
                营业员：颖儿
                """;
        List<String> fromTable = parser.parseRecognizedText(table);
        assertTrue(fromTable.stream().anyMatch(text -> text.contains("营业员：颖儿")));
        OrderBatch fromGrid = OrderWindowMerger.merge(fromTable, new OrderTextParser()::parse);
        assertTrue(fromGrid.getLines().stream().anyMatch(line ->
                "乳羔羊全羊".equals(line.getProductName()) && new BigDecimal("2").compareTo(line.getQuantity()) == 0));
        assertTrue(fromGrid.getLines().stream().anyMatch(line ->
                "新疆胡杨鸽".equals(line.getProductName()) && new BigDecimal("3").compareTo(line.getQuantity()) == 0));
        assertEquals("颖儿", fromGrid.getSalesperson());
    }

    @Test
    void correctingOneCollectedReceiverRewritesOnlyThatBlock() {
        OrderCollectedTextRewriter.Snapshot before = new OrderCollectedTextRewriter.Snapshot(
                "小巴依", "4000005181", "邹敏", "15873356997",
                "湖南省株洲市荷塘区月塘街道财富世家一栋二单元一楼",
                "乳羔羊全羊", "3", "初儿", "", "3999989429", "收件人：王丽");
        OrderCollectedTextRewriter.Snapshot after = new OrderCollectedTextRewriter.Snapshot(
                "小巴依", "4000005181", "邹敏", "15873356998",
                "湖南省株洲市荷塘区月塘街道财富世家二栋",
                "草饲牛精选", "2", "初儿", "", "3999989429", "改后备注");
        String text = """
                发件人：小巴依4000005181
                收件人1：郭兴元15991856206
                地址：陕西省西安市雁塔区
                产品：
                草饲牛精选 1件
                收件人2：邹敏15873356997
                地址：湖南省株洲市荷塘区月塘街道财富世家一栋二单元一楼
                产品：
                乳羔羊全羊 3件
                备注：收件人：王丽
                营业员：初儿
                积分到：3999989429
                """;
        String rewritten = OrderCollectedTextRewriter.rewrite(text, before, after);
        assertTrue(rewritten.contains("收件人1：郭兴元15991856206"));
        assertTrue(rewritten.contains("陕西省西安市雁塔区"));
        assertTrue(rewritten.contains("草饲牛精选 1件"));
        assertTrue(rewritten.contains("收件人2：邹敏15873356998"));
        assertTrue(rewritten.contains("财富世家二栋"));
        assertTrue(rewritten.contains("草饲牛精选 2件"));
        assertTrue(rewritten.contains("备注：改后备注"));
        assertFalse(rewritten.contains("乳羔羊全羊"));
        assertFalse(rewritten.contains("15873356997"));
        assertTrue(rewritten.contains("营业员：初儿"));
        assertTrue(rewritten.contains("积分到：3999989429"));
    }

    @Test
    void offlineKeFuShipSheetScreenshotParsesRowsNotTheSummary() {
        OrderFileContentParser parser = new OrderFileContentParser(new OrderShipSheetParser(), new OrderTextParser());
        String grid = """
                发货单-线下客服初儿
                序号\t发件人\t电话\t收件人\t电话\t收货地址\t产品名称\t单价\t数量\t金额\t备注
                1\t小巴依\t4000005181\t郭兴元\t15991856206\t陕西省西安市雁塔区曲江街道兰亭南街三渔枫丹小区9号楼10904室 收件人：王丽彩\t草饲牛精选\t899\t1\t899\t
                2\t小巴依\t4000005181\t邹敏\t15873356997\t湖南省株洲市荷塘区月塘街道财富世家一栋二单元一楼 收件人：王丽\t乳羔羊全羊\t899\t3\t2697\t
                29\t小巴依\t4000005181\t王志岐\t15769457887\t新疆维吾尔自治区昌吉回族自治州准东经济技术开发区彩北产业园北屯路28号华电北\t草饲牛精选\t899\t1\t899\t哈泥提
                草饲牛精选 34件, 乳羔羊全羊 27件; 共计应付20285, 积分到:3999989429
                """;
        assertOfflineSheet(parser, grid);

        String markdown = """
                发货单-线下客服初儿
                | 序号 | 发件人 | 电话 | 收件人 | 电话 | 收货地址 | 产品名称 | 单价 | 数量 | 金额 | 备注 |
                | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
                | 1 | 小巴依 | 4000005181 | 郭兴元 | 15991856206 | 陕西省西安市雁塔区曲江街道兰亭南街三渔枫丹小区9号楼10904室 收件人：王丽彩 | 草饲牛精选 | 899 | 1 | 899 | |
                | 2 | 小巴依 | 4000005181 | 邹敏 | 15873356997 | 湖南省株洲市荷塘区月塘街道财富世家一栋二单元一楼 收件人：王丽 | 乳羔羊全羊 | 899 | 3 | 2697 | |
                | 29 | 小巴依 | 4000005181 | 王志岐 | 15769457887 | 新疆维吾尔自治区昌吉回族自治州准东经济技术开发区彩北产业园北屯路28号华电北 | 草饲牛精选 | 899 | 1 | 899 | 哈泥提 |
                草饲牛精选 34件, 乳羔羊全羊 27件; 共计应付20285, 积分到:3999989429
                """;
        assertOfflineSheet(parser, markdown);
    }

    private static void assertOfflineSheet(OrderFileContentParser parser, String grid) {
        List<String> texts = parser.parseRecognizedText(grid);
        assertFalse(texts.isEmpty());
        assertTrue(texts.stream().anyMatch(text -> text.contains("积分到：3999989429")));
        assertTrue(texts.stream().anyMatch(text -> text.contains("营业员：初儿")));
        OrderBatch batch = OrderWindowMerger.merge(texts, new OrderTextParser()::parse);
        assertEquals("3999989429", batch.getMemberMobile());
        assertEquals("初儿", batch.getSalesperson());
        assertEquals(3, batch.getLines().size());
        assertTrue(batch.getLines().stream().anyMatch(line ->
                "郭兴元".equals(line.getReceiverName())
                        && "草饲牛精选".equals(line.getProductName())
                        && new BigDecimal("1").compareTo(line.getQuantity()) == 0
                        && line.getRawAddress().contains("雁塔区")
                        && line.getRawAddress().contains("收件人：王丽彩")));
        assertTrue(batch.getLines().stream().anyMatch(line ->
                "邹敏".equals(line.getReceiverName())
                        && "乳羔羊全羊".equals(line.getProductName())
                        && line.getRawAddress().contains("收件人：王丽")
                        && new BigDecimal("3").compareTo(line.getQuantity()) == 0));
        assertTrue(batch.getLines().stream().anyMatch(line ->
                "王志岐".equals(line.getReceiverName())
                        && line.getRemark() != null && line.getRemark().contains("哈泥提")
                        && new BigDecimal("1").compareTo(line.getQuantity()) == 0));
        assertTrue(batch.getLines().stream().noneMatch(line ->
                line.getQuantity() != null && new BigDecimal("34").compareTo(line.getQuantity()) == 0));
    }

    @Test
    void salesAndMemberStayOnEveryCollectedLineAndProductLeavesTheAddress() {
        String text = """
                发件人：小巴依4000005181
                收件人1：郭兴元15991856206
                地址：陕西省西安市雁塔区曲江街道兰亭南街9号楼10904室 收件人：王丽彩 草饲牛精选 899 1 899
                产品：
                草饲牛精选 1件
                积分到：韩新刚15578870101
                营业员：初儿
                """;
        OrderBatch batch = new OrderTextParser().parse(text);
        assertEquals(1, batch.getLines().size());
        OrderLine line = batch.getLines().get(0);
        assertEquals("初儿", line.getSalesperson());
        assertEquals("韩新刚", line.getMemberName());
        assertEquals("15578870101", line.getBuyerNick());
        assertEquals("草饲牛精选", line.getProductName());
        assertTrue(line.getRawAddress().contains("收件人：王丽彩"), line.getRawAddress());
        assertFalse(line.getRawAddress().contains("草饲牛精选"), line.getRawAddress());
        assertEquals("初儿", batch.getSalesperson());
        assertEquals("15578870101", batch.getMemberMobile());
    }

    @Test
    void receiverNoteStaysInAddressWhenProductAndQuantityAreRemoved() {
        assertEquals("陕西省西安市雁塔区兰亭南街9号楼10904室 收件人：王丽彩",
                OrderTextParser.cutProduct(
                        "陕西省西安市雁塔区兰亭南街9号楼10904室 草饲牛精选 1 收件人：王丽彩",
                        "草饲牛精选"));
        OrderFileContentParser parser = new OrderFileContentParser(new OrderShipSheetParser(), new OrderTextParser());
        String table = """
                序号\t发件人\t电话\t收货人\t电话\t收货地址\t产品名称\t单价\t数量\t金额\t备注
                1\t小巴依\t4000005181\t郭兴元\t15991856206\t陕西省西安市雁塔区兰亭南街9号楼10904室\t草饲牛精选\t899\t1\t899\t收件人：王丽彩
                2\t小巴依\t4000005181\t王志岐\t15769457887\t新疆喀什\t草饲牛精选\t899\t1\t899\t哈泥提
                """;
        OrderBatch batch = OrderWindowMerger.merge(parser.parseRecognizedText(table), new OrderTextParser()::parse);
        OrderLine first = batch.getLines().get(0);
        assertTrue(first.getRawAddress().contains("10904室"), first.getRawAddress());
        assertTrue(first.getRawAddress().contains("收件人：王丽彩"), first.getRawAddress());
        assertFalse(first.getRawAddress().contains("草饲牛精选"), first.getRawAddress());
        assertEquals("草饲牛精选", first.getProductName());
        OrderLine second = batch.getLines().get(1);
        assertEquals("哈泥提", second.getRemark());
        assertFalse(second.getRawAddress().contains("收件人"), second.getRawAddress());

        String labeled = """
                发件人：小巴依4000005181
                收件人1：郭兴元15991856206
                地址：陕西省西安市雁塔区兰亭南街9号楼10904室
                收件人：王丽彩
                产品：
                草饲牛精选 1件
                """;
        OrderBatch parsed = new OrderTextParser().parse(labeled);
        assertEquals(1, parsed.getLines().size());
        assertEquals("郭兴元", parsed.getLines().get(0).getReceiverName());
        assertTrue(parsed.getLines().get(0).getRawAddress().contains("收件人：王丽彩"),
                parsed.getLines().get(0).getRawAddress());
    }

    @Test
    void addressTailStaysAfterDistrictCompletion() {
        String[] asked = {""};
        OrderAddressAiAssist assist = new OrderAddressAiAssist(null, new com.fasterxml.jackson.databind.ObjectMapper()) {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public java.util.Optional<AdminFill> completeAdmin(String rawAddress, String province, String city,
                                                               String district, String detail) {
                asked[0] = rawAddress == null ? "" : rawAddress;
                if (asked[0].contains("收件人")) {
                    return java.util.Optional.empty();
                }
                return java.util.Optional.of(new AdminFill("陕西省", "西安市", "雁塔区", "ok"));
            }
        };
        OrderAddressEngine engine = new OrderAddressEngine(assist);
        OrderLine line = new OrderLine();
        line.setRawAddress("陕西省西安市雁塔区曲江街道兰亭南街三渔枫丹小区9号楼10904室 收件人：王丽彩");
        engine.enrich(line);
        assertFalse(asked[0].contains("收件人"), asked[0]);
        assertTrue(line.getFullAddress().contains("雁塔区"), line.getFullAddress());
        assertTrue(line.getFullAddress().contains("收件人：王丽彩"), line.getFullAddress());
        assertTrue(line.getDetailAddress().contains("收件人：王丽彩"), line.getDetailAddress());
        assertTrue(line.importable(), line.getAddressNote());
    }

    @Test
    void gluedNameAndMobileStillKeepsReceiverNoteInAddress() {
        OrderFileContentParser parser = new OrderFileContentParser(new OrderShipSheetParser(), new OrderTextParser());
        String photo = """
                发货单-线下客服初儿
                序号 发件人 电话 收货人 电话 收货地址 产品名称 单价 数量 金额 备注
                1 小巴依4000005181 郭兴元15991856206 陕西省西安市雁塔区曲江街道兰亭南街9号楼10904室 收件人：王丽彩 草饲牛精选 899 1 899
                积分到:3999989429
                """;
        List<String> texts = parser.parseRecognizedText(photo);
        assertTrue(texts.stream().allMatch(OrderFileContentParser::isStructuredOrder), texts.toString());
        OrderBatch batch = OrderWindowMerger.merge(texts, new OrderTextParser()::parse);
        assertEquals(1, batch.getLines().size());
        OrderLine line = batch.getLines().get(0);
        assertEquals("郭兴元", line.getReceiverName());
        assertEquals("15991856206", line.getReceiverMobile());
        assertEquals("小巴依", line.getSenderName());
        assertTrue(line.getRawAddress().contains("收件人：王丽彩"), line.getRawAddress());
        assertEquals("草饲牛精选", line.getProductName());
    }

    @Test
    void photographedShipSheetWithSpacesStillCollectsEachRow() {
        OrderFileContentParser parser = new OrderFileContentParser(new OrderShipSheetParser(), new OrderTextParser());
        String photo = """
                发货单-线下客服初儿
                序号 发件人 电话 收货人 电话 收货地址 产品名称 单价 数量 金额 备注
                1 小巴依 4000005181 郭兴元 15991856206 陕西省西安市雁塔区曲江街道兰亭南街三渔枫丹小区9号楼10904室 收件人：王丽彩 草饲牛精选 899 1 899
                2 小巴依 4000005181 邹敏 15873356997 湖南省株洲市荷塘区月塘街道财富世家
                一栋二单元一楼 收件人：王丽 乳羔羊全羊 899 3 2697
                29 小巴依 4000005181 王志岐 15769457887 新疆维吾尔自治区昌吉回族自治州准东经济技术开发区彩北产业园北屯路28号华电北 草饲牛精选 899 1 899 哈泥提
                草饲牛精选 34件, 乳羔羊全羊 27件; 共计应付20285, 积分到:3999989429
                """;
        assertOfflineSheet(parser, photo);
    }

    @Test
    void multiRowSheetIsNotReplacedByAShorterModelParse() {
        OrderTextAiAssist ai = new OrderTextAiAssist(null, new com.fasterxml.jackson.databind.ObjectMapper()) {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public java.util.Optional<OrderBatch> parse(String text) {
                OrderLine line = new OrderLine();
                line.setReceiverName("郭兴元");
                line.setReceiverMobile("15991856206");
                line.setRawAddress("陕西省西安市雁塔区");
                line.setProductName("草饲牛精选");
                line.setQuantity(BigDecimal.ONE);
                OrderBatch one = new OrderBatch();
                one.setLines(java.util.List.of(line));
                return java.util.Optional.of(one);
            }
        };
        OrderGroupMentionCollector collector = new OrderGroupMentionCollector(
                null, null, null, new OrderTextParser(), ai, null, null);
        String body = """
                发件人：小巴依4000005181
                收件人1：郭兴元15991856206
                地址：陕西省西安市雁塔区曲江街道
                产品：
                草饲牛精选 1件
                收件人2：邹敏15873356997
                地址：湖南省株洲市荷塘区月塘街道
                产品：
                乳羔羊全羊 3件
                营业员：初儿
                """;
        String kept = collector.prepareMentionText(body);
        assertTrue(kept.contains("邹敏"), kept);
        assertTrue(kept.contains("乳羔羊全羊 3件"), kept);
        assertTrue(kept.contains("营业员：初儿"), kept);
    }

    @Test
    void erpDownloadGroupsMustMatchImportRuleKeyword() {
        assertTrue(OrderImportConfigService.matchesImportRule("沙番下单群", java.util.List.of("沙番", "杭州下单")));
        assertFalse(OrderImportConfigService.matchesImportRule("闲聊群", java.util.List.of("沙番", "杭州下单")));
        assertFalse(OrderImportConfigService.matchesImportRule("沙番下单群", java.util.List.of("", "  ")));
        assertFalse(OrderImportConfigService.matchesImportRule("", java.util.List.of("沙番")));
    }

    @Test
    void reportUsesCurrentDebaoGoodsName() {
        OrderLine line = new OrderLine();
        line.setProductName("乳羔羊全羊");
        line.setQuantity(new BigDecimal("3"));
        OrderLine extra = new OrderLine();
        extra.setProductName("新出的羊排");
        extra.setQuantity(new BigDecimal("2"));
        OrderProductSummarySheet sheet = OrderProductSummarySheet.fromLines(
                List.of(line, extra), "2026-12-15", "A",
                Map.of("乳羔羊全羊", "乳羔羊全羊（新）"));
        assertEquals("金羯羊全羊", sheet.rows().get(0).displayName());
        assertEquals("追风驹俐全羊", sheet.rows().get(2).displayName());
        assertTrue(sheet.rows().stream().anyMatch(r -> "乳羔羊全羊".equals(r.displayName())
                && new BigDecimal("3").compareTo(r.qty().total()) == 0));
        assertTrue(sheet.rows().stream().anyMatch(r -> "小巴依羊鲜鲜".equals(r.displayName()) && r.qty().blank()));
        OrderProductSummarySheet.Row added = sheet.rows().get(sheet.rows().size() - 1);
        assertEquals("新出的羊排", added.displayName());
        assertEquals(0, new BigDecimal("2").compareTo(added.qty().total()));
        assertTrue(added.extra());
        OrderLine pure = new OrderLine();
        pure.setProductName("小羯羊羊腿纯肉");
        pure.setQuantity(new BigDecimal("1"));
        OrderLine meat = new OrderLine();
        meat.setProductName("小羯羊精品羊腿肉");
        meat.setQuantity(new BigDecimal("2"));
        OrderLine leg = new OrderLine();
        leg.setProductName("小羯羊精品羊腿");
        leg.setQuantity(new BigDecimal("4"));
        OrderProductSummarySheet sheep = OrderProductSummarySheet.fromLines(
                List.of(pure, meat, leg), "2026-12-18", "B");
        assertTrue(sheep.rows().stream().noneMatch(r -> "小羯羊羊腿纯肉".equals(r.displayName())));
        assertTrue(sheep.rows().stream().anyMatch(r -> "小羯羊精品羊腿肉".equals(r.displayName())
                && new BigDecimal("3").compareTo(r.qty().total()) == 0));
        assertTrue(sheep.rows().stream().anyMatch(r -> "小羯羊精品羊腿".equals(r.displayName())
                && new BigDecimal("4").compareTo(r.qty().total()) == 0));
        assertEquals("小羯羊精品羊腿肉", OrderProductSummaryCatalog.collectedName("小羯羊·羊腿纯肉"));
        assertEquals("小羯羊精品羊腿", OrderProductSummaryCatalog.match("小羯羊精品羊腿").displayName());
        assertEquals("download", OrderErpAssistRobotHandler.groupWakeAction("下载ERP"));
        assertEquals("product", OrderErpAssistRobotHandler.groupWakeAction("报单"));
        assertEquals("product", OrderErpAssistRobotHandler.groupWakeAction("时段报单"));
        assertEquals("snapshot", OrderErpAssistRobotHandler.groupWakeAction("审单"));
        assertEquals("", OrderErpAssistRobotHandler.groupWakeAction("收件人：潘雪梅 地址：襄阳 产品：乳羔羊全羊 1件"));
        assertFalse(OrderErpAssistRobotHandler.groupWakeDaily("报单"));
        assertFalse(OrderErpAssistRobotHandler.groupWakeDaily("时段报单"));
        assertTrue(OrderErpAssistRobotHandler.groupWakeDaily("一天报单"));
        assertTrue(OrderErpAssistRobotHandler.sameParty("潘雪梅", "13871061923", "潘雪梅", "13871061923"));
        assertFalse(OrderErpAssistRobotHandler.sameParty("小巴依", "4000005181", "潘雪梅", "13871061923"));
    }

    @Test
    void productSummaryDailyLabelIsFullDay() throws Exception {
        OrderLine a = new OrderLine();
        a.setProductName("冰碴驹俐全羊");
        a.setQuantity(new BigDecimal("4"));
        OrderLine b = new OrderLine();
        b.setProductName("新疆胡杨鸽");
        b.setQuantity(new BigDecimal("5"));
        OrderProductSummarySheet sheet = OrderProductSummarySheet.fromLinesDaily(List.of(a, b), "2026-12-11");
        assertEquals("2026.12.11", sheet.periodLabel());
        assertEquals("全天", sheet.periodSubLabel());
        assertEquals("上午", OrderProductSummarySheet.periodSubLabel("A"));
        assertEquals("下午", OrderProductSummarySheet.periodSubLabel("B"));
        assertEquals(0, new BigDecimal("9").compareTo(sheet.grandTotal().total()));
        byte[] xlsx = new OrderProductSummaryExcelWriter().write(sheet);
        byte[] png = new OrderProductSummaryImageRenderer().renderPng(sheet);
        assertTrue(xlsx.length > 100);
        assertTrue(png.length > 500);
    }

    @Test
    void logisticsUtteranceParserExtractsOrderShopReceiverMobileStaff() {
        String sample = """
                SO281A0902211948 吾悦店-精品 黎晶晶 13114096414 家门口@王秀茹 电话无人接听 请尽快联系取件冷冻储存，SO281A0902710366 河北路店-精品 高先生 已签收 21
                @何霞 电话无人接听 请尽快联系取件冷冻储存， SO281A0902929669 天猫 杨宝珍 15623463157-6826 已签收 8栋多多
                @龙岚 电话无人接听 请尽快联系取件冷冻储存
                """;
        assertTrue(OrderLogisticsUtteranceParser.looksLikeLogisticsUtterance(sample));
        var list = OrderLogisticsUtteranceParser.parseAll(sample);
        assertEquals(3, list.size());
        assertEquals("SO281A0902211948", list.get(0).orderNo());
        assertEquals("吾悦店-精品", list.get(0).shopOrChannel());
        assertEquals("黎晶晶", list.get(0).receiverName());
        assertEquals("13114096414", list.get(0).mobile());
        assertEquals("家门口", list.get(0).placeHint());
        assertEquals("王秀茹", list.get(0).staffName());
        assertTrue(list.get(0).sceneHint().contains("电话无人接听"));

        assertEquals("SO281A0902710366", list.get(1).orderNo());
        assertEquals("高先生", list.get(1).receiverName());
        assertEquals("已签收", list.get(1).deliveryStatus());
        assertEquals("何霞", list.get(1).staffName());

        assertEquals("SO281A0902929669", list.get(2).orderNo());
        assertEquals("天猫", list.get(2).shopOrChannel());
        assertEquals("杨宝珍", list.get(2).receiverName());
        assertEquals("15623463157", list.get(2).mobile());
        assertEquals("6826", list.get(2).mobileExt());
        assertEquals("8栋多多", list.get(2).placeHint());
        assertEquals("龙岚", list.get(2).staffName());
    }

    @Test
    void logisticsScriptFollowsFourScenesAndKeepsOnlyTheAskedOrder() throws Exception {
        var drop = OrderTraceReplyAiAssist.parseScene("""
                {"intent":"UNATTENDED_DROP","place":"家门口","proxyWho":"","buyerName":""}
                """);
        assertTrue(drop.isPresent());
        assertEquals("UNATTENDED_DROP", drop.get().intent());
        String placed = OrderTraceReplyAiAssist.renderReply(
                drop.get().intent(), "黎晶晶", "全羊", drop.get().place(), "", "");
        assertTrue(placed.contains("您为【黎晶晶】购买的【全羊】"));
        assertTrue(placed.contains("包裹已放置在【家门口】"));
        assertTrue(placed.contains("放入冰箱冷冻保存"));

        String assist = OrderTraceReplyAiAssist.renderReply("NEED_ASSIST", "杨宝珍", "全羊", "", "", "李雷");
        assertTrue(assist.startsWith("李雷，您好！"));
        assertTrue(assist.contains("无法联系上收货人【杨宝珍】"));

        String signed = OrderTraceReplyAiAssist.renderReply("PROXY_SIGN", "高先生", "全羊", "", "公司前台", "");
        assertTrue(signed.contains("已由【公司前台】签收"));

        String rejected = OrderTraceReplyAiAssist.renderReply("REJECT_UNKNOWN_SENDER", "杨宝珍", "全羊", "", "", "");
        assertTrue(rejected.contains("不清楚寄件人信息"));

        var om = new ObjectMapper();
        var target = om.readTree("{\"orderNo\":\"SO281A0902929669\",\"receiverMobile\":\"15623463157\"}");
        var other = om.readTree("{\"orderNo\":\"SOOTHER0001\",\"receiverMobile\":\"15623463157\"}");
        assertTrue(com.base.admin.service.DebaoPopClient.orderMatches(target, "15623463157", "SO281A0902929669", ""));
        assertFalse(com.base.admin.service.DebaoPopClient.orderMatches(other, "15623463157", "SO281A0902929669", ""));
        assertTrue(com.base.admin.service.DebaoPopClient.orderMatches(other, "15623463157", "", ""));
    }

    @Test
    void groupFilePullKeepsCustomerShipSheets() throws Exception {
        assertFalse(OrderGroupFilePullService.skipGenerated("发货单-202612141530.xlsx"));
        assertFalse(OrderGroupFilePullService.skipGenerated("大客户发货单.xlsx"));
        assertTrue(OrderGroupFilePullService.skipGenerated("ERP-精品门店订单导入表格.xls"));
        assertTrue(OrderGroupFilePullService.skipGenerated("ERP-冷鲜顺丰导入表格.xls"));
        assertTrue(OrderGroupFilePullService.skipGenerated("ERP精品导入-20261214.xls"));
        assertTrue(OrderGroupFilePullService.missingConvFilePermission(new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree("{\"code\":\"Forbidden.AccessDenied\",\"message\":\"需要 ConvFile.Space.Read\"}")));
        assertFalse(OrderGroupFilePullService.missingConvFilePermission(new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree("{\"code\":\"invalidParameter\",\"message\":\"用户不在群内\"}")));
    }

    @Test
    void orderSnapshotMergesSameReceiverAndBuildsFiles() throws Exception {
        OrderLine a1 = new OrderLine();
        a1.setReceiverName("李想");
        a1.setReceiverMobile("15200003622");
        a1.setProvince("湖北省");
        a1.setCity("武汉市");
        a1.setDetailAddress("一单元103");
        a1.setProductName("胡杨鸽");
        a1.setQuantity(new BigDecimal("1"));
        OrderLine a2 = new OrderLine();
        a2.setReceiverName("李想");
        a2.setReceiverMobile("15200003622");
        a2.setProvince("湖北省");
        a2.setCity("武汉市");
        a2.setDetailAddress("一单元103");
        a2.setProductName("草膘牛精选");
        a2.setQuantity(new BigDecimal("1"));
        OrderLine b = new OrderLine();
        b.setReceiverName("张大明");
        b.setReceiverMobile("18100004645");
        b.setProvince("上海市");
        b.setCity("静安区");
        b.setDetailAddress("5号楼603室");
        b.setProductName("冰碴全羊");
        b.setQuantity(new BigDecimal("3"));

        OrderSnapshotSheet sheet = OrderSnapshotSheet.fromLines(List.of(a1, a2, b), "2026-12-11", "A");
        assertEquals(2, sheet.totalOrders());
        assertEquals(0, new BigDecimal("5").compareTo(sheet.totalPieces()));
        OrderSnapshotSheet.Row li = sheet.rows().stream()
                .filter(r -> "李想".equals(r.receiverName())).findFirst().orElseThrow();
        assertTrue(li.goodsText().contains("胡杨鸽*1"));
        assertTrue(li.goodsText().contains("草膘牛精选*1"));
        assertEquals("152--------3622", li.maskedMobile());
        assertEquals("湖北省武汉市一单元103", li.briefAddress());
        OrderLine road = new OrderLine();
        road.setProvince("湖北省");
        road.setCity("武汉市");
        road.setDistrict("洪山区");
        road.setDetailAddress("珞喻路阳光小区5号楼1单元103室");
        assertEquals("湖北省武汉市洪山区**5号楼1单元103室", OrderSnapshotSheet.briefAddress(road));

        byte[] xlsx = new OrderSnapshotExcelWriter().write(sheet);
        byte[] png = new OrderSnapshotImageRenderer().renderPng(sheet);
        assertTrue(xlsx.length > 100);
        assertTrue(png.length > 500);
        assertEquals((byte) 0x89, png[0]);
    }

    @Test
    void businessDayWindowIsFourteenToNextFourteen() {
        // 10:00 仍属昨日业务日；15:00 属今日
        assertEquals(java.time.LocalDate.of(2026, 12, 10),
                OrderShipPeriod.businessDayOf(java.time.LocalDateTime.of(2026, 12, 11, 10, 0)));
        assertEquals(java.time.LocalDate.of(2026, 12, 11),
                OrderShipPeriod.businessDayOf(java.time.LocalDateTime.of(2026, 12, 11, 14, 0)));
        assertEquals(java.time.LocalDate.of(2026, 12, 11),
                OrderShipPeriod.businessDayOf(java.time.LocalDateTime.of(2026, 12, 11, 21, 0)));
        OrderShipPeriod.Range range = OrderShipPeriod.businessDayRange(java.time.LocalDate.of(2026, 12, 11));
        assertEquals(java.time.LocalDateTime.of(2026, 12, 11, 14, 0), range.start());
        assertEquals(java.time.LocalDateTime.of(2026, 12, 12, 14, 0), range.endExclusive());
        assertEquals("DAY", range.code());
    }

    @Test
    void debaoSoMatchesOrderNoExactly() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        var byPlatform = mapper.readTree("{\"orderNo\":\"ERP-1\",\"platformOrderNo\":\"SO20261214001\"}");
        assertFalse(DebaoPopClient.orderIdHit(byPlatform, "SO20261214001", ""));
        var byOrderNo = mapper.readTree("{\"orderNo\":\"SO20261214001\",\"platformOrderNo\":\"其他\"}");
        assertTrue(DebaoPopClient.orderIdHit(byOrderNo, "SO20261214001", ""));
        var byTrade = mapper.readTree("{\"orderNo\":\"ERP-2\",\"tradeNo\":\"kfb2026-12-11A-001\"}");
        assertTrue(DebaoPopClient.orderIdHit(byTrade, "", "kfb2026-12-11A-001"));
        assertFalse(DebaoPopClient.orderIdHit(byTrade, "SO-NOT-THIS", ""));
        assertTrue(OrderPortraitFonts.canDrawChinese());
    }

    @Test
    void exportGapHintNamesOrdersLeftOut() {
        OrderBatch batch = new OrderBatch();
        OrderLine kept = new OrderLine();
        kept.setReceiverName("王文");
        kept.setReceiverMobile("17770002626");
        kept.setQuantity(new BigDecimal("1"));
        kept.setAddressStatus(OrderAddressStatus.OK);
        OrderLine blocked = new OrderLine();
        blocked.setReceiverName("李女士");
        blocked.setReceiverMobile("15351240080");
        blocked.setQuantity(new BigDecimal("2"));
        blocked.setAddressStatus(OrderAddressStatus.BLOCK);
        blocked.setAddressNote("区/县未唯一确定");
        OrderLine zero = new OrderLine();
        zero.setReceiverName("零数量");
        zero.setReceiverMobile("13800000000");
        zero.setQuantity(BigDecimal.ZERO);
        zero.setAddressStatus(OrderAddressStatus.OK);
        batch.setLines(List.of(kept, blocked, zero));

        String erp = OrderImportService.exportGapHint(batch, OrderImportService.ExportKind.ERP);
        assertTrue(erp.contains("收录 3 笔，已全部导出"), erp);
        assertTrue(erp.contains("李女士 15351240080：区/县未唯一确定"), erp);
        assertFalse(erp.contains("未导出"), erp);
        assertFalse(erp.contains("王文"), erp);

        assertEquals(new BigDecimal("1"), zero.getQuantity());
        assertEquals("", OrderImportService.exportGapHint(batch, OrderImportService.ExportKind.REPORT));
        assertEquals("", OrderImportService.exportGapHint(batch, OrderImportService.ExportKind.REVIEW));

        OrderBatch complete = new OrderBatch();
        complete.setLines(List.of(kept));
        assertEquals("", OrderImportService.exportGapHint(complete, OrderImportService.ExportKind.ERP));
        assertEquals("", OrderImportService.exportGapText(complete));
    }

    @Test
    void erpLinesFollowCollectionTimeNotMessageArrival() {
        OrderTextParser parser = new OrderTextParser();
        String later = """
                发件人：秦先生18515928108
                收件人：李女士15351240080
                地址：四川省绵阳市江油市诗仙路联想科技城2期
                产品：乳羔羊全羊南疆2件
                款已付：款已付
                积分到：林森18701390687
                营业员：阳阳
                """;
        String earlier = """
                发件人：秦先生18515928108
                收件人：王文17770002626
                地址：四川省绵阳市江油市诗仙路联想科技城1期
                产品：乳羔羊全羊南疆1件
                款已付：款已付
                积分到：林森18701390687
                营业员：阳阳
                """;
        OrderBatch batch = OrderWindowMerger.merge(
                List.of(later, earlier),
                List.of(LocalDateTime.of(2026, 12, 17, 18, 10), LocalDateTime.of(2026, 12, 17, 18, 6)),
                parser::parse);
        assertEquals(2, batch.getLines().size());
        assertEquals("王文", batch.getLines().get(0).getReceiverName());
        assertEquals("2026-12-17 18:06", batch.getLines().get(0).getCollectedAt());
        assertEquals("李女士", batch.getLines().get(1).getReceiverName());
        assertEquals("2026-12-17 18:10", batch.getLines().get(1).getCollectedAt());
    }

    @Test
    void pickupRemainingIsNotTheProduct() {
        String text = """
                发件人：毛志新18054652286
                收件人：程女士13810889128
                地址：陕西省咸阳市秦都区世纪西路宇宏健康花城西区23号楼1704室
                产品：
                冰碴驹俐全羊 1件


                提货：毛志新18054652286；剩余3件
                营业员：小巴依丹丹
                """;
        OrderBatch batch = new OrderTextParser().parse(text);
        assertEquals(1, batch.getLines().size());
        OrderLine line = batch.getLines().get(0);
        assertEquals("冰碴驹俐全羊", line.getProductName());
        assertEquals(new BigDecimal("1"), line.getQuantity());
        assertEquals("程女士", line.getReceiverName());
        assertEquals("小巴依丹丹", batch.getSalesperson());
        assertTrue(batch.getKeptNotes().contains("提货：毛志新18054652286；剩余3件"));
        assertTrue(OrderImportService.formatCopyText(batch).contains("提货：毛志新18054652286；剩余3件"));

        Optional<OrderBatch> onlyPickup = OrderTextAiAssist.parseResponse("""
                {"ok":true,"kind":"retail","salesperson":"小巴依丹丹",
                 "lines":[{"receiverName":"程女士","receiverMobile":"13810889128",
                 "productName":"提货：毛志新18054652286；剩余","quantity":3}]}
                """);
        assertTrue(onlyPickup.isEmpty());

        Optional<OrderBatch> mixed = OrderTextAiAssist.parseResponse("""
                {"ok":true,"kind":"retail","salesperson":"小巴依丹丹",
                 "lines":[
                   {"receiverName":"程女士","receiverMobile":"13810889128",
                    "rawAddress":"陕西省咸阳市秦都区世纪西路宇宏健康花城西区23号楼1704室",
                    "productName":"冰碴驹俐全羊","quantity":1},
                   {"receiverName":"程女士","receiverMobile":"13810889128",
                    "productName":"提货：毛志新18054652286；剩余","quantity":3}
                 ]}
                """);
        assertTrue(mixed.isPresent());
        assertEquals(1, mixed.get().getLines().size());
        assertEquals("冰碴驹俐全羊", mixed.get().getLines().get(0).getProductName());
        assertEquals(new BigDecimal("1"), mixed.get().getLines().get(0).getQuantity());
    }

    @Test
    void periodExportSuccessRequiresNoSendFailure() {
        assertTrue(OrderPeriodExportScheduler.isExportSuccess(null));
        assertTrue(OrderPeriodExportScheduler.isExportSuccess("已生成导入表"));
        assertFalse(OrderPeriodExportScheduler.isExportSuccess("失败：钉钉未配置"));
        assertFalse(OrderPeriodExportScheduler.isExportSuccess("### 需处理\n**文件发送失败：** 精品门店导入表=x；"));
        assertTrue(OrderPeriodExportScheduler.isEmptyWindow("窗口内无订单"));
        assertFalse(OrderPeriodExportScheduler.isEmptyWindow("失败：x"));
    }
}
