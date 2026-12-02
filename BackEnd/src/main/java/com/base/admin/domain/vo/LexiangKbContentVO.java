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

    @Schema(description = "去掉标记后的正文；图片没有文字时为空")
    private String text;

    @Schema(description = "正文是否因过长被截断")
    private Boolean truncated;

    @Schema(description = "在乐享中打开的地址")
    private String openUrl;

    @Schema(description = "原文件下载地址，约 60 分钟内有效")
    private String downloadUrl;

    @Schema(description = "是否为图片，可直接用下载地址预览")
    private Boolean image;

    @Schema(description = "正文来源：page 线上文档，parsed 乐享解析，file 原文件抽取，flink 外链页面，ocr 图片识别，asr 音视频转写")
    private String textKind;
}
