package com.base.admin.robot.order;

import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 县/区到地级市的补全。地址只写到县时，用这里补全市。
 */
final class OrderCountyCities {

    private static final Map<String, String> BY_PROVINCE_COUNTY = new LinkedHashMap<>();
    private static final Map<String, String> UNIQUE_COUNTY = new LinkedHashMap<>();
    private static final Map<String, Integer> COUNTY_HITS = new LinkedHashMap<>();

    static {
        fujian();
        zhejiang();
        anhui();
        jiangsu();
        xinjiang();
        hunan();
        hubei();
        henan();
        shandong();
        jiangxi();
        municipalDistricts();
        UNIQUE_COUNTY.clear();
        for (Map.Entry<String, String> e : BY_PROVINCE_COUNTY.entrySet()) {
            String county = e.getKey().substring(e.getKey().indexOf('|') + 1);
            COUNTY_HITS.merge(county, 1, Integer::sum);
        }
        for (Map.Entry<String, String> e : BY_PROVINCE_COUNTY.entrySet()) {
            String county = e.getKey().substring(e.getKey().indexOf('|') + 1);
            if (COUNTY_HITS.getOrDefault(county, 0) == 1) {
                UNIQUE_COUNTY.put(county, e.getValue());
            }
        }
    }

    private OrderCountyCities() {
    }

    /** 返回「省|市」，找不到时返回空串。 */
    static String lookup(String province, String district) {
        if (!StringUtils.hasText(district)) {
            return "";
        }
        String county = district.trim();
        if (StringUtils.hasText(province)) {
            String hit = BY_PROVINCE_COUNTY.get(province.trim() + "|" + county);
            if (StringUtils.hasText(hit)) {
                return province.trim() + "|" + hit;
            }
        }
        String unique = UNIQUE_COUNTY.get(county);
        if (!StringUtils.hasText(unique)) {
            return "";
        }
        for (Map.Entry<String, String> e : BY_PROVINCE_COUNTY.entrySet()) {
            if (county.equals(e.getKey().substring(e.getKey().indexOf('|') + 1)) && unique.equals(e.getValue())) {
                String prov = e.getKey().substring(0, e.getKey().indexOf('|'));
                return prov + "|" + unique;
            }
        }
        return "";
    }

    private static void fujian() {
        put("福建省", "福州市", "鼓楼区", "台江区", "仓山区", "马尾区", "晋安区", "长乐区",
                "闽侯县", "连江县", "罗源县", "闽清县", "永泰县", "平潭县", "福清市");
        put("福建省", "厦门市", "思明区", "海沧区", "湖里区", "集美区", "同安区", "翔安区");
        put("福建省", "莆田市", "城厢区", "涵江区", "荔城区", "秀屿区", "仙游县");
        put("福建省", "三明市", "三元区", "沙县区", "明溪县", "清流县", "宁化县", "大田县", "尤溪县",
                "将乐县", "泰宁县", "建宁县", "永安市", "沙县");
        put("福建省", "泉州市", "鲤城区", "丰泽区", "洛江区", "泉港区", "惠安县", "安溪县", "永春县",
                "德化县", "金门县", "石狮市", "晋江市", "南安市");
        put("福建省", "漳州市", "芗城区", "龙文区", "龙海区", "长泰区", "云霄县", "漳浦县", "诏安县",
                "东山县", "南靖县", "平和县", "华安县", "龙海市", "长泰县");
        put("福建省", "南平市", "延平区", "建阳区", "顺昌县", "浦城县", "光泽县", "松溪县", "政和县",
                "邵武市", "武夷山市", "建瓯市");
        put("福建省", "龙岩市", "新罗区", "永定区", "长汀县", "上杭县", "武平县", "连城县", "漳平市");
        put("福建省", "宁德市", "蕉城区", "霞浦县", "古田县", "屏南县", "寿宁县", "周宁县", "柘荣县",
                "福安市", "福鼎市");
    }

