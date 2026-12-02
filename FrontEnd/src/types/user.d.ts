export interface UserInfo {
  userId: number;
  username: string;
  nickname: string;
  avatar: string;
  roles: string[];
  permissions: string[];
  ecomAllowed?: boolean;
  ecomCanManageAcl?: boolean;
  /** 测试环境同步按钮（仅测试+超管） */
  envSyncEnabled?: boolean;
}

export interface UserVO {
  userId: number;
  username: string;
  nickname: string;
  email: string;
  phone: string;
  gender: number;
  status: number;
  remark: string;
  createTime: string;
  roles: { roleId: number; roleName: string }[];
  dingtalkBound?: number;
  dingtalkUserId?: string;
  dingtalkUnionId?: string;
  lexiangBound?: number;
  lexiangStaffId?: string;
  lexiangStaffName?: string;
}

export interface UserDTO {
  userId?: number;
  username: string;
  password?: string;
  nickname?: string;
  email?: string;
  phone?: string;
  gender?: number;
  status?: number;
  remark?: string;
  roleIds?: number[];
}

export interface UserImportError {
  rowIndex: number;
  field: string;
  message: string;
}

export interface UserImportResult {
  totalCount: number;
  successCount: number;
  failureCount: number;
  errors: UserImportError[];
}
