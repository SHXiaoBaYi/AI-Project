package com.base.admin.robot.order;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 地址补全 + OK/FIXED/BLOCK 分级。
 * 先用 AI 判断省、地级市、区县，再落成完整地址；AI 不可用时才用规则兜底。禁止编造门牌。
 */
@Component
public class OrderAddressEngine {

    private static final Pattern MOBILE = Pattern.compile("(?:1\\d{10}|400\\d{7})");
    private static final Pattern PROVINCE = Pattern.compile(
            "^((?:北京|天津|上海|重庆)市?|[\u4e00-\u9fa5]{2,12}(?:省|自治区|特别行政区))");
    /** 非贪婪：先匹配第一个「市」，避免「湘潭市湘乡市」被收成一个市名。湘乡市是县级市，应落到区县。 */
    private static final Pattern CITY = Pattern.compile(
            "^([\u4e00-\u9fa5]{2,12}?(?:市|自治州|地区|盟))");
    /** 非贪婪，并优先长后缀。小区、社区的「区」不是行政区。 */
    private static final Pattern DISTRICT = Pattern.compile(
            "^([\\u4e00-\\u9fa5]{2,12}?(?:自治县|林区|新区|(?<![小社校园])区|县|市|旗))");
    /** 详细地址需含可派送粒度 */
    private static final Pattern DETAIL_OK = Pattern.compile(
            "[0-9０-９]+\\s*号|[0-9０-９]+\\s*[-－]\\s*[0-9０-９]+|号楼|栋|幢|单元|室|层|楼|弄|村|组|小区|校区|山庄|园|苑|大厦|广场|花园|院|巷|道\\d|路\\d|镇[\u4e00-\u9fa5]{2,}");
    private static final java.util.Set<String> PROVINCE_STEMS = java.util.Set.of(
            "北京", "天津", "上海", "重庆", "内蒙古", "黑龙江", "新疆", "广西", "宁夏", "西藏",
            "河北", "山西", "辽宁", "吉林", "江苏", "浙江", "安徽", "福建", "江西", "山东",
            "河南", "湖北", "湖南", "广东", "海南", "四川", "贵州", "云南", "陕西", "甘肃", "青海");
    private static final String[][] PROVINCE_ALIAS = {
            {"内蒙古", "内蒙古自治区"}, {"黑龙江", "黑龙江省"},
            {"新疆", "新疆维吾尔自治区"}, {"广西", "广西壮族自治区"},
            {"宁夏", "宁夏回族自治区"}, {"西藏", "西藏自治区"},
            {"河北", "河北省"}, {"山西", "山西省"}, {"辽宁", "辽宁省"}, {"吉林", "吉林省"},
            {"江苏", "江苏省"}, {"浙江", "浙江省"}, {"安徽", "安徽省"}, {"福建", "福建省"},
            {"江西", "江西省"}, {"山东", "山东省"}, {"河南", "河南省"}, {"湖北", "湖北省"},
            {"湖南", "湖南省"}, {"广东", "广东省"}, {"海南", "海南省"}, {"四川", "四川省"},
            {"贵州", "贵州省"}, {"云南", "云南省"}, {"陕西", "陕西省"}, {"甘肃", "甘肃省"},
            {"青海", "青海省"}
    };

    private final Map<String, String> cityToProvince = buildCityToProvince();
    /** 少量高频地标快路径；主补全区县能力走 AI */
    private final Map<String, String> landmarkToDistrict = buildLandmarkToDistrict();
    private final OrderAddressAiAssist aiAssist;
    /** 本轮是否允许问地址模型。追问阶段关掉，避免整表把回复卡住。 */
    private boolean allowAddressAi = true;

    public OrderAddressEngine(ObjectProvider<OrderAddressAiAssist> aiAssistProvider) {
        this.aiAssist = aiAssistProvider == null ? null : aiAssistProvider.getIfAvailable();
    }

    /** 单测用：无 AI */
    OrderAddressEngine() {
        this.aiAssist = null;
    }

    /** 单测用：注入 AI 助手 */
    OrderAddressEngine(OrderAddressAiAssist aiAssist) {
        this.aiAssist = aiAssist;
    }

