package com.base.admin.robot.order;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 单测里代替真实地址模型。只按用例回放省市区，不参与线上判断。
 */
final class TestAddressAi extends OrderAddressAiAssist {

    private static final Pattern PROVINCE = Pattern.compile(
            "^((?:北京|天津|上海|重庆)市?|[\u4e00-\u9fa5]{2,12}(?:省|自治区|特别行政区))");
    private static final Pattern CITY = Pattern.compile(
            "^([\u4e00-\u9fa5]{2,12}?(?:市|自治州|地区|盟))");
    private static final Pattern DISTRICT = Pattern.compile(
            "^([\\u4e00-\\u9fa5]{2,12}?(?:自治县|林区|新区|(?<![小社校园])区|县|市|旗))");

    TestAddressAi() {
        super(null, new ObjectMapper());
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public Optional<AdminFill> completeAdmin(String rawAddress, String province, String city,
                                             String district, String detail) {
        AdminFill fill = fill(rawAddress);
        return fill == null ? Optional.empty() : Optional.of(fill);
    }

    @Override
    public void completeBatch(List<AdminRequest> requests) {
        if (requests == null) {
            return;
        }
        for (AdminRequest req : requests) {
            if (req == null) {
                continue;
            }
            AdminFill fill = fill(req.raw());
            remember(req, fill == null ? Optional.empty() : Optional.of(fill));
        }
    }

    private static AdminFill fill(String rawAddress) {
        String raw = rawAddress == null ? "" : rawAddress.replaceAll("\\s+", "");
        if (raw.startsWith("中国")) {
            raw = raw.substring(2);
        }
        if (raw.contains("宁化县")) {
            return new AdminFill("福建省", "三明市", "宁化县", "回放");
        }
        if (raw.contains("紫金城")) {
            return new AdminFill("江西省", "南昌市", "东湖区", "回放");
        }
        if (raw.contains("星洲花园") || raw.contains("文三路")) {
            return new AdminFill("浙江省", "杭州市", "西湖区", "回放");
        }
        if (raw.contains("拱极路")) {
            return new AdminFill("上海市", "上海市", "浦东新区", "回放");
        }
        if (raw.contains("邵东市")) {
            return new AdminFill("湖南省", "邵阳市", "邵东市", "回放");
        }
        if (raw.contains("东津世纪城") || raw.contains("东津新区")) {
            return new AdminFill("湖北省", "襄阳市", "东津新区", "回放");
        }
        if (raw.contains("湘乡市")) {
            return new AdminFill("湖南省", "湘潭市", "湘乡市", "回放");
        }
        if (raw.contains("经区") && raw.contains("威海")) {
            return new AdminFill("山东省", "威海市", "经济技术开发区", "回放");
        }
        if (raw.contains("沙区") && raw.contains("乌鲁木齐")) {
            return new AdminFill("新疆维吾尔自治区", "乌鲁木齐市", "沙依巴克区", "回放");
        }
        if (raw.contains("沙坪坝") && !raw.contains("沙坪坝区")) {
            return new AdminFill("重庆市", "重庆市", "沙坪坝区", "回放");
        }
        if (raw.contains("九龙坡")) {
            return new AdminFill("重庆市", "重庆市", "九龙坡区", "回放");
        }
        if (raw.contains("天长市") && !raw.contains("滁州")) {
            return new AdminFill("安徽省", "滁州市", "天长市", "回放");
        }
        if (raw.contains("宝应县") && !raw.contains("扬州")) {
            return new AdminFill("江苏省", "扬州市", "宝应县", "回放");
        }
        if (raw.contains("喀什市") && !raw.contains("喀什地区")) {
            return new AdminFill("新疆维吾尔自治区", "喀什地区", "喀什市", "回放");
        }
        if (raw.contains("萧山区") && !raw.contains("杭州")) {
            return new AdminFill("浙江省", "杭州市", "萧山区", "回放");
        }
        if (raw.contains("杭州市") && raw.contains("萧山区") && !raw.contains("浙江")) {
            return new AdminFill("浙江省", "杭州市", "萧山区", "回放");
        }
        String rest = raw.replace("-", "");
        String province = "";
        Matcher pm = PROVINCE.matcher(rest);
        if (pm.find()) {
            province = pm.group(1);
            rest = rest.substring(pm.end());
        }
        String city = "";
        if (province.matches("北京|天津|上海|重庆") || province.endsWith("市")
                && (province.startsWith("北京") || province.startsWith("天津")
                || province.startsWith("上海") || province.startsWith("重庆"))) {
            if (!province.endsWith("市")) {
                province = province + "市";
            }
            city = province;
        } else {
            Matcher cm = CITY.matcher(rest);
            if (cm.find()) {
                city = cm.group(1);
                rest = rest.substring(cm.end());
            }
        }
        String district = "";
        Matcher dm = DISTRICT.matcher(rest);
        if (dm.find()) {
            district = dm.group(1);
        }
        if (province.isEmpty() || city.isEmpty()) {
            return null;
        }
        return new AdminFill(province, city, district, "回放");
    }
}
