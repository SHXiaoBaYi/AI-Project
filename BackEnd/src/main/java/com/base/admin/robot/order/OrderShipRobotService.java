package com.base.admin.robot.order;

import com.base.admin.config.DingTalkProperties;
import com.base.admin.service.DingTalkAppService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import com.base.admin.robot.RobotCallContext;

/**
 * 生成发货单归属的钉钉机器人。
 */
@Service
@RequiredArgsConstructor
public class OrderShipRobotService {

    public static final String ROBOT_CODE = "dingnx93bzawd1ufgfkk";

    private final DingTalkProperties dingTalkProperties;
    private final DingTalkAppService dingTalkAppService;

    public String robotCode() {
        DingTalkProperties.ShipRobot ship = dingTalkProperties.getShipRobot();
        if (ship != null && StringUtils.hasText(ship.getClientId())) {
            return ship.getClientId().trim();
        }
        return ROBOT_CODE;
    }

    public boolean isShipRobot(String robotCode) {
        return StringUtils.hasText(robotCode) && robotCode().equalsIgnoreCase(robotCode.trim());
    }

    public DingTalkAppService.Credential credential() {
        DingTalkProperties.ShipRobot ship = dingTalkProperties.getShipRobot();
        if (ship != null && StringUtils.hasText(ship.getClientSecret())) {
            return new DingTalkAppService.Credential(robotCode(), ship.getClientSecret().trim());
        }
        DingTalkAppService.Credential main = dingTalkAppService.credential();
        if (main != null && robotCode().equalsIgnoreCase(main.clientId())) {
            return main;
        }
        return null;
    }

    /** 当前回调来自发货单机器人。 */
    public boolean currentIsShipRobot() {
        return isShipRobot(RobotCallContext.get());
    }

    /** 发货单机器人与当前主应用是同一个 ClientId 时，群里的导入文件仍由它处理。 */
    public boolean sameAsMainRobot() {
        DingTalkAppService.Credential main = dingTalkAppService.credential();
        return main != null && StringUtils.hasText(main.clientId())
                && robotCode().equalsIgnoreCase(main.clientId().trim());
    }

    public boolean generatesShipSheet(boolean group) {
        return currentIsShipRobot() && !group;
    }
}
