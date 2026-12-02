package com.base.admin.domain.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

@Data
@Schema(description = "DeepSeek 对选中乐享文档的总结")
public class LexiangKbSummaryVO {

    @Schema(description = "总结正文")
    private String summary;

    @Schema(description = "实际送进模型的文档标题")
    private List<String> documentNames;
}
