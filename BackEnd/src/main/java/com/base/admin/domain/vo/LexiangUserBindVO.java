package com.base.admin.domain.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "系统用户与乐享员工帐号的对应关系")
public class LexiangUserBindVO {

    @Schema(description = "系统用户 ID")
    private Long userId;

    @Schema(description = "登录名")
    private String username;

    @Schema(description = "姓名")
    private String nickname;

    @Schema(description = "乐享员工帐号")
    private String staffId;

    @Schema(description = "乐享成员姓名")
    private String staffName;
}
