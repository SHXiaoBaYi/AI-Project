package com.base.admin.controller;

import com.base.admin.annotation.Log;
import com.base.admin.annotation.RequiresPermission;
import com.base.admin.common.Result;
import com.base.admin.domain.dto.DebaoAppDTO;
import com.base.admin.domain.dto.OnlineKfDebaoTestDTO;
import com.base.admin.domain.vo.DebaoAppVO;
import com.base.admin.domain.vo.OnlineKfDebaoTestVO;
import com.base.admin.service.DebaoAppService;
import com.base.admin.service.DebaoPopClient;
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

@Tag(name = "企得宝开放平台", description = "系统管理-企得宝(7debao)应用凭证配置")
@RestController
@RequestMapping("/system/debao")
@RequiredArgsConstructor
public class SysDebaoController {

    private final DebaoAppService debaoAppService;
    private final DebaoPopClient debaoPopClient;

    @Operation(summary = "查询企得宝应用配置")
    @GetMapping
    @RequiresPermission("system:debao:list")
    public Result<DebaoAppVO> get() {
        return Result.ok(debaoAppService.get());
    }

    @Operation(summary = "保存企得宝 client_id / client_secret / random_number")
    @PutMapping
    @RequiresPermission("system:debao:edit")
    @Log(title = "企得宝配置", businessType = 2)
    public Result<Void> save(@Valid @RequestBody DebaoAppDTO dto) {
        debaoAppService.save(dto);
        return Result.ok();
    }

    @Operation(summary = "用当前填写的凭证测试连接企得宝 POP 网关；密钥留空则用已保存的")
    @PostMapping("/test")
    @RequiresPermission("system:debao:edit")
    public Result<OnlineKfDebaoTestVO> test(@RequestBody OnlineKfDebaoTestDTO dto) {
        if (dto == null) {
            dto = new OnlineKfDebaoTestDTO();
        }
        debaoAppService.resolveForTest(dto);
        return Result.ok(debaoPopClient.testConnection(dto));
    }
}
