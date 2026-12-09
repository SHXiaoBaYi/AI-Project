package com.base.admin.config;

/**
 * 导单配置默认值（与 UI / 种子一致）。
 */
public final class OrderImportConfigDefaults {

    private OrderImportConfigDefaults() {
    }

    public static final String GROUP_KEYWORD = "下单";
    public static final String DAILY_COLLECT_TIME = "16:00";
    public static final String DEFAULT_RULE_NAME = "默认下单群汇总";
    public static final String RESULT_HINT = "提示：按「导单配置」中的规则，群名含对应关键字的群会在设定时刻统一复查当日聊天；"
            + "若已记录的导单信息后续有变更，将合并后重新发出最新发货单/核对/ERP 表，请以该时刻后最新附件为准。";
}
