package com.base.admin.domain.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "乐享团队、知识库或知识节点")
public class LexiangKbNodeVO {

    @Schema(description = "乐享侧 ID")
    private String id;

    @Schema(description = "名称")
    private String name;

    @Schema(description = "节点类型：folder/file/page/video/audio/smartsheet；团队和知识库为空")
    private String entryType;

    @Schema(description = "是否有子节点")
    private Boolean hasChildren;

    @Schema(description = "知识库根目录节点 ID")
    private String rootEntryId;
}
