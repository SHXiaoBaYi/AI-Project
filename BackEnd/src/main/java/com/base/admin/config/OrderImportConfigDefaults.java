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
    public static final String RESULT_HINT = "提示：下单群只记录已确认的订单文字或发货单文件。"
            + "定时或 @「生成导入文件」后，按「上次生成成功 → 现在」汇总，发出 ERP-精品门店订单导入表格.xls"
            + "（有冷鲜再加 ERP-冷鲜顺丰导入表格.xls）。群内不生成发货单，也不写入企得宝。";
}
