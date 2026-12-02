package com.base.admin.domain.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
@Schema(description = "把系统用户绑定到乐享员工帐号")
public class LexiangUserBindDTO {

    @NotNull(message = "请选择系统用户")
    @Schema(description = "系统用户 ID", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long userId;

    @Schema(description = "乐享员工帐号，即 x-staff-id；留空表示解除绑定")
    private String staffId;
}
