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
    public static final String RESULT_HINT = "提示：下单群须 @ 小灵通收录订单/发货单/改单（平时不回复）。"
            + "A（14:00–20:00）与 B（20:00–次日14:00）到点后，按「上一段 A/B」自动回群推送 ERP 导入表"
            + "（精品门店；有冷鲜再加冷鲜顺丰）。产品汇总/订单快照/一天汇总不私聊推送，"
            + "请在 ERP 助手单聊发送「一天汇总」「时段汇总」「订单快照」自取。群内不生成发货单，也不自动写入企得宝。";
}
