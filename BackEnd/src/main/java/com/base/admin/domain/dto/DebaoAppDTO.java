package com.base.admin.domain.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
@Schema(description = "企得宝(7debao)开放平台应用凭证")
public class DebaoAppDTO {

    @NotBlank(message = "请填写 client_id")
    @Schema(description = "开放平台分配的 clientId", requiredMode = Schema.RequiredMode.REQUIRED)
    private String clientId;

    @Schema(description = "开放平台分配的 client secret；留空表示不修改已保存的密钥")
    private String clientSecret;

    @Schema(description = "开放平台分配的 random_number")
    private String randomNumber;

    @Schema(description = "默认网关环境：test=测试 apitest.7debao.com，prod=正式 api.7debao.com", example = "test")
    private String gatewayEnv;

    @NotNull(message = "请选择是否启用")
    @Schema(description = "是否启用 1=启用 0=停用", requiredMode = Schema.RequiredMode.REQUIRED, example = "1")
    private Integer enabled;
}
