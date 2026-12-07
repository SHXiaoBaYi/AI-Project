package com.base.admin.domain.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "企得宝(7debao)开放平台应用配置")
public class DebaoAppVO {

    @Schema(description = "client_id")
    private String clientId;

    @Schema(description = "已保存密钥的脱敏展示，如 d4wg****9L")
    private String clientSecretMasked;

    @Schema(description = "是否已保存密钥")
    private Boolean hasClientSecret;

    @Schema(description = "random_number")
    private String randomNumber;

    @Schema(description = "默认网关环境：test / prod", example = "test")
    private String gatewayEnv;

    @Schema(description = "是否启用 1=启用 0=停用")
    private Integer enabled;
}