    public void enrich(OrderLine line) {
        String raw = normalize(line.getRawAddress());
        if (!StringUtils.hasText(raw)) {
            line.setAddressStatus(OrderAddressStatus.BLOCK);
            line.setAddressNote("地址为空");
            return;
        }
        Parsed p = parse(raw);
        StringBuilder fixedNote = new StringBuilder();
        boolean fixed = false;
        if (applyAiAdmin(p, raw, fixedNote)) {
            fixed = true;
        }
        if (!StringUtils.hasText(p.city)) {
            String cityKey = findCityKey(raw);
            if (StringUtils.hasText(cityKey)) {
                p.district = "";
                p.detail = "";
                if (applyCityAnchor(p, raw, cityKey, fixedNote)) {
                    fixed = true;
                }
            }
        }
        if (!StringUtils.hasText(p.city) && StringUtils.hasText(p.district)) {
            String filled = OrderCountyCities.lookup(p.province, p.district);
            if (StringUtils.hasText(filled)) {
                int sep = filled.indexOf('|');
                String prov = filled.substring(0, sep);
                String city = filled.substring(sep + 1);
                if (!StringUtils.hasText(p.province)) {
                    p.province = prov;
                    fixed = true;
                    fixedNote.append("已补省份「").append(prov).append("」；");
                }
                p.city = city;
                fixed = true;
                fixedNote.append("已按区/县补全市「").append(city).append("」；");
            }
        }

        if (!StringUtils.hasText(p.province) && StringUtils.hasText(p.city)) {
            String prov = cityToProvince.get(normalizeCityKey(p.city));
            if (!StringUtils.hasText(prov)) {
                prov = cityToProvince.get(p.city);
            }
            if (StringUtils.hasText(prov)) {
                p.province = prov;
                fixed = true;
                fixedNote.append("已补省份「").append(prov).append("」；");
            }
        }
        if (StringUtils.hasText(p.city) && !isKnownPrefecture(p.city)) {
            String filled = OrderCountyCities.lookup(p.province, p.city);
            if (StringUtils.hasText(filled)) {
                int sep = filled.indexOf('|');
                String prov = filled.substring(0, sep);
                String city = filled.substring(sep + 1);
                if (!p.city.equals(city)) {
                    if (!StringUtils.hasText(p.district)) {
                        p.district = p.city;
                    }
                    p.city = city;
                    fixed = true;
                    fixedNote.append("已按县级市补全市「").append(city).append("」；");
                }
                if (!StringUtils.hasText(p.province)) {
                    p.province = prov;
                    fixed = true;
                    fixedNote.append("已补省份「").append(prov).append("」；");
                }
            }
        }
        // 直辖市：市名即省级
        if (!StringUtils.hasText(p.province) && looksMunicipality(p.city)) {
            p.province = p.city;
            if (!p.city.endsWith("市")) {
                p.province = p.city + "市";
                p.city = p.province;
            }
            fixed = true;
            fixedNote.append("已按直辖市补全省份；");
        }

        String detail = p.detail == null ? "" : p.detail.trim();
        if (!StringUtils.hasText(p.district) && StringUtils.hasText(detail)) {
            String county = OrderCountyCities.findContained(p.province, p.city, detail);
            if (StringUtils.hasText(county) && !county.equals(p.city)) {
                p.district = county;
                detail = stripLeadingDistrict(detail, county);
                fixed = true;
                fixedNote.append("已按区县名补全区/县「").append(county).append("」；");
            }
        }
        if (!StringUtils.hasText(p.district) && StringUtils.hasText(p.city) && StringUtils.hasText(detail)) {
            Matcher shortDistrict = Pattern.compile("^([\\u4e00-\\u9fa5]{1,2})区").matcher(detail);
            if (shortDistrict.find()) {
                String expanded = OrderCountyCities.uniqueByShort(p.province, p.city, shortDistrict.group(1));
                if (StringUtils.hasText(expanded)) {
                    p.district = expanded;
                    detail = detail.substring(shortDistrict.end());
                    fixed = true;
                    fixedNote.append("已按区县简称补全区/县「").append(expanded).append("」；");
                }
            }
        }
        if (!StringUtils.hasText(p.district) && StringUtils.hasText(p.city) && StringUtils.hasText(detail)) {
            String district = resolveDistrictByLandmark(p.city, detail);
            if (StringUtils.hasText(district)) {
                p.district = district;
                fixed = true;
                fixedNote.append("已按地标补全区/县「").append(district).append("」；");
            }
        }

        String full = joinAddress(p.province, p.city, p.district, detail);
        line.setProvince(p.province);
        line.setCity(p.city);
        line.setDistrict(p.district);
        line.setDetailAddress(detail);
        line.setFullAddress(full);

        if (!StringUtils.hasText(p.province) || !StringUtils.hasText(p.city)) {
            line.setAddressStatus(OrderAddressStatus.BLOCK);
            line.setAddressNote("缺少省或市，已保留原文"
                    + (fixedNote.isEmpty() ? "" : "（" + fixedNote + "）"));
            return;
        }
        if (!StringUtils.hasText(p.district)) {
            line.setAddressStatus(OrderAddressStatus.BLOCK);
            line.setAddressNote("区/县未唯一确定");
            return;
        }
        boolean deliverable = DETAIL_OK.matcher(detail).find();
        if (!StringUtils.hasText(detail) || (detail.length() < 4 && !deliverable
                && !detail.contains("路") && !detail.contains("街") && !detail.contains("巷"))) {
            line.setAddressStatus(OrderAddressStatus.BLOCK);
            line.setAddressNote("详细地址较短，已按现有地址发货");
            return;
        }
        if (!deliverable) {
            line.setAddressStatus(OrderAddressStatus.BLOCK);
            line.setAddressNote("未写到门牌/楼栋/室号，已按现有地址发货；补了门牌后会写上");
            return;
        }

        if (fixed) {
            line.setAddressStatus(OrderAddressStatus.FIXED);
            line.setAddressNote(fixedNote.toString().replaceAll("；$", ""));
        } else {
            line.setAddressStatus(OrderAddressStatus.OK);
            line.setAddressNote("");
        }
    }

