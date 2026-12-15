package com.base.admin.domain.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

@Data
@Schema(description = "保存导单汇总规则")
public class RobotOrderImportRuleDTO {

    @Schema(description = "规则名称")
    private String ruleName;

    @NotBlank(message = "请填写群名关键字")
    @Schema(description = "群名包含关键字", requiredMode = Schema.RequiredMode.REQUIRED, example = "下单")
    private String groupTitleKeyword;

    @NotBlank(message = "请填写每日汇总时刻")
    @Pattern(regexp = "^([01]\\d|2[0-3]):[0-5]\\d$", message = "时刻格式应为 HH:mm，如 16:00")
    @Schema(description = "每日汇总时刻 HH:mm", requiredMode = Schema.RequiredMode.REQUIRED, example = "16:00")
    private String collectTime;

    @NotNull(message = "请选择是否启用")
    @Schema(description = "是否启用 1/0", requiredMode = Schema.RequiredMode.REQUIRED)
    private Integer enabled;

    @NotNull(message = "请选择是否统一出表")
    @Schema(description = "发现变更后统一出表 1/0", requiredMode = Schema.RequiredMode.REQUIRED)
    private Integer unifyChangeEnabled;

    @Schema(description = "排序")
    private Integer sortOrder;

    @Schema(description = "本规则的导单结果提示，空则用默认文案")
    private String resultHint;
}
