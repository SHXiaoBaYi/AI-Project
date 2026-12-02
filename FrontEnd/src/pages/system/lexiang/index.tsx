import { memo, useEffect, useState } from 'react';
import { App, Button, Card, Form, Input, Switch, Table, Tag } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import PermissionButton from '@/components/Buttons/PermissionButton';
import { usePermission } from '@/hooks/usePermission';
import {
  bindLexiangUserApi,
  getLexiangAppApi,
  listLexiangUsersApi,
  saveLexiangAppApi,
  testLexiangAppApi,
  type LexiangAppVO,
  type LexiangTokenState,
  type LexiangUserBind,
} from '@/api/lexiang';

const TOKEN_STATE: Record<string, { color: string; label: string }> = {
  NONE: { color: 'default', label: '尚未换票' },
  VALID: { color: 'success', label: '有效' },
  EXPIRING: { color: 'warning', label: '即将到期，下次调用自动换票' },
  EXPIRED: { color: 'error', label: '已过期，下次调用自动换票' },
};

function tokenStateOf(state: LexiangTokenState | undefined) {
  return TOKEN_STATE[state || 'NONE'] || TOKEN_STATE.NONE;
}

const LexiangConfigPage = memo(function LexiangConfigPage() {
  const { message } = App.useApp();
  const { has } = usePermission();
  const canEdit = has('system:lexiang:edit');
  const [form] = Form.useForm();
  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);
  const [testing, setTesting] = useState(false);
  const [saved, setSaved] = useState<LexiangAppVO | null>(null);
  const [users, setUsers] = useState<LexiangUserBind[]>([]);
  const [drafts, setDrafts] = useState<Record<number, string>>({});
  const [keyword, setKeyword] = useState('');
  const [bindingId, setBindingId] = useState<number | null>(null);

  const applyVo = (data: LexiangAppVO | null | undefined) => {
    setSaved(data ?? null);
    form.setFieldsValue({
      appKey: data?.appKey || '',
      appSecret: '',
      enabled: data?.enabled === 1,
    });
  };

  const loadUsers = async () => {
    const list = (await listLexiangUsersApi()) ?? [];
    setUsers(list);
    setDrafts(Object.fromEntries(list.map((item) => [item.userId, item.staffId || ''])));
  };

  const load = async () => {
    setLoading(true);
    try {
      const [app] = await Promise.all([getLexiangAppApi(), loadUsers()]);
      applyVo(app);
    } finally {
      setLoading(false);
    }
  };

  const handleBind = async (row: LexiangUserBind) => {
    const staffId = (drafts[row.userId] || '').trim();
    setBindingId(row.userId);
    try {
      await bindLexiangUserApi({ userId: row.userId, staffId });
      message.success(staffId ? '已绑定，并按乐享通讯录核对了这个员工帐号' : '已解除绑定');
      await loadUsers();
    } finally {
      setBindingId(null);
    }
  };

  useEffect(() => {
    void load();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const payload = async () => {
    const values = await form.validateFields();
    return {
      appKey: String(values.appKey).trim(),
      appSecret: values.appSecret ? String(values.appSecret).trim() : undefined,
      enabled: values.enabled ? 1 : 0,
    };
  };

  const handleSave = async () => {
    const data = await payload();
    setSaving(true);
    try {
      await saveLexiangAppApi(data);
      message.success('已保存');
      await load();
    } finally {
      setSaving(false);
    }
  };

  const handleTest = async () => {
    const data = await payload();
    setTesting(true);
    try {
      const result = await testLexiangAppApi(data);
      const seconds = result?.expiresIn ?? 7200;
      message.success(
        result?.cached
          ? `已连通乐享，全站 access_token 已更新，有效 ${seconds} 秒`
          : `已连通乐享，凭证有效 ${seconds} 秒。保存后才会作为全站 access_token`,
      );
      await load();
    } finally {
      setTesting(false);
    }
  };

  const state = tokenStateOf(saved?.tokenState);
  const windowMinutes = Math.round((saved?.rateWindowSeconds || 600) / 60);
  const keywordText = keyword.trim().toLowerCase();
  const shownUsers = keywordText
    ? users.filter((item) =>
        [item.nickname, item.username, item.staffId, item.staffName].some((value) =>
          (value || '').toLowerCase().includes(keywordText),
        ),
      )
    : users;
  const columns: ColumnsType<LexiangUserBind> = [
    ...(canEdit
      ? [
          {
            title: '操作',
            key: 'action',
            width: 88,
            fixed: 'left' as const,
            render: (_: unknown, row: LexiangUserBind) => (
              <Button
                type='link'
                size='small'
                loading={bindingId === row.userId}
                onClick={() => void handleBind(row)}
              >
                保存
              </Button>
            ),
          },
        ]
      : []),
    {
      title: '系统用户',
      dataIndex: 'nickname',
      width: 140,
      render: (value: string, row) => value || row.username || row.userId,
    },
    { title: '登录名', dataIndex: 'username', width: 140 },
    {
      title: '乐享员工帐号',
      dataIndex: 'staffId',
      width: 240,
      render: (_: string, row) => (
        <Input
          value={drafts[row.userId] ?? ''}
          disabled={!canEdit}
          placeholder='乐享成员帐号，留空后保存即解绑'
          onChange={(event) => setDrafts((prev) => ({ ...prev, [row.userId]: event.target.value }))}
        />
      ),
    },
    {
      title: '乐享姓名',
      dataIndex: 'staffName',
      width: 140,
      render: (value: string) => value || '未绑定',
    },
  ];

  return (
    <div className='flex flex-col gap-4'>
      <Card
        title='乐享知识库'
        loading={loading}
        className='max-w-3xl'
      >
        <p className='mb-4 text-sm text-neutral-500'>
          全公司共用这一套 AppKey / AppSecret，只用来换
          access_token。谁能看哪些知识不在这里配，调用时带上下方对应的乐享员工帐号，由乐享按该成员自己的权限返回。access_token
          全站共用一张，有效期约 2 小时，到期前自动换票。换票接口限制 {saved?.rateLimit ?? 20} 次 / {windowMinutes}{' '}
          分钟。
        </p>
        <div className='mb-4 rounded border border-neutral-200 bg-neutral-50 px-4 py-3 text-sm'>
          <div className='mb-2 flex flex-wrap items-center gap-2'>
            <span className='font-medium'>共用 access_token</span>
            <Tag color={state.color}>{state.label}</Tag>
            {saved?.tokenType ? <span className='text-neutral-500'>{saved.tokenType}</span> : null}
          </div>
          <div className='text-neutral-600'>
            到期时间：{saved?.expireAt || '无'}
            {saved?.obtainedAt ? `，获取于 ${saved.obtainedAt}` : ''}
          </div>
          <div className='mt-1 text-neutral-600'>
            本窗口已换票 {saved?.windowFetchCount ?? 0} / {saved?.rateLimit ?? 20}
          </div>
        </div>
        {saved?.hasAppSecret ? (
          <div className='mb-4 text-sm text-neutral-600'>
            当前密钥：<span className='font-mono'>{saved.appSecretMasked}</span>
            （留空表示不修改）
          </div>
        ) : null}
        <Form
          form={form}
          layout='vertical'
          disabled={!canEdit}
          initialValues={{ enabled: false }}
        >
          <Form.Item
            name='appKey'
            label='AppKey'
            rules={[{ required: true, message: '请填写 AppKey' }]}
          >
            <Input placeholder='乐享管理后台的 AppKey' />
          </Form.Item>
          <Form.Item
            name='appSecret'
            label='AppSecret'
            rules={saved?.hasAppSecret ? [] : [{ required: true, message: '请填写 AppSecret' }]}
            extra='只写入数据库，页面不再回显原文'
          >
            <Input.Password
              placeholder={saved?.hasAppSecret ? '留空表示不修改' : '乐享管理后台的 AppSecret'}
              autoComplete='new-password'
            />
          </Form.Item>
          <Form.Item
            name='enabled'
            label='启用'
            valuePropName='checked'
          >
            <Switch />
          </Form.Item>
        </Form>
        <div className='flex gap-2'>
          <PermissionButton
            perm='system:lexiang:edit'
            type='primary'
            loading={saving}
            onClick={() => void handleSave()}
          >
            保存
          </PermissionButton>
          <Button
            loading={testing}
            disabled={!canEdit}
            onClick={() => void handleTest()}
          >
            测试连通
          </Button>
        </div>
      </Card>
      <Card
        title='成员对应'
        className='max-w-5xl'
      >
        <p className='mb-4 text-sm text-neutral-500'>
          填乐享员工帐号（接口里的 staff_id，也就是请求头
          x-staff-id）。保存时会向乐享通讯录核对这个帐号。系统里读取、搜索知识都使用当前登录人绑定的帐号，因此他在乐享里能看的知识库，和在本系统里能看的保持一致。留空后保存即解除绑定；未绑定的用户不能读取知识。
        </p>
        <Input
          allowClear
          value={keyword}
          onChange={(event) => setKeyword(event.target.value)}
          placeholder='按姓名、登录名或乐享帐号筛选'
          className='mb-3 max-w-sm'
        />
        <Table<LexiangUserBind>
          rowKey='userId'
          size='small'
          columns={columns}
          dataSource={shownUsers}
          pagination={{ pageSize: 10, showSizeChanger: false }}
          scroll={{ x: 760 }}
        />
      </Card>
    </div>
  );
});

export default LexiangConfigPage;
