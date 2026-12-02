package com.base.admin.domain.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
@Schema(description = "送去总结的一条可见知识")
public class LexiangKbSummarizeItemDTO {

    @NotBlank(message = "知识标题不能为空")
    @Size(max = 200, message = "标题不超过 200 字")
    @Schema(description = "标题", requiredMode = Schema.RequiredMode.REQUIRED)
    private String title;

    @Size(max = 8000, message = "片段不超过 8000 字")
    @Schema(description = "当前成员已读到的片段")
    private String content;

    @Schema(description = "线上文档节点 ID；有则按该成员身份再拉全文")
    private String entryId;
}
