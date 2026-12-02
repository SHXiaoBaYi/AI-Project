package com.base.admin.domain.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

@Data
@Schema(description = "用 DeepSeek 总结当前成员选中的可见知识")
public class LexiangKbSummarizeDTO {

    @NotEmpty(message = "请先选中知识")
    @Size(max = 5, message = "一次最多总结 5 条")
    @Valid
    @Schema(description = "选中的知识，最多 5 条", requiredMode = Schema.RequiredMode.REQUIRED)
    private List<LexiangKbSummarizeItemDTO> items;
}
