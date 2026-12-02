package com.base.admin.domain.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "当前登录人在乐享侧的调用身份")
public class LexiangCallerVO {

    @Schema(description = "系统用户 ID")
    private Long userId;

    @Schema(description = "登录名")
    private String username;

    @Schema(description = "姓名")
    private String nickname;

    @Schema(description = "乐享员工帐号；未绑定时为空")
    private String staffId;

    @Schema(description = "乐享成员姓名")
    private String staffName;

    @Schema(description = "是否已绑定乐享员工帐号")
    private Boolean bound;
}
