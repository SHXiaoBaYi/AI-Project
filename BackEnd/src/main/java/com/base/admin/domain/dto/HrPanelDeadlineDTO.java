package com.base.admin.domain.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.time.LocalDate;

@Data
@Schema(description = "招聘面板维护任务截止日期")
public class HrPanelDeadlineDTO {

    @NotNull
    @Schema(description = "招聘需求ID", example = "1", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long requisitionId;

    @Schema(description = "任务截止日期 yyyy-MM-dd，空表示清除", example = "2026-12-31", nullable = true)
    private LocalDate deadlineDate;
}
