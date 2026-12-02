package com.base.admin.domain.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "乐享换票连通结果")
public class LexiangProbeVO {

    @Schema(description = "token 类型", example = "Bearer")
    private String tokenType;

    @Schema(description = "本次返回的有效秒数", example = "7200")
    private Integer expiresIn;

    @Schema(description = "按本次响应推算的到期时间", example = "2026-12-02 12:00:00")
    private String expireAt;

    @Schema(description = "是否已写入全站缓存。凭证与已保存的不一致时只探测，不覆盖缓存")
    private Boolean cached;
}
