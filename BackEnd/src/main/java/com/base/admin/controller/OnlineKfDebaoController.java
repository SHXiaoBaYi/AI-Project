package com.base.admin.controller;

import com.base.admin.common.Result;
import com.base.admin.domain.dto.OnlineKfDebaoTestDTO;
import com.base.admin.domain.vo.OnlineKfDebaoTestVO;
import com.base.admin.service.DebaoAppService;
import com.base.admin.service.DebaoPopClient;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "在线客服调试", description = "online-kf 调试页的连通性测试案例")
@RestController
@RequestMapping("/online-kf/debao")
@RequiredArgsConstructor
public class OnlineKfDebaoController {

    private final DebaoPopClient debaoPopClient;
    private final DebaoAppService debaoAppService;

    @Operation(summary = "测试连接企得宝(7debao) POP 网关；凭证留空时回退到已保存配置")
    @PostMapping("/test")
    public Result<OnlineKfDebaoTestVO> test(@Valid @RequestBody OnlineKfDebaoTestDTO dto) {
        debaoAppService.resolveForTest(dto);
        return Result.ok(debaoPopClient.testConnection(dto));
    }
}
