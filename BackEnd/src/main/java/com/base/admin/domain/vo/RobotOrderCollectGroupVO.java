package com.base.admin.domain.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "可补录的群")
public class RobotOrderCollectGroupVO {

    @Schema(description = "群 openConversationId")
    private String openConversationId;

    @Schema(description = "群名称")
    private String title;
}
