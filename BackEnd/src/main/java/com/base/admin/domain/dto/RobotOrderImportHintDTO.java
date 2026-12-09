package com.base.admin.domain.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
@Schema(description = "导单结果提示文案")
public class RobotOrderImportHintDTO {

    @NotBlank(message = "请填写提示文案")
    @Schema(description = "即时导单摘要末尾提示", requiredMode = Schema.RequiredMode.REQUIRED)
    private String resultHint;
}
