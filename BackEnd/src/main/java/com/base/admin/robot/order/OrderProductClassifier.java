package com.base.admin.robot.order;

import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 精品门店 vs 冷鲜顺丰分流（用于选择 ERP 导入模板）。
 */
@Component
public class OrderProductClassifier {

    public boolean isColdFresh(OrderLine line) {
        if (line == null) {
            return false;
        }
        if (line.getColdFresh() != null) {
            return line.getColdFresh();
        }
        String blob = (nullToEmpty(line.getProductName()) + " "
                + nullToEmpty(line.getRemark()) + " "
                + nullToEmpty(line.getGoodsMatchNote())).toLowerCase();
        return blob.contains("冷鲜")
                || blob.contains("泡沫箱")
                || blob.contains("装肉")
                || blob.contains("生鲜")
                || blob.contains("发新疆顺丰")
                || blob.contains("新疆顺丰")
                || blob.contains("顺丰冷");
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
