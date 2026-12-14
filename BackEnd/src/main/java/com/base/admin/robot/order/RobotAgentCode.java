package com.base.admin.robot.order;

/**
 * 导单三机器人档案。
 */
public enum RobotAgentCode {
    /** 发货单机器人：仅单聊 */
    SHIP,
    /** 小灵通：下单群收集 + 闲忙/链接 */
    COLLECT,
    /** ERP 订单助手：仅单聊 */
    ERP
}