    private static void zhejiang() {
        put("浙江省", "杭州市", "上城区", "拱墅区", "西湖区", "滨江区", "萧山区", "余杭区", "临平区", "钱塘区",
                "富阳区", "临安区", "桐庐县", "淳安县", "建德市");
        put("浙江省", "宁波市", "海曙区", "江北区", "北仑区", "镇海区", "鄞州区", "奉化区", "象山县", "宁海县",
                "余姚市", "慈溪市");
        put("浙江省", "温州市", "鹿城区", "龙湾区", "瓯海区", "洞头区", "永嘉县", "平阳县", "苍南县", "文成县",
                "泰顺县", "瑞安市", "乐清市", "龙港市");
        put("浙江省", "嘉兴市", "南湖区", "秀洲区", "嘉善县", "海盐县", "海宁市", "平湖市", "桐乡市");
        put("浙江省", "湖州市", "吴兴区", "南浔区", "德清县", "长兴县", "安吉县");
        put("浙江省", "绍兴市", "越城区", "柯桥区", "上虞区", "新昌县", "诸暨市", "嵊州市");
        put("浙江省", "金华市", "婺城区", "金东区", "武义县", "浦江县", "磐安县", "兰溪市", "义乌市", "东阳市", "永康市");
        put("浙江省", "衢州市", "柯城区", "衢江区", "常山县", "开化县", "龙游县", "江山市");
        put("浙江省", "舟山市", "定海区", "普陀区", "岱山县", "嵊泗县");
        put("浙江省", "台州市", "椒江区", "黄岩区", "路桥区", "三门县", "天台县", "仙居县", "温岭市", "临海市", "玉环市");
        put("浙江省", "丽水市", "莲都区", "青田县", "缙云县", "遂昌县", "松阳县", "云和县", "庆元县", "景宁畲族自治县", "龙泉市");
    }

    private static void anhui() {
        put("安徽省", "滁州市", "琅琊区", "南谯区", "来安县", "全椒县", "定远县", "凤阳县", "天长市", "明光市");
    }

    private static void jiangsu() {
        put("江苏省", "扬州市", "广陵区", "邗江区", "江都区", "宝应县", "仪征市", "高邮市");
    }

    private static void xinjiang() {
        put("新疆维吾尔自治区", "乌鲁木齐市", "天山区", "沙依巴克区", "新市区", "水磨沟区", "头屯河区", "达坂城区", "米东区", "乌鲁木齐县");
        put("新疆维吾尔自治区", "克拉玛依市", "独山子区", "克拉玛依区", "白碱滩区", "乌尔禾区");
        put("新疆维吾尔自治区", "吐鲁番市", "高昌区", "鄯善县", "托克逊县");
        put("新疆维吾尔自治区", "哈密市", "伊州区", "巴里坤哈萨克自治县", "伊吾县");
        put("新疆维吾尔自治区", "昌吉市", "昌吉市", "阜康市", "呼图壁县", "玛纳斯县", "奇台县", "吉木萨尔县", "木垒哈萨克自治县");
        put("新疆维吾尔自治区", "博尔塔拉市", "博乐市", "阿拉山口市", "精河县", "温泉县");
        put("新疆维吾尔自治区", "巴音郭楞市", "库尔勒市", "轮台县", "尉犁县", "若羌县", "且末县", "焉耆回族自治县", "和静县", "和硕县", "博湖县");
        put("新疆维吾尔自治区", "阿克苏市", "阿克苏市", "温宿县", "库车市", "沙雅县", "新和县", "拜城县", "乌什县", "阿瓦提县", "柯坪县");
        put("新疆维吾尔自治区", "克孜勒苏市", "阿图什市", "阿克陶县", "阿合奇县", "乌恰县");
        put("新疆维吾尔自治区", "喀什地区", "喀什市", "疏附县", "疏勒县", "英吉沙县", "泽普县", "莎车县", "叶城县", "麦盖提县", "岳普湖县", "伽师县", "巴楚县", "塔什库尔干塔吉克自治县");
        put("新疆维吾尔自治区", "和田市", "和田市", "和田县", "墨玉县", "皮山县", "洛浦县", "策勒县", "于田县", "民丰县");
        put("新疆维吾尔自治区", "伊犁市", "伊宁市", "奎屯市", "霍尔果斯市", "伊宁县", "察布查尔锡伯自治县", "霍城县", "巩留县", "新源县", "昭苏县", "特克斯县", "尼勒克县");
        put("新疆维吾尔自治区", "塔城市", "塔城市", "乌苏市", "额敏县", "沙湾市", "托里县", "裕民县", "和布克赛尔蒙古自治县");
        put("新疆维吾尔自治区", "阿勒泰市", "阿勒泰市", "布尔津县", "富蕴县", "福海县", "哈巴河县", "青河县", "吉木乃县");
    }

