package com.base.admin.robot.order;

import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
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
        xinjiang();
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
        put("新疆维吾尔自治区", "喀什市", "喀什市", "疏附县", "疏勒县", "英吉沙县", "泽普县", "莎车县", "叶城县", "麦盖提县", "岳普湖县", "伽师县", "巴楚县", "塔什库尔干塔吉克自治县");
        put("新疆维吾尔自治区", "和田市", "和田市", "和田县", "墨玉县", "皮山县", "洛浦县", "策勒县", "于田县", "民丰县");
        put("新疆维吾尔自治区", "伊犁市", "伊宁市", "奎屯市", "霍尔果斯市", "伊宁县", "察布查尔锡伯自治县", "霍城县", "巩留县", "新源县", "昭苏县", "特克斯县", "尼勒克县");
        put("新疆维吾尔自治区", "塔城市", "塔城市", "乌苏市", "额敏县", "沙湾市", "托里县", "裕民县", "和布克赛尔蒙古自治县");
        put("新疆维吾尔自治区", "阿勒泰市", "阿勒泰市", "布尔津县", "富蕴县", "福海县", "哈巴河县", "青河县", "吉木乃县");
    }

    private static void put(String province, String city, String... counties) {
        for (String county : counties) {
            BY_PROVINCE_COUNTY.put(province + "|" + county, city);
        }
    }
}
