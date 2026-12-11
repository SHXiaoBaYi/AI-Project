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

    private static void put(String province, String city, String... counties) {
        for (String county : counties) {
            BY_PROVINCE_COUNTY.put(province + "|" + county, city);
        }
    }
}
