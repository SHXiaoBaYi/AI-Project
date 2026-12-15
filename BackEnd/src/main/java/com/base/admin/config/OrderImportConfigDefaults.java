package com.base.admin.config;

/**
 * 导单配置默认值（与 UI / 种子一致）。
 */
public final class OrderImportConfigDefaults {

    private OrderImportConfigDefaults() {
    }

    public static final String GROUP_KEYWORD = "下单";
    /** 遗留字段占位；实际出表窗口由 A/B 时段接管，不再按每日时刻触发。 */
    public static final String DAILY_COLLECT_TIME = "20:00";
    public static final String DEFAULT_RULE_NAME = "默认下单群汇总";
    public static final String RESULT_HINT = "提示：下单群须 @ 小灵通收录订单（平时不回复）。"
            + "本规则的交易单号时间段到点后，按上一段自动回群推送下载ERP、报单、审单。"
            + "群内不生成发货单，也不自动写入企得宝。";
}
