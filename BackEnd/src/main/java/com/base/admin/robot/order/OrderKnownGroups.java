package com.base.admin.robot.order;

import java.util.List;

/** 要听右键撤回的三个下单群。群名含「下单」，登记后按这个名单核对。 */
public final class OrderKnownGroups {

    public static final List<String> TITLES = List.of(
            "玛挪亚下单群",
            "沙番下单群",
            "企得宝机器人导单测试-下单"
    );

    private OrderKnownGroups() {
    }
}
