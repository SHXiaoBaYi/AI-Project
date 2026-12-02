package com.base.admin.domain.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "乐享知识库应用配置与共用 access_token 状态")
public class LexiangAppVO {

    @Schema(description = "乐享管理后台 AppKey")
    private String appKey;

    @Schema(description = "AppSecret 脱敏展示")
    private String appSecretMasked;

    @Schema(description = "是否已保存 AppSecret")
    private Boolean hasAppSecret;

    @Schema(description = "是否启用 1=启用 0=停用", example = "1")
    private Integer enabled;

    @Schema(description = "换票地址", example = "https://lxapi.lexiangla.com/cgi-bin/token")
    private String tokenUrl;

    @Schema(description = "票状态：NONE 未换票 / VALID 有效 / EXPIRING 进入提前换票窗口 / EXPIRED 已过期")
    private String tokenState;

    @Schema(description = "响应中的 token_type", example = "Bearer")
    private String tokenType;

    @Schema(description = "当前票到期时间", example = "2026-12-02 12:00:00")
    private String expireAt;

    @Schema(description = "当前票获取时间", example = "2026-12-02 10:00:00")
    private String obtainedAt;

    @Schema(description = "当前频率窗口内已换票次数", example = "1")
    private Integer windowFetchCount;

    @Schema(description = "频率窗口允许的换票次数", example = "20")
    private Integer rateLimit;

    @Schema(description = "频率窗口秒数", example = "600")
    private Integer rateWindowSeconds;

    @Schema(description = "到期前多少秒自动换票", example = "300")
    private Integer refreshAheadSeconds;
}