    public void enrichAll(OrderBatch batch) {
        enrichAll(batch, true);
    }

    /**
     * @param allowAi 发货单还在追问发货人、会员、营业员时先用规则，避免整表地址把回复卡住。
     *                 字段已经齐、准备出发货单时再批量问 AI。
     */
    public void enrichAll(OrderBatch batch, boolean allowAi) {
        if (batch == null || batch.getLines() == null) {
            return;
        }
        boolean previous = this.allowAddressAi;
        this.allowAddressAi = allowAi;
        try {
            enrichAllNow(batch, allowAi);
        } finally {
            this.allowAddressAi = previous;
        }
    }

    private void enrichAllNow(OrderBatch batch, boolean allowAi) {
        if (allowAi && aiAssist != null && aiAssist.available()) {
            List<OrderAddressAiAssist.AdminRequest> requests = new ArrayList<>();
            for (OrderLine line : batch.getLines()) {
                String raw = normalize(line.getRawAddress());
                if (!StringUtils.hasText(raw)) {
                    continue;
                }
                Parsed parsed = parse(raw);
                if (!needsAdminAi(parsed)) {
                    continue;
                }
                String detail = parsed.detail == null ? "" : parsed.detail.trim();
                requests.add(new OrderAddressAiAssist.AdminRequest(
                        raw, parsed.province, parsed.city, parsed.district, detail));
            }
            if (!requests.isEmpty()) {
                aiAssist.completeBatch(requests);
            }
        }
        for (OrderLine line : batch.getLines()) {
            enrich(line);
        }
    }

    private boolean needsAdminAi(Parsed parsed) {
        return !StringUtils.hasText(parsed.province)
                || !StringUtils.hasText(parsed.city)
                || !StringUtils.hasText(parsed.district)
                || !isKnownPrefecture(parsed.city);
    }

