package com.base.admin.controller;

import com.base.admin.common.Result;
import com.base.admin.domain.dto.LexiangKbSearchDTO;
import com.base.admin.domain.dto.LexiangKbSummarizeDTO;
import com.base.admin.domain.vo.LexiangCallerVO;
import com.base.admin.domain.vo.LexiangKbContentVO;
import com.base.admin.domain.vo.LexiangKbHitVO;
import com.base.admin.domain.vo.LexiangKbSummaryVO;
import com.base.admin.service.LexiangKbService;
import com.base.admin.service.LexiangUserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "乐享知识库内容", description = "按当前登录人的乐享员工帐号读取其可见知识")
@RestController
@RequestMapping("/system/lexiang/kb")
@RequiredArgsConstructor
public class SysLexiangKbController {

    private final LexiangKbService lexiangKbService;
    private final LexiangUserService lexiangUserService;

    @Operation(summary = "当前登录人对应的乐享员工帐号")
    @GetMapping("/me")
    public Result<LexiangCallerVO> me() {
        return Result.ok(lexiangUserService.currentCaller());
    }

    @Operation(summary = "列出当前成员能看到的知识")
    @GetMapping("/mine")
    public Result<List<LexiangKbHitVO>> mine() {
        return Result.ok(lexiangKbService.listReadable());
    }

    @Operation(summary = "搜索当前成员能读到的知识")
    @PostMapping("/search")
    public Result<List<LexiangKbHitVO>> search(@Valid @RequestBody LexiangKbSearchDTO dto) {
        return Result.ok(lexiangKbService.searchReadable(dto.getQuery()));
    }

    @Operation(summary = "按当前成员身份获取线上文档正文")
    @GetMapping("/entries/{entryId}/content")
    public Result<LexiangKbContentVO> content(@PathVariable("entryId") String entryId) {
        return Result.ok(lexiangKbService.content(entryId));
    }

    @Operation(summary = "用 DeepSeek 或通义总结当前成员选中的知识")
    @PostMapping("/summarize")
    public Result<LexiangKbSummaryVO> summarize(@Valid @RequestBody LexiangKbSummarizeDTO dto) {
        return Result.ok(lexiangKbService.summarize(dto.getItems(), dto.getProvider()));
    }
}
