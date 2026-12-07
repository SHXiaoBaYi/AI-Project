package com.base.admin.domain.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.Map;

@Data
@Schema(description = "企业得宝(7debao) POP 连接测试参数；凭证留空时回退到已保存配置，不落库额外信息")
public class OnlineKfDebaoTestDTO {

    @Schema(description = "环境：test=测试环境 apitest.7debao.com，prod=正式环境 api.7debao.com；留空用已保存配置或 test", example = "test")
    private String env;

    @Schema(description = "开放平台分配的 clientId；留空用已保存配置")
    private String clientId;

    @Schema(description = "开放平台分配的 client secret，仅用于本次签名；留空用已保存配置")
    private String clientSecret;

    @Schema(description = "partner_id，默认 foonsu-sdk-java-httpdns-20191113", example = "foonsu-sdk-java-httpdns-20191113")
    private String partnerId;

    @Schema(description = "要调用的接口名称，默认 foonsu.erp.warehouse.list", example = "foonsu.erp.warehouse.list")
    private String method;

    @Schema(description = "业务参数（作为请求 body 的 JSON 键值对），可为空")
    private Map<String, Object> bizParams;
}
