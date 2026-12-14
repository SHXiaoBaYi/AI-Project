package com.base.admin.robot.order;

import com.base.admin.robot.RobotCallContext;
import com.base.admin.service.DingTalkAppService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 按当前回调 robotCode 解析三机器人档案。
 */
@Service
@RequiredArgsConstructor
public class OrderRobotAgentService {

    private final OrderShipRobotService shipRobotService;
    private final OrderErpRobotService erpRobotService;
    private final DingTalkAppService dingTalkAppService;

    public RobotAgentCode resolve(String robotCode) {
        if (shipRobotService.isShipRobot(robotCode)) {
            return RobotAgentCode.SHIP;
        }
        if (erpRobotService.isErpRobot(robotCode)) {
            return RobotAgentCode.ERP;
        }
        return RobotAgentCode.COLLECT;
    }

    public RobotAgentCode current() {
        String code = RobotCallContext.get();
        if (!StringUtils.hasText(code)) {
            DingTalkAppService.Credential main = dingTalkAppService.credential();
            code = main == null ? "" : main.clientId();
        }
        return resolve(code);
    }
}