    private static void hunan() {
        put("湖南省", "邵阳市", "邵东市", "武冈市", "新邵县", "邵阳县", "隆回县", "洞口县", "绥宁县", "新宁县", "城步苗族自治县");
        put("湖南省", "岳阳市", "汨罗市", "临湘市", "岳阳县", "华容县", "湘阴县", "平江县");
        put("湖南省", "常德市", "津市市", "安乡县", "汉寿县", "澧县", "临澧县", "桃源县", "石门县");
        put("湖南省", "衡阳市", "耒阳市", "常宁市", "衡阳县", "衡南县", "衡山县", "衡东县", "祁东县");
        put("湖南省", "株洲市", "醴陵市", "攸县", "茶陵县", "炎陵县");
        put("湖南省", "湘潭市", "湘乡市", "韶山市", "湘潭县");
        put("湖南省", "益阳市", "沅江市", "南县", "桃江县", "安化县");
        put("湖南省", "郴州市", "资兴市", "桂阳县", "宜章县", "永兴县", "嘉禾县", "临武县", "汝城县", "桂东县", "安仁县");
        put("湖南省", "永州市", "祁阳市", "东安县", "双牌县", "道县", "江永县", "宁远县", "蓝山县", "新田县", "江华瑶族自治县");
        put("湖南省", "怀化市", "洪江市", "中方县", "沅陵县", "辰溪县", "溆浦县", "会同县", "麻阳苗族自治县", "新晃侗族自治县", "芷江侗族自治县", "靖州苗族侗族自治县", "通道侗族自治县");
        put("湖南省", "娄底市", "冷水江市", "涟源市", "双峰县", "新化县");
    }

    private static void hubei() {
        put("湖北省", "襄阳市", "枣阳市", "宜城市", "老河口市", "南漳县", "谷城县", "保康县");
        put("湖北省", "宜昌市", "宜都市", "当阳市", "枝江市", "远安县", "兴山县", "秭归县", "长阳土家族自治县", "五峰土家族自治县");
        put("湖北省", "荆州市", "石首市", "洪湖市", "松滋市", "监利市", "江陵县", "公安县");
        put("湖北省", "孝感市", "应城市", "安陆市", "汉川市", "孝昌县", "大悟县", "云梦县");
        put("湖北省", "黄冈市", "麻城市", "武穴市", "红安县", "罗田县", "英山县", "浠水县", "蕲春县", "黄梅县", "团风县");
        put("湖北省", "荆门市", "钟祥市", "京山市", "沙洋县");
        put("湖北省", "咸宁市", "赤壁市", "嘉鱼县", "通城县", "崇阳县", "通山县");
        put("湖北省", "随州市", "广水市", "随县");
        put("湖北省", "黄石市", "大冶市", "阳新县");
        put("湖北省", "十堰市", "丹江口市", "郧阳区", "郧西县", "竹山县", "竹溪县", "房县");
    }

    private static void henan() {
        put("河南省", "郑州市", "巩义市", "荥阳市", "新密市", "新郑市", "登封市", "中牟县");
        put("河南省", "平顶山市", "舞钢市", "汝州市", "宝丰县", "叶县", "鲁山县", "郏县");
        put("河南省", "安阳市", "林州市", "安阳县", "汤阴县", "滑县", "内黄县");
        put("河南省", "新乡市", "卫辉市", "辉县市", "新乡县", "获嘉县", "原阳县", "延津县", "封丘县");
        put("河南省", "焦作市", "沁阳市", "孟州市", "修武县", "博爱县", "武陟县", "温县");
        put("河南省", "许昌市", "禹州市", "长葛市", "鄢陵县", "襄城县");
        put("河南省", "三门峡市", "义马市", "灵宝市", "渑池县", "卢氏县");
        put("河南省", "南阳市", "邓州市", "南召县", "方城县", "西峡县", "镇平县", "内乡县", "淅川县", "社旗县", "唐河县", "新野县", "桐柏县");
        put("河南省", "商丘市", "梁园区", "睢阳区", "永城市", "民权县", "睢县", "宁陵县", "柘城县", "虞城县", "夏邑县");
        put("河南省", "周口市", "项城市", "扶沟县", "西华县", "商水县", "沈丘县", "郸城县", "太康县", "鹿邑县");
        put("河南省", "信阳市", "罗山县", "光山县", "新县", "商城县", "固始县", "潢川县", "淮滨县", "息县");
        put("河南省", "驻马店市", "西平县", "上蔡县", "平舆县", "正阳县", "确山县", "泌阳县", "汝南县", "遂平县", "新蔡县");
        put("河南省", "濮阳市", "清丰县", "南乐县", "范县", "台前县", "濮阳县");
        put("河南省", "漯河市", "舞阳县", "临颍县");
        put("河南省", "开封市", "杞县", "通许县", "尉氏县", "兰考县");
        put("河南省", "洛阳市", "偃师区", "孟津区", "新安县", "栾川县", "嵩县", "汝阳县", "宜阳县", "洛宁县", "伊川县");
    }

