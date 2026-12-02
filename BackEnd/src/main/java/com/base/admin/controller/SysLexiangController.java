package com.base.admin.controller;

import com.base.admin.annotation.Log;
import com.base.admin.annotation.RequiresPermission;
import com.base.admin.common.Result;
import com.base.admin.domain.dto.LexiangAppDTO;
import com.base.admin.domain.dto.LexiangUserBindDTO;
import com.base.admin.domain.vo.LexiangAppVO;
import com.base.admin.domain.vo.LexiangProbeVO;
import com.base.admin.domain.vo.LexiangUserBindVO;
import com.base.admin.service.LexiangAppService;
import com.base.admin.service.LexiangKbService;
import com.base.admin.service.LexiangTokenService;
import com.base.admin.service.LexiangUserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "乐享知识库", description = "系统管理-乐享应用凭证、共用 access_token、成员帐号对应")
@RestController
@RequestMapping("/system/lexiang")
@RequiredArgsConstructor
public class SysLexiangController {

    private final LexiangAppService lexiangAppService;
    private final LexiangTokenService lexiangTokenService;
    private final LexiangUserService lexiangUserService;
    private final LexiangKbService lexiangKbService;

    @Operation(summary = "查询乐享应用配置与共用 token 状态")
    @GetMapping
    @RequiresPermission("system:lexiang:list")
    public Result<LexiangAppVO> get() {
        LexiangAppVO vo = lexiangAppService.get();
        lexiangTokenService.fillStatus(vo);
        return Result.ok(vo);
    }

    @Operation(summary = "保存乐享 AppKey / AppSecret")
    @PutMapping
    @RequiresPermission("system:lexiang:edit")
    @Log(title = "乐享知识库", businessType = 2)
    public Result<Void> save(@Valid @RequestBody LexiangAppDTO dto) {
        lexiangAppService.save(dto);
        return Result.ok();
    }

    @Operation(summary = "用当前填写的凭证向乐享换一张 access_token")
    @PostMapping("/test")
    @RequiresPermission("system:lexiang:edit")
    public Result<LexiangProbeVO> test(@Valid @RequestBody LexiangAppDTO dto) {
        return Result.ok(lexiangTokenService.probe(dto));
    }

    @Operation(summary = "系统用户与乐享员工帐号的对应关系")
    @GetMapping("/users")
    @RequiresPermission("system:lexiang:list")
    public Result<List<LexiangUserBindVO>> users() {
        return Result.ok(lexiangUserService.list());
    }

    @Operation(summary = "绑定或解除系统用户的乐享员工帐号")
    @PutMapping("/users")
    @RequiresPermission("system:lexiang:edit")
    @Log(title = "乐享知识库", businessType = 2)
    public Result<Void> bindUser(@Valid @RequestBody LexiangUserBindDTO dto) {
        String staffId = dto.getStaffId() == null ? "" : dto.getStaffId().trim();
        String staffName = staffId.isEmpty() ? "" : lexiangKbService.lookupStaffName(staffId);
        lexiangUserService.bind(dto.getUserId(), staffId, staffName);
        return Result.ok();
    }
}
