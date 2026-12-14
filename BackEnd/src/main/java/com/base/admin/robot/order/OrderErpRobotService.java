package com.base.admin.robot.order;

import com.base.admin.config.DingTalkProperties;
import com.base.admin.robot.RobotCallContext;
import com.base.admin.service.DingTalkAppService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * ERP 订单助手归属的钉钉机器人。
 */
@Service
@RequiredArgsConstructor
public class OrderErpRobotService {

    public static final String ROBOT_CODE = "dingka8wptf8pbhlahxu";

    private final DingTalkProperties dingTalkProperties;
    private final DingTalkAppService dingTalkAppService;

    public String robotCode() {
        DingTalkProperties.ErpRobot erp = dingTalkProperties.getErpRobot();
        if (erp != null && StringUtils.hasText(erp.getClientId())) {
            return erp.getClientId().trim();
        }
        return ROBOT_CODE;
    }

    public boolean isErpRobot(String robotCode) {
        return StringUtils.hasText(robotCode) && robotCode().equalsIgnoreCase(robotCode.trim());
    }

    public DingTalkAppService.Credential credential() {
        DingTalkProperties.ErpRobot erp = dingTalkProperties.getErpRobot();
        if (erp != null && StringUtils.hasText(erp.getClientSecret())) {
            return new DingTalkAppService.Credential(robotCode(), erp.getClientSecret().trim());
        }
        DingTalkAppService.Credential main = dingTalkAppService.credential();
        if (main != null && robotCode().equalsIgnoreCase(main.clientId())) {
            return main;
        }
        return null;
    }

    public boolean currentIsErpRobot() {
        return isErpRobot(RobotCallContext.get());
    }
}
