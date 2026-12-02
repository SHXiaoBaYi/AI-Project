package com.base.admin.controller;

import com.base.admin.annotation.RequiresPermission;
import com.base.admin.common.Result;
import com.base.admin.domain.dto.LexiangKbSummarizeDTO;
import com.base.admin.domain.vo.LexiangKbContentVO;
import com.base.admin.domain.vo.LexiangKbNodeVO;
import com.base.admin.domain.vo.LexiangKbSummaryVO;
import com.base.admin.service.LexiangKbService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "乐享知识库内容", description = "读取乐享团队、知识库、线上文档，并用 DeepSeek 总结")
@RestController
@RequestMapping("/system/lexiang/kb")
@RequiredArgsConstructor
public class SysLexiangKbController {

    private final LexiangKbService lexiangKbService;

    @Operation(summary = "获取乐享团队列表")
    @GetMapping("/teams")
    @RequiresPermission("system:lexiang:list")
    public Result<List<LexiangKbNodeVO>> teams() {
        return Result.ok(lexiangKbService.listTeams());
    }

    @Operation(summary = "获取团队下的知识库")
    @GetMapping("/spaces")
    @RequiresPermission("system:lexiang:list")
    public Result<List<LexiangKbNodeVO>> spaces(@RequestParam("teamId") String teamId) {
        return Result.ok(lexiangKbService.listSpaces(teamId));
    }

    @Operation(summary = "获取知识库目录下的知识节点")
    @GetMapping("/entries")
    @RequiresPermission("system:lexiang:list")
    public Result<List<LexiangKbNodeVO>> entries(@RequestParam("spaceId") String spaceId,
                                                 @RequestParam(value = "parentId", required = false) String parentId) {
        return Result.ok(lexiangKbService.listEntries(spaceId, parentId));
    }

    @Operation(summary = "获取线上文档正文")
    @GetMapping("/entries/{entryId}/content")
    @RequiresPermission("system:lexiang:list")
    public Result<LexiangKbContentVO> content(@PathVariable("entryId") String entryId) {
        return Result.ok(lexiangKbService.content(entryId));
    }

    @Operation(summary = "用 DeepSeek 总结选中的线上文档")
    @PostMapping("/summarize")
    @RequiresPermission("system:lexiang:list")
    public Result<LexiangKbSummaryVO> summarize(@Valid @RequestBody LexiangKbSummarizeDTO dto) {
        return Result.ok(lexiangKbService.summarize(dto.getEntryIds()));
    }
}
