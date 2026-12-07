package com.base.admin.domain.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.LinkedHashMap;
import java.util.Map;

@Data
@Schema(description = "企业得宝(7debao) POP 连接测试结果")
public class OnlineKfDebaoTestVO {

    @Schema(description = "是否连通（HTTP 2xx 即视为连通）")
    private Boolean success;

    @Schema(description = "实际请求的网关地址", example = "https://apitest.7debao.com/router/api")
    private String gateway;

    @Schema(description = "本次使用的接口名称", example = "foonsu.erp.warehouse.list")
    private String method;

    @Schema(description = "按公共参数生成的 MD5 签名（小写 32 位）")
    private String sign;

    @Schema(description = "实际发出的完整 URL（含公共参数与 sign）")
    private String requestUrl;

    @Schema(description = "POST body 中的业务参数 JSON")
    private String requestBody;

    @Schema(description = "网关返回的原始响应文本")
    private String responseBody;

    @Schema(description = "HTTP 状态码")
    private Integer httpStatus;

    @Schema(description = "耗时（毫秒）")
    private Long elapsedMs;

    @Schema(description = "参与签名的公共参数（不含 secret）")
    private Map<String, String> commonParams = new LinkedHashMap<>();

    @Schema(description = "失败原因；成功时为空")
    private String error;
}