    private static void shandong() {
        put("山东省", "青岛市", "胶州市", "平度市", "莱西市");
        put("山东省", "淄博市", "桓台县", "高青县", "沂源县");
        put("山东省", "枣庄市", "滕州市");
        put("山东省", "烟台市", "龙口市", "莱阳市", "莱州市", "招远市", "栖霞市", "海阳市");
        put("山东省", "潍坊市", "青州市", "诸城市", "寿光市", "安丘市", "高密市", "昌邑市");
        put("山东省", "济宁市", "曲阜市", "邹城市", "汶上县", "兖州区", "微山县", "鱼台县", "金乡县", "嘉祥县", "泗水县", "梁山县");
        put("山东省", "泰安市", "新泰市", "肥城市", "宁阳县", "东平县");
        put("山东省", "威海市", "环翠区", "文登区", "经济技术开发区", "荣成市", "乳山市");
        put("山东省", "德州市", "乐陵市", "禹城市");
        put("山东省", "聊城市", "临清市");
        put("山东省", "滨州市", "邹平市");
        put("山东省", "临沂市", "沂南县", "郯城县", "沂水县", "兰陵县", "费县", "平邑县", "莒南县", "蒙阴县", "临沭县");
    }

    private static void jiangxi() {
        put("江西省", "南昌市", "东湖区", "西湖区", "青云谱区", "青山湖区", "红谷滩区", "南昌县", "新建区", "安义县", "进贤县");
        put("江西省", "九江市", "瑞昌市", "共青城市", "庐山市", "武宁县", "修水县", "永修县", "德安县", "都昌县", "湖口县", "彭泽县");
        put("江西省", "赣州市", "瑞金市", "龙南市", "南康区", "赣县区", "信丰县", "大余县", "上犹县", "崇义县", "安远县", "定南县", "全南县", "宁都县", "于都县", "兴国县", "会昌县", "寻乌县", "石城县");
        put("江西省", "宜春市", "丰城市", "樟树市", "高安市", "奉新县", "万载县", "上高县", "宜丰县", "靖安县", "铜鼓县");
        put("江西省", "吉安市", "井冈山市", "吉安县", "吉水县", "峡江县", "新干县", "永丰县", "泰和县", "遂川县", "万安县", "安福县", "永新县");
        put("江西省", "上饶市", "德兴市", "广信区", "玉山县", "铅山县", "横峰县", "弋阳县", "余干县", "鄱阳县", "万年县", "婺源县");
        put("江西省", "抚州市", "东乡区", "南城县", "黎川县", "南丰县", "崇仁县", "乐安县", "宜黄县", "金溪县", "资溪县", "广昌县");
        put("江西省", "景德镇市", "乐平市", "浮梁县");
        put("江西省", "鹰潭市", "贵溪市", "余江区");
    }

    /** 市辖区。县和县级市原先已有，缺的是「路名、小区」要落到的市区。 */
    private static void municipalDistricts() {
        put("四川省", "成都市", "锦江区", "青羊区", "金牛区", "武侯区", "成华区", "龙泉驿区", "青白江区", "新都区",
                "温江区", "双流区", "郫都区", "新津区", "都江堰市", "彭州市", "邛崃市", "崇州市", "简阳市", "金堂县", "大邑县", "蒲江县");
        put("上海市", "上海市", "黄浦区", "徐汇区", "长宁区", "静安区", "普陀区", "虹口区", "杨浦区", "闵行区", "宝山区",
                "嘉定区", "浦东新区", "金山区", "松江区", "青浦区", "奉贤区", "崇明区");
        put("重庆市", "重庆市", "渝中区", "大渡口区", "江北区", "沙坪坝区", "九龙坡区", "南岸区", "北碚区", "渝北区", "巴南区",
                "万州区", "涪陵区", "黔江区", "长寿区", "江津区", "合川区", "永川区", "南川区", "綦江区", "大足区", "璧山区",
                "铜梁区", "潼南区", "荣昌区", "开州区", "梁平区", "武隆区", "两江新区");
        put("辽宁省", "朝阳市", "双塔区", "龙城区", "北票市", "凌源市", "朝阳县", "建平县", "喀喇沁左翼蒙古族自治县");
    }

