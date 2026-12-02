package com.base.admin.domain.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

@Data
@Schema(description = "用 DeepSeek 总结选中的乐享文档")
public class LexiangKbSummarizeDTO {

    @NotEmpty(message = "请先选中知识")
    @Size(max = 5, message = "一次最多总结 5 篇")
    @Schema(description = "线上文档节点 ID，最多 5 篇", requiredMode = Schema.RequiredMode.REQUIRED)
    private List<@NotBlank(message = "知识节点 ID 不能为空") String> entryIds;
}
