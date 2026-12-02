import { memo, useEffect, useState } from 'react';
import { App, Button, Card, Form, Input, Switch, Tag } from 'antd';
import PermissionButton from '@/components/Buttons/PermissionButton';
import { usePermission } from '@/hooks/usePermission';
import {
  getLexiangAppApi,
  saveLexiangAppApi,
  testLexiangAppApi,
  type LexiangAppVO,
  type LexiangTokenState,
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

  const applyVo = (data: LexiangAppVO | null | undefined) => {
    setSaved(data ?? null);
    form.setFieldsValue({
      appKey: data?.appKey || '',
      appSecret: '',
      enabled: data?.enabled === 1,
    });
  };

  const load = async () => {
    setLoading(true);
    try {
      applyVo(await getLexiangAppApi());
    } finally {
      setLoading(false);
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

  return (
    <div className='flex flex-col gap-4'>
      <Card
        title='乐享知识库'
        loading={loading}
        className='max-w-3xl'
      >
        <p className='mb-4 text-sm text-neutral-500'>
          全公司共用这一套 AppKey / AppSecret，只用来换 access_token。谁对应哪个乐享员工帐号，在「系统管理 →
          用户管理」里绑定。读取知识时带上当前登录人的员工帐号，乐享按这个人自己的权限返回。access_token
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
    </div>
  );
});

export default LexiangConfigPage;