    /** 该地级市已登记的区县，供模型在缺区县时从正式名称里选。 */
    static List<String> districtsOf(String province, String city) {
        List<String> out = new ArrayList<>();
        if (!StringUtils.hasText(city)) {
            return out;
        }
        String cityKey = normalize(city);
        for (Map.Entry<String, String> e : BY_PROVINCE_COUNTY.entrySet()) {
            int bar = e.getKey().indexOf('|');
            String prov = e.getKey().substring(0, bar);
            String county = e.getKey().substring(bar + 1);
            if (StringUtils.hasText(province) && !prov.equals(province.trim())) {
                continue;
            }
            if (normalize(e.getValue()).equals(cityKey)) {
                out.add(county);
            }
        }
        return out;
    }

    /** 在详细地址里找属于当前地级市的区县名。 */
    static String findContained(String province, String city, String text) {
        if (!StringUtils.hasText(text)) {
            return "";
        }
        String cityKey = normalize(city);
        String bestCounty = "";
        int bestLen = 0;
        for (Map.Entry<String, String> e : BY_PROVINCE_COUNTY.entrySet()) {
            int bar = e.getKey().indexOf('|');
            String prov = e.getKey().substring(0, bar);
            String county = e.getKey().substring(bar + 1);
            String pref = e.getValue();
            if (StringUtils.hasText(province) && !prov.equals(province.trim())) {
                continue;
            }
            if (StringUtils.hasText(cityKey) && !normalize(pref).equals(cityKey)) {
                continue;
            }
            String stem = stemOf(county);
            if (stem.length() < 2) {
                continue;
            }
            String cityStem = stemOf(cityKey);
            boolean named = text.contains(county);
            if (!named && stem.equals(cityStem)) {
                continue;
            }
            if ((named || text.contains(stem)) && stem.length() > bestLen) {
                bestCounty = county;
                bestLen = stem.length();
            }
        }
        return bestCounty;
    }

    /** 区县简称在该地级市里只能对上一个正式区县时才返回，例如乌鲁木齐的「沙」只对上沙依巴克区。 */
    static String uniqueByShort(String province, String city, String stem) {
        if (!StringUtils.hasText(stem) || stem.length() > 2) {
            return "";
        }
        String cityKey = normalize(city);
        String only = "";
        for (Map.Entry<String, String> e : BY_PROVINCE_COUNTY.entrySet()) {
            int bar = e.getKey().indexOf('|');
            String prov = e.getKey().substring(0, bar);
            String county = e.getKey().substring(bar + 1);
            if (StringUtils.hasText(province) && !prov.equals(province.trim())) {
                continue;
            }
            if (StringUtils.hasText(cityKey) && !normalize(e.getValue()).equals(cityKey)) {
                continue;
            }
            if (!county.startsWith(stem) || county.equals(stem)) {
                continue;
            }
            if (StringUtils.hasText(only) && !only.equals(county)) {
                return "";
            }
            only = county;
        }
        return only;
    }

    private static String stemOf(String county) {
        if (county.endsWith("自治县") || county.endsWith("自治旗")) {
            return county.substring(0, county.length() - 3);
        }
        if (county.endsWith("市") || county.endsWith("县") || county.endsWith("区") || county.endsWith("旗")) {
            return county.substring(0, county.length() - 1);
        }
        return county;
    }

    private static String normalize(String city) {
        if (!StringUtils.hasText(city)) {
            return "";
        }
        String c = city.trim();
        if (c.endsWith("市") || c.endsWith("州") || c.endsWith("盟") || c.endsWith("地区")) {
            return c;
        }
        return c + "市";
    }

    private static void put(String province, String city, String... counties) {
        for (String county : counties) {
            BY_PROVINCE_COUNTY.put(province + "|" + county, city);
        }
    }
}