    /** 缺省市区，或把县级市当成了地级市时，先问 AI。规则只补 AI 没给出的空位。 */
    private boolean applyAiAdmin(Parsed parsed, String raw, StringBuilder fixedNote) {
        if (!allowAddressAi || aiAssist == null || !aiAssist.available() || !needsAdminAi(parsed)) {
            return false;
        }
        String detail = parsed.detail == null ? "" : parsed.detail.trim();
        Optional<OrderAddressAiAssist.AdminFill> fill = aiAssist.completeAdmin(
                raw, parsed.province, parsed.city, parsed.district, detail);
        if (fill.isEmpty()) {
            return false;
        }
        OrderAddressAiAssist.AdminFill filled = fill.get();
        boolean changed = false;
        boolean districtMissing = !StringUtils.hasText(parsed.district);
        boolean cityWrong = StringUtils.hasText(parsed.city) && !isKnownPrefecture(parsed.city);
        if (StringUtils.hasText(filled.province()) && !StringUtils.hasText(parsed.province)) {
            parsed.province = filled.province();
            changed = true;
            fixedNote.append("已补省份「").append(filled.province()).append("」；");
        }
        boolean takeCity = StringUtils.hasText(filled.city())
                && !filled.city().equals(parsed.city)
                && (!StringUtils.hasText(parsed.city) || cityWrong || districtMissing);
        if (takeCity) {
            parsed.city = filled.city();
            changed = true;
            fixedNote.append("已补城市「").append(filled.city()).append("」；");
        }
        if (StringUtils.hasText(filled.district())
                && (districtMissing || cityWrong || !filled.district().equals(parsed.district))) {
            parsed.district = filled.district();
            changed = true;
            fixedNote.append("已补区/县「").append(filled.district()).append("」；");
        }
        if (changed) {
            parsed.detail = stripReplacedAdmin(parsed.detail, parsed.district);
        }
        return changed;
    }

    /** 区县名写在详细地址开头、又没带「区/县」时，补上正式区县后不再重复这一截。 */
    private static String stripLeadingDistrict(String detail, String county) {
        if (!StringUtils.hasText(detail) || !StringUtils.hasText(county)) {
            return detail == null ? "" : detail;
        }
        String rest = detail.trim();
        if (rest.startsWith(county)) {
            return rest.substring(county.length());
        }
        if ((county.endsWith("区") || county.endsWith("县") || county.endsWith("市") || county.endsWith("旗"))
                && county.length() > 1 && rest.startsWith(county.substring(0, county.length() - 1))) {
            return rest.substring(county.length() - 1);
        }
        return rest;
    }

    /** 去掉详细地址开头已被 AI 换成正式区县名的简称，例如「沙区」换成「沙依巴克区」后不再重复。 */
    static String stripReplacedAdmin(String detail, String district) {
        if (!StringUtils.hasText(detail) || !StringUtils.hasText(district)) {
            return detail == null ? "" : detail;
        }
        String rest = detail.trim();
        if (rest.startsWith(district)) {
            return rest.substring(district.length());
        }
        if (district.endsWith("区") && rest.length() >= 2) {
            int zone = rest.indexOf('区');
            if (zone >= 1 && zone <= 2 && district.startsWith(rest.substring(0, zone))
                    && district.length() > zone + 1) {
                return rest.substring(zone + 1);
            }
        }
        return rest;
    }

    static String normalize(String address) {
        if (address == null) {
            return "";
        }
        String s = address.replace('－', '-')
                .replace('—', '-')
                .replace('–', '-')
                .replaceAll("\\s+", "")
                .trim();
        if (s.startsWith("中国")) {
            s = s.substring(2);
        }
        return s;
    }

    private Parsed parse(String raw) {
        Parsed p = new Parsed();
        String rest = raw.replace("-", "");
        Matcher pm = PROVINCE.matcher(rest);
        if (pm.find()) {
            p.province = pm.group(1);
            rest = rest.substring(pm.end());
        } else {
            for (String[] alias : PROVINCE_ALIAS) {
                if (rest.startsWith(alias[0])) {
                    p.province = alias[1];
                    rest = rest.substring(alias[0].length());
                    if (rest.startsWith("省")) {
                        rest = rest.substring(1);
                    }
                    break;
                }
            }
        }
        // 已是直辖市前缀时 city 与 province 对齐
        if (p.province.matches("北京|天津|上海|重庆") || p.province.endsWith("市")
                && (p.province.startsWith("北京") || p.province.startsWith("天津")
                || p.province.startsWith("上海") || p.province.startsWith("重庆"))) {
            if (!p.province.endsWith("市")) {
                p.province = p.province + "市";
            }
            p.city = p.province;
        } else {
            Matcher cm = CITY.matcher(rest);
            if (cm.find()) {
                p.city = cm.group(1);
                rest = rest.substring(cm.end());
            }
        }
        Matcher dm = DISTRICT.matcher(rest);
        if (dm.find()) {
            p.district = dm.group(1);
            rest = rest.substring(dm.end());
        } else if (rest.startsWith("区") && urbanAreaTail(rest.substring(1))) {
            // 「朝阳市区林泉街」里的区是「市区」，不是区县名。
            rest = rest.substring(1);
        }
        p.detail = rest;
        return p;
    }

