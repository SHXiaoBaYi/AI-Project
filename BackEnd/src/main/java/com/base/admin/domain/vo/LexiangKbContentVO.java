package com.base.admin.domain.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "乐享线上文档正文")
public class LexiangKbContentVO {

    @Schema(description = "知识节点 ID")
    private String id;

    @Schema(description = "文档标题")
    private String name;

    @Schema(description = "节点类型，线上文档为 page")
    private String entryType;

    @Schema(description = "去掉 HTML 后的正文")
    private String text;

    @Schema(description = "正文是否因过长被截断")
    private Boolean truncated;
}
