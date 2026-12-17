package com.base.admin.robot.order;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 地址补全 + OK/FIXED/BLOCK 分级。
 * 省、地级市、区县只由 AI 根据完整地址判断，不用规则表猜测。门牌沿用原文，禁止编造。
 */
@Component
public class OrderAddressEngine {

    private static final Pattern MOBILE = Pattern.compile("(?:1\\d{10}|400\\d{7})");
    /** 详细地址需含可派送粒度 */
    private static final Pattern DETAIL_OK = Pattern.compile(
            "[0-9０-９]+\\s*号|[0-9０-９]+\\s*[-－]\\s*[0-9０-９]+|号楼|栋|幢|单元|室|层|楼|弄|村|组|小区|校区|山庄|园|苑|大厦|广场|花园|院|巷|道\\d|路\\d|镇[\u4e00-\u9fa5]{2,}");

    private final OrderAddressAiAssist aiAssist;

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
        String province = "";
        String city = "";
        String district = "";
        if (aiAssist != null && aiAssist.available()) {
            Optional<OrderAddressAiAssist.AdminFill> fill = aiAssist.completeAdmin(raw, "", "", "", "");
            if (fill.isPresent()) {
                province = fill.get().province() == null ? "" : fill.get().province().trim();
                city = fill.get().city() == null ? "" : fill.get().city().trim();
                district = fill.get().district() == null ? "" : fill.get().district().trim();
            }
        }
        String detail = detailAfter(raw, province, city, district);
        line.setProvince(province);
        line.setCity(city);
        line.setDistrict(district);
        line.setDetailAddress(detail);
        line.setFullAddress(joinAddress(province, city, district, detail));

        if (!StringUtils.hasText(province) || !StringUtils.hasText(city)) {
            line.setAddressStatus(OrderAddressStatus.BLOCK);
            line.setAddressNote("地址模型没有判断出省或市");
            return;
        }
        if (!StringUtils.hasText(district)) {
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

        StringBuilder fixedNote = new StringBuilder();
        if (!alreadyIn(raw, province)) {
            fixedNote.append("已补省份「").append(province).append("」；");
        }
        if (!alreadyIn(raw, city)) {
            fixedNote.append("已补城市「").append(city).append("」；");
        }
        if (!alreadyIn(raw, district)) {
            fixedNote.append("已补区/县「").append(district).append("」；");
        }
        if (!fixedNote.isEmpty()) {
            line.setAddressStatus(OrderAddressStatus.FIXED);
            line.setAddressNote(fixedNote.toString().replaceAll("；$", ""));
        } else {
            line.setAddressStatus(OrderAddressStatus.OK);
            line.setAddressNote("");
        }
    }

    public void enrichAll(OrderBatch batch) {
        if (batch == null || batch.getLines() == null) {
            return;
        }
        enrichAllNow(batch);
    }

    /**
     * 地址补全一律先把完整地址交给 DeepSeek。allowAi 保留给旧调用，不再跳过模型。
     */
    public void enrichAll(OrderBatch batch, boolean allowAi) {
        enrichAll(batch);
    }

    private void enrichAllNow(OrderBatch batch) {
        if (aiAssist != null && aiAssist.available()) {
            List<OrderAddressAiAssist.AdminRequest> requests = new ArrayList<>();
            for (OrderLine line : batch.getLines()) {
                String raw = normalize(line.getRawAddress());
                if (!StringUtils.hasText(raw)) {
                    continue;
                }
                requests.add(new OrderAddressAiAssist.AdminRequest(raw, "", "", "", ""));
            }
            if (!requests.isEmpty()) {
                aiAssist.completeBatch(requests);
            }
        }
        for (OrderLine line : batch.getLines()) {
            enrich(line);
        }
    }

    /** 去掉已经被模型认出的省市区，剩下的是详细地址。不猜测区县。 */
    static String detailAfter(String raw, String province, String city, String district) {
        String rest = raw == null ? "" : raw;
        rest = cutToken(rest, province);
        if (StringUtils.hasText(city) && !city.equals(province)) {
            rest = cutToken(rest, city);
        }
        rest = cutToken(rest, district);
        rest = cutLeadingStem(rest, province);
        if (StringUtils.hasText(city) && !city.equals(province)) {
            rest = cutLeadingStem(rest, city);
        }
        rest = stripReplacedAdmin(rest, district);
        rest = cutLeadingStem(rest, district);
        if (StringUtils.hasText(district) && district.contains("经济技术开发区") && rest.startsWith("经区")) {
            rest = rest.substring("经区".length());
        }
        rest = rest.replaceAll("^-+", "");
        if (rest.startsWith("区") && urbanAreaTail(rest.substring(1))) {
            rest = rest.substring(1);
        }
        return rest;
    }

    /** 区县名写在详细地址开头、又没带「区/县」时，补上正式区县后不再重复这一截。 */
    private static String cutToken(String text, String token) {
        if (!StringUtils.hasText(text) || !StringUtils.hasText(token)) {
            return text == null ? "" : text;
        }
        int index = text.indexOf(token);
        if (index < 0) {
            return text;
        }
        return text.substring(0, index) + text.substring(index + token.length());
    }

    private static String cutLeadingStem(String text, String admin) {
        if (!StringUtils.hasText(text) || !StringUtils.hasText(admin)) {
            return text == null ? "" : text;
        }
        String stem = stemOf(admin);
        String rest = text;
        if (stem.length() >= 2 && rest.startsWith(stem)) {
            String after = rest.substring(stem.length());
            boolean street = after.startsWith("街") || after.startsWith("路") || after.startsWith("道")
                    || after.startsWith("巷") || after.startsWith("弄");
            if (!street) {
                rest = after;
                if (rest.startsWith("省") || rest.startsWith("市")) {
                    rest = rest.substring(1);
                }
            }
        }
        return rest.replaceAll("^-+", "");
    }

    static boolean alreadyIn(String raw, String admin) {
        if (!StringUtils.hasText(raw) || !StringUtils.hasText(admin)) {
            return false;
        }
        if (raw.contains(admin)) {
            return true;
        }
        String stem = stemOf(admin);
        return stem.length() >= 2 && raw.contains(stem);
    }

    private static String stemOf(String admin) {
        if (admin.endsWith("维吾尔自治区") || admin.endsWith("壮族自治区") || admin.endsWith("回族自治区")) {
            return admin.substring(0, admin.length() - 5);
        }
        if (admin.endsWith("自治区")) {
            return admin.substring(0, admin.length() - 3);
        }
        if (admin.endsWith("特别行政区")) {
            return admin.substring(0, admin.length() - 5);
        }
        if ((admin.endsWith("区") || admin.endsWith("县") || admin.endsWith("市") || admin.endsWith("旗")
                || admin.endsWith("省")) && admin.length() > 1) {
            return admin.substring(0, admin.length() - 1);
        }
        return admin;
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

    /** 「市区」后面直接是路、街、弄、号院，这个区字不代表某个区县。 */
    private static boolean urbanAreaTail(String tail) {
        return tail.matches("^[\\u4e00-\\u9fa5]{1,12}(?:路|街|巷|弄|大道|胡同).*")
                || tail.startsWith("号院");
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
}