    private static String joinAddress(String province, String city, String district, String detail) {
        StringBuilder sb = new StringBuilder();
        if (StringUtils.hasText(province)) {
            sb.append(province);
        }
        if (StringUtils.hasText(city) && !city.equals(province)) {
            sb.append(city);
        }
        if (StringUtils.hasText(district)) {
            sb.append(district);
        }
        if (StringUtils.hasText(detail)) {
            sb.append(detail);
        }
        return sb.toString();
    }

    private static boolean looksMunicipality(String city) {
        if (!StringUtils.hasText(city)) {
            return false;
        }
        return city.startsWith("北京") || city.startsWith("天津")
                || city.startsWith("上海") || city.startsWith("重庆");
    }

    private static String normalizeCityKey(String city) {
        if (city == null) {
            return "";
        }
        return city.endsWith("市") ? city : city + "市";
    }

    private boolean isKnownPrefecture(String city) {
        if (!StringUtils.hasText(city)) {
            return false;
        }
        return cityToProvince.containsKey(normalizeCityKey(city)) || cityToProvince.containsKey(city);
    }

    /** 从「姓名手机」粘连串拆手机号 */
    public static String[] splitNameMobile(String text) {
        if (!StringUtils.hasText(text)) {
            return new String[]{"", ""};
        }
        String s = text.trim();
        Matcher m = MOBILE.matcher(s);
        if (m.find()) {
            String mobile = m.group();
            String name = (s.substring(0, m.start()) + s.substring(m.end())).trim();
            return new String[]{name, mobile};
        }
        return new String[]{s, ""};
    }

