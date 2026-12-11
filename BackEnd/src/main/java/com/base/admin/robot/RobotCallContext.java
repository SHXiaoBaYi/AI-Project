package com.base.admin.robot;

/**
 * 当前回调所属的钉钉机器人编码，供下载文件和发送发货单时选用对应应用凭证。
 */
public final class RobotCallContext {

    private static final ThreadLocal<String> ROBOT_CODE = new ThreadLocal<>();

    private RobotCallContext() {
    }

    public static void set(String robotCode) {
        ROBOT_CODE.set(robotCode == null ? "" : robotCode.trim());
    }

    public static String get() {
        String code = ROBOT_CODE.get();
        return code == null ? "" : code;
    }

    public static void clear() {
        ROBOT_CODE.remove();
    }
}
