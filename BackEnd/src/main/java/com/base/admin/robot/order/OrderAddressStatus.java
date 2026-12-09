package com.base.admin.robot.order;

/**
 * 地址引擎分级：OK 可导入；FIXED 已自动补全可导入；BLOCK 不可写入 ERP 导入表。
 */
public enum OrderAddressStatus {
    OK,
    FIXED,
    BLOCK
}
