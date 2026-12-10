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
    public static final String RESULT_HINT = "提示：按「导单配置」规则，匹配群在设定时刻会主动拉取群消息并汇总"
            + "「上次成功 → 现在」（从未成功则从机器人进群时间起），按模板发出发货单 / ERP 精品（有冷鲜再加冷鲜顺丰表）；"
            + "请以该时刻后最新附件为准。群内粘贴订单请 @机器人；立刻出表请 @「生成发货单」，"
            + "核对发货单后 @「已核对发货单」，按 ERP 精品表和冷鲜顺丰表写入企得宝。";
}
