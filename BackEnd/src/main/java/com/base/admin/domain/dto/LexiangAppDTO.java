package com.base.admin.domain.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
@Schema(description = "乐享知识库应用凭证")
public class LexiangAppDTO {

    @NotBlank(message = "请填写 AppKey")
    @Schema(description = "乐享管理后台 AppKey", requiredMode = Schema.RequiredMode.REQUIRED)
    private String appKey;

    @Schema(description = "乐享管理后台 AppSecret；留空表示不修改已保存的密钥")
    private String appSecret;

    @NotNull(message = "请选择是否启用")
    @Schema(description = "是否启用 1=启用 0=停用", requiredMode = Schema.RequiredMode.REQUIRED, example = "1")
    private Integer enabled;
}
