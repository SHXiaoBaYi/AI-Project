package com.base.admin.domain.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
@Schema(description = "导单配置页按订单号查企得宝")
public class RobotOrderDebaoLookupDTO {

    @NotBlank(message = "请填写订单号")
    @Schema(description = "企得宝订单号", example = "SO281A0902929669", requiredMode = Schema.RequiredMode.REQUIRED)
    private String orderNo;
}
