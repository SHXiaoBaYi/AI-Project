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
}
