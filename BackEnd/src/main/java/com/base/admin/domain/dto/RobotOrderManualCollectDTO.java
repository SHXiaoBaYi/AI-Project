package com.base.admin.domain.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
@Schema(description = "把漏掉的订单原文按群内 @ 收录补进指定群")
public class RobotOrderManualCollectDTO {

    @NotBlank(message = "请选择群")
    @Schema(description = "群 openConversationId", requiredMode = Schema.RequiredMode.REQUIRED)
    private String openConversationId;

    @NotBlank(message = "请粘贴订单原文")
    @Schema(description = "当时没被识别到的订单消息原文", requiredMode = Schema.RequiredMode.REQUIRED)
    private String content;

    @Schema(description = "收录时间，写成群里发出这条消息的时间。留空则用现在", example = "2026-12-17 18:06:00")
    private String collectedAt;

    @Schema(description = "收录人，写成当时在群里发出这条消息的人", example = "阳阳")
    private String collectorName;
}
