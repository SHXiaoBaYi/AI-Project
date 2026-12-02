package com.base.admin.domain.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
@Schema(description = "按当前用户的乐享身份搜索可见知识")
public class LexiangKbSearchDTO {

    @NotBlank(message = "请填写要查找的内容")
    @Size(max = 200, message = "查找内容不超过 200 字")
    @Schema(description = "搜索词", requiredMode = Schema.RequiredMode.REQUIRED)
    private String query;
}
