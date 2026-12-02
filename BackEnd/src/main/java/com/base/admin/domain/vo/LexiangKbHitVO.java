package com.base.admin.domain.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "当前乐享成员能读到的一条知识")
public class LexiangKbHitVO {

    @Schema(description = "标题")
    private String title;

    @Schema(description = "乐享返回的相关片段")
    private String content;

    @Schema(description = "乐享文档链接")
    private String url;

    @Schema(description = "文件类型，线上文档为 page")
    private String fileType;

    @Schema(description = "能解析出的线上文档节点 ID，没有则为空")
    private String entryId;
}
