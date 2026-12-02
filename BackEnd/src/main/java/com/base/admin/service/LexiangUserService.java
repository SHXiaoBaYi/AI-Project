package com.base.admin.service;

import com.base.admin.domain.vo.LexiangCallerVO;
import com.base.admin.domain.vo.LexiangUserBindVO;
import com.base.admin.exception.BusinessException;
import com.base.admin.util.SecurityUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * 系统用户对应乐享员工帐号。调用知识接口时带上这个帐号，乐享按该成员自己的权限返回内容。
 */
@Service
@RequiredArgsConstructor
public class LexiangUserService {

    private final JdbcTemplate jdbc;

    public List<LexiangUserBindVO> list() {
        return jdbc.query("""
                SELECT u.user_id, u.username, u.nickname, IFNULL(b.staff_id, '') AS staff_id, IFNULL(b.staff_name, '') AS staff_name
                FROM sys_user u
                LEFT JOIN sys_lexiang_user b ON b.user_id = u.user_id AND b.is_active = 1
                WHERE u.is_active = 1 AND u.status = 0
                ORDER BY u.user_id
                """, (rs, rowNum) -> {
            LexiangUserBindVO vo = new LexiangUserBindVO();
            vo.setUserId(rs.getLong("user_id"));
            vo.setUsername(rs.getString("username"));
            vo.setNickname(rs.getString("nickname"));
            vo.setStaffId(rs.getString("staff_id"));
            vo.setStaffName(rs.getString("staff_name"));
            return vo;
        });
    }

    public LexiangCallerVO currentCaller() {
        Long userId = SecurityUtils.getCurrentUserId();
        if (userId == null) {
            throw new BusinessException("请先登录后再读取乐享知识");
        }
        return jdbc.query("""
                SELECT u.user_id, u.username, u.nickname, b.staff_id, b.staff_name
                FROM sys_user u
                LEFT JOIN sys_lexiang_user b ON b.user_id = u.user_id AND b.is_active = 1
                WHERE u.user_id = ? AND u.is_active = 1
                """, rs -> {
            if (!rs.next()) {
                throw new BusinessException("当前登录用户不存在");
            }
            LexiangCallerVO vo = new LexiangCallerVO();
            vo.setUserId(rs.getLong("user_id"));
            vo.setUsername(rs.getString("username"));
            vo.setNickname(rs.getString("nickname"));
            String staffId = rs.getString("staff_id");
            vo.setStaffId(staffId == null ? "" : staffId);
            String staffName = rs.getString("staff_name");
            vo.setStaffName(staffName == null ? "" : staffName);
            vo.setBound(StringUtils.hasText(staffId));
            return vo;
        }, userId);
    }

    /** 知识接口必须带当前用户的乐享帐号，不能用应用身份把别人的知识读出来。 */
    public String requireCurrentStaffId() {
        LexiangCallerVO caller = currentCaller();
        if (!Boolean.TRUE.equals(caller.getBound())) {
            throw new BusinessException("当前账号还没绑定乐享员工帐号，请到「系统管理 → 乐享知识库」绑定后再读知识");
        }
        return caller.getStaffId().trim();
    }

    @Transactional
    public void bind(Long userId, String staffId, String staffName) {
        Integer userCount = jdbc.queryForObject(
                "SELECT COUNT(1) FROM sys_user WHERE user_id = ? AND is_active = 1 AND status = 0",
                Integer.class, userId);
        if (userCount == null || userCount == 0) {
            throw new BusinessException("系统用户不存在或已停用");
        }
        String user = SecurityUtils.getCurrentUsername();
        if (!StringUtils.hasText(staffId)) {
            jdbc.update("DELETE FROM sys_lexiang_user WHERE user_id = ?", userId);
            return;
        }
        String account = staffId.trim();
        Integer taken = jdbc.queryForObject(
                "SELECT COUNT(1) FROM sys_lexiang_user WHERE staff_id = ? AND user_id <> ? AND is_active = 1",
                Integer.class, account, userId);
        if (taken != null && taken > 0) {
            throw new BusinessException("这个乐享员工帐号已经绑定了其他系统用户");
        }
        jdbc.update("""
                INSERT INTO sys_lexiang_user (user_id, staff_id, staff_name, create_by, is_active)
                VALUES (?, ?, ?, ?, 1)
                ON DUPLICATE KEY UPDATE
                  staff_id = VALUES(staff_id),
                  staff_name = VALUES(staff_name),
                  update_by = VALUES(create_by),
                  is_active = 1
                """, userId, account, staffName == null ? "" : staffName, user);
    }
}