    private String findCityKey(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "";
        }
        String best = "";
        boolean bestIsStem = false;
        for (String key : cityToProvince.keySet()) {
            if (key.length() < 2) {
                continue;
            }
            int from = 0;
            while (from < raw.length()) {
                int index = raw.indexOf(key, from);
                if (index < 0) {
                    break;
                }
                if (cityHitOk(raw, index, key)) {
                    boolean stem = PROVINCE_STEMS.contains(key);
                    if (key.length() > best.length() || (key.length() == best.length() && bestIsStem && !stem)) {
                        best = key;
                        bestIsStem = stem;
                    }
                }
                from = index + 1;
            }
        }
        if (bestIsStem) {
            return "";
        }
        return best;
    }

    private static boolean cityHitOk(String raw, int index, String key) {
        int end = index + key.length();
        if (end >= raw.length()) {
            return true;
        }
        char next = raw.charAt(end);
        if (next == '省') {
            return false;
        }
        if (!key.endsWith("市") && !key.endsWith("州") && !key.endsWith("盟")) {
            return !raw.startsWith("自治区", end) && !raw.startsWith("维吾尔", end)
                    && !raw.startsWith("壮族", end) && !raw.startsWith("回族", end);
        }
        return true;
    }

    private boolean applyCityAnchor(Parsed parsed, String raw, String cityKey, StringBuilder fixedNote) {
        int index = raw.indexOf(cityKey);
        if (index < 0) {
            return false;
        }
        String before = raw.substring(0, index);
        String rest = raw.substring(index + cityKey.length());
        if (cityKey.endsWith("市") || cityKey.endsWith("自治州") || cityKey.endsWith("地区") || cityKey.endsWith("盟")) {
            parsed.city = cityKey;
        } else if (rest.startsWith("市")) {
            parsed.city = cityKey + "市";
            rest = rest.substring(1);
        } else {
            parsed.city = normalizeCityKey(cityKey);
        }
        String province = cityToProvince.get(normalizeCityKey(parsed.city));
        if (!StringUtils.hasText(province)) {
            province = cityToProvince.get(cityKey);
        }
        if (!StringUtils.hasText(parsed.province) && StringUtils.hasText(province)) {
            parsed.province = province;
        }
        before = stripLeadingProvince(before);
        Matcher district = DISTRICT.matcher(rest);
        if (district.find() && district.start() == 0) {
            parsed.district = district.group(1);
            rest = rest.substring(district.end());
        }
        parsed.detail = (before + rest).trim();
        fixedNote.append("已按地名补全市「").append(parsed.city).append("」；");
        return true;
    }

    /** 「市区」后面直接是路、街、弄、号院，这个区字不代表某个区县。 */
    private static boolean urbanAreaTail(String tail) {
        return tail.matches("^[\\u4e00-\\u9fa5]{1,12}(?:路|街|巷|弄|大道|胡同).*")
                || tail.startsWith("号院");
    }

    private static String stripLeadingProvince(String text) {
        if (!StringUtils.hasText(text)) {
            return "";
        }
        String rest = text;
        for (String[] alias : PROVINCE_ALIAS) {
            if (rest.startsWith(alias[1])) {
                rest = rest.substring(alias[1].length());
            } else if (rest.startsWith(alias[0])) {
                rest = rest.substring(alias[0].length());
                if (rest.startsWith("省")) {
                    rest = rest.substring(1);
                }
            }
        }
        if (rest.endsWith("省") || rest.endsWith("自治区") || rest.endsWith("市")) {
            return "";
        }
        return rest;
    }

    private String resolveDistrictByLandmark(String city, String detail) {
        String cityKey = normalizeCityKey(city);
        String hit = null;
        String hitLandmark = null;
        for (Map.Entry<String, String> e : landmarkToDistrict.entrySet()) {
            String key = e.getKey();
            int sep = key.indexOf('|');
            if (sep <= 0) {
                continue;
            }
            String c = key.substring(0, sep);
            String landmark = key.substring(sep + 1);
            if (!cityKey.equals(c) || !StringUtils.hasText(landmark)) {
                continue;
            }
            if (!detail.contains(landmark)) {
                continue;
            }
            if (hit != null && !hit.equals(e.getValue())) {
                return "";
            }
            if (hit == null || landmark.length() > hitLandmark.length()) {
                hit = e.getValue();
                hitLandmark = landmark;
            }
        }
        return hit == null ? "" : hit;
    }

    /** 少量快路径；新地址主要靠 AI，不必继续穷举。 */
    private static Map<String, String> buildLandmarkToDistrict() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("南昌市|紫金城", "东湖区");
        m.put("杭州市|星洲花园", "西湖区");
        m.put("上海市|拱极路", "浦东新区");
        m.put("襄阳市|东津世纪城", "东津新区");
        m.put("襄阳市|东津新区", "东津新区");
        return m;
    }

    private static Map<String, String> buildCityToProvince() {
        Map<String, String> m = new LinkedHashMap<>();
        put(m, "新疆维吾尔自治区", "乌鲁木齐", "克拉玛依", "吐鲁番", "哈密", "昌吉", "博尔塔拉", "巴音郭楞",
                "阿克苏", "克孜勒苏", "和田", "伊犁", "塔城", "阿勒泰", "石河子");
        m.put("喀什地区", "新疆维吾尔自治区");
        put(m, "浙江省", "杭州", "宁波", "温州", "嘉兴", "湖州", "绍兴", "金华", "衢州", "舟山", "台州", "丽水");
        put(m, "江西省", "南昌", "景德镇", "萍乡", "九江", "新余", "鹰潭", "赣州", "吉安", "宜春", "抚州", "上饶");
        put(m, "山东省", "济南", "青岛", "淄博", "枣庄", "东营", "烟台", "潍坊", "济宁", "泰安", "威海",
                "日照", "临沂", "德州", "聊城", "滨州", "菏泽");
        put(m, "山西省", "太原", "大同", "阳泉", "长治", "晋城", "朔州", "晋中", "运城", "忻州", "临汾", "吕梁");
        put(m, "广东省", "广州", "韶关", "深圳", "珠海", "汕头", "佛山", "江门", "湛江", "茂名", "肇庆",
                "惠州", "梅州", "汕尾", "河源", "阳江", "清远", "东莞", "中山", "潮州", "揭阳", "云浮");
        put(m, "湖北省", "武汉", "黄石", "十堰", "宜昌", "襄阳", "鄂州", "荆门", "孝感", "荆州", "黄冈",
                "咸宁", "随州");
        put(m, "湖南省", "长沙", "株洲", "湘潭", "衡阳", "邵阳", "岳阳", "常德", "张家界", "益阳", "郴州",
                "永州", "怀化", "娄底");
        put(m, "河南省", "郑州", "开封", "洛阳", "平顶山", "安阳", "鹤壁", "新乡", "焦作", "濮阳", "许昌",
                "漯河", "三门峡", "南阳", "商丘", "信阳", "周口", "驻马店");
        put(m, "河北省", "石家庄", "唐山", "秦皇岛", "邯郸", "邢台", "保定", "张家口", "承德", "沧州",
                "廊坊", "衡水");
        put(m, "江苏省", "南京", "无锡", "徐州", "常州", "苏州", "南通", "连云港", "淮安", "盐城", "扬州",
                "镇江", "泰州", "宿迁");
        put(m, "安徽省", "合肥", "芜湖", "蚌埠", "淮南", "马鞍山", "淮北", "铜陵", "安庆", "黄山", "滁州",
                "阜阳", "宿州", "六安", "亳州", "池州", "宣城");
        put(m, "福建省", "福州", "厦门", "莆田", "三明", "泉州", "漳州", "南平", "龙岩", "宁德");
        put(m, "四川省", "成都", "自贡", "攀枝花", "泸州", "德阳", "绵阳", "广元", "遂宁", "内江", "乐山",
                "南充", "眉山", "宜宾", "广安", "达州", "雅安", "巴中", "资阳");
        put(m, "云南省", "昆明", "曲靖", "玉溪", "保山", "昭通", "丽江", "普洱", "临沧");
        put(m, "贵州省", "贵阳", "六盘水", "遵义", "安顺");
        put(m, "陕西省", "西安", "铜川", "宝鸡", "咸阳", "渭南", "延安", "汉中", "榆林", "安康", "商洛");
        put(m, "甘肃省", "兰州", "嘉峪关", "金昌", "白银", "天水", "武威", "张掖", "平凉", "酒泉", "庆阳",
                "定西", "陇南");
        put(m, "辽宁省", "沈阳", "大连", "鞍山", "抚顺", "本溪", "丹东", "锦州", "营口", "阜新", "辽阳",
                "盘锦", "铁岭", "朝阳", "葫芦岛");
        put(m, "吉林省", "长春", "吉林", "四平", "辽源", "通化", "白山", "松原", "白城");
        put(m, "黑龙江省", "哈尔滨", "齐齐哈尔", "鸡西", "鹤岗", "双鸭山", "大庆", "伊春", "佳木斯", "七台河",
                "牡丹江", "黑河", "绥化");
        put(m, "广西壮族自治区", "南宁", "柳州", "桂林", "梧州", "北海", "防城港", "钦州", "贵港", "玉林",
                "百色", "贺州", "河池", "来宾", "崇左");
        put(m, "内蒙古自治区", "呼和浩特", "包头", "乌海", "赤峰", "通辽", "鄂尔多斯", "呼伦贝尔", "巴彦淖尔",
                "乌兰察布");
        put(m, "宁夏回族自治区", "银川", "石嘴山", "吴忠", "固原", "中卫");
        put(m, "青海省", "西宁", "海东");
        put(m, "海南省", "海口", "三亚", "三沙", "儋州");
        put(m, "西藏自治区", "拉萨", "日喀则", "昌都", "林芝", "山南", "那曲");
        return m;
    }

    private static void put(Map<String, String> map, String province, String... cities) {
        for (String c : cities) {
            String key = c.endsWith("市") ? c : c + "市";
            map.put(key, province);
            map.putIfAbsent(c, province);
        }
    }

    private static final class Parsed {
        String province = "";
        String city = "";
        String district = "";
        String detail = "";
    }
}
