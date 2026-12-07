import { memo, useEffect, useState } from 'react';
import { App, Alert, Button, Card, Form, Input, Select, Switch, Tag } from 'antd';
import PermissionButton from '@/components/Buttons/PermissionButton';
import { usePermission } from '@/hooks/usePermission';
import {
  getDebaoAppApi,
  saveDebaoAppApi,
  testDebaoAppApi,
  type DebaoAppVO,
  type DebaoEnv,
  type DebaoTestVO,
} from '@/api/debao';

const DebaoConfigPage = memo(function DebaoConfigPage() {
  const { message } = App.useApp();
  const { has } = usePermission();
  const canEdit = has('system:debao:edit');
  const [form] = Form.useForm();
  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);
  const [testing, setTesting] = useState(false);
  const [saved, setSaved] = useState<DebaoAppVO | null>(null);
  const [result, setResult] = useState<DebaoTestVO | null>(null);

  const applyVo = (data: DebaoAppVO | null | undefined) => {
    setSaved(data ?? null);
    form.setFieldsValue({
      clientId: data?.clientId || '',
      clientSecret: '',
      randomNumber: data?.randomNumber || '',
      gatewayEnv: (data?.gatewayEnv as DebaoEnv) || 'test',
      enabled: data?.enabled === 1,
    });
  };

  const load = async () => {
    setLoading(true);
    try {
      applyVo(await getDebaoAppApi());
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
      clientId: String(values.clientId).trim(),
      clientSecret: values.clientSecret ? String(values.clientSecret).trim() : undefined,
      randomNumber: values.randomNumber ? String(values.randomNumber).trim() : undefined,
      gatewayEnv: values.gatewayEnv as DebaoEnv,
      enabled: values.enabled ? 1 : 0,
    };
  };

  const handleSave = async () => {
    const data = await payload();
    setSaving(true);
    try {
      await saveDebaoAppApi(data);
      message.success('已保存');
      await load();
    } finally {
      setSaving(false);
    }
  };

  const handleTest = async () => {
    const values = await form.validateFields();
    setTesting(true);
    setResult(null);
    try {
      const testResult = await testDebaoAppApi({
        clientId: String(values.clientId).trim(),
        clientSecret: values.clientSecret ? String(values.clientSecret).trim() : undefined,
        env: values.gatewayEnv as DebaoEnv,
      });
      setResult(testResult ?? null);
      if (testResult?.success) {
        message.success(`连通成功：HTTP ${testResult.httpStatus}，耗时 ${testResult.elapsedMs ?? 0}ms`);
      } else {
        message.warning(testResult?.error || '网关返回失败，请看下方原始响应');
      }
    } finally {
      setTesting(false);
    }
  };

  return (
    <div className='flex flex-col gap-4'>
      <Card
        title='企得宝开放平台'
        loading={loading}
        className='max-w-3xl'
      >
        <p className='mb-4 text-sm text-neutral-500'>
          保存企得宝(7debao)开放平台凭证，online-kf 在线客服调试页的「测试连接企业得宝」共用这套配置。
          测试时公共参数按字母序排列，首尾拼接 client_secret 做 MD5（小写 32 位）得到 sign，
          公共参数拼 URL、业务参数放 body，POST + application/json。密钥只写入数据库，页面不回显原文。
        </p>
        {saved?.hasClientSecret ? (
          <div className='mb-4 text-sm text-neutral-600'>
            当前密钥：<span className='font-mono'>{saved.clientSecretMasked}</span>
            （留空表示不修改）
          </div>
        ) : (
          <Alert
            className='mb-4'
            type='info'
            showIcon
            message='还没有保存密钥，请填写 client_secret 并保存'
          />
        )}
        {saved?.enabled === 1 ? (
          <div className='mb-4'>
            <Tag color='success'>已启用</Tag>
          </div>
        ) : (
          <div className='mb-4'>
            <Tag>未启用</Tag>
          </div>
        )}
        <Form
          form={form}
          layout='vertical'
          disabled={!canEdit}
          initialValues={{ gatewayEnv: 'test', enabled: false }}
        >
          <Form.Item
            name='clientId'
            label='client_id'
            rules={[{ required: true, message: '请填写 client_id' }]}
          >
            <Input placeholder='开放平台分配的 clientId，如 fs2009640' />
          </Form.Item>
          <Form.Item
            name='clientSecret'
            label='client_secret'
            rules={saved?.hasClientSecret ? [] : [{ required: true, message: '请填写 client_secret' }]}
            extra='只写入数据库，页面不再回显原文'
          >
            <Input.Password
              placeholder={saved?.hasClientSecret ? '留空表示不修改' : '开放平台后台分配的 client secret'}
              autoComplete='new-password'
            />
          </Form.Item>
          <Form.Item
            name='randomNumber'
            label='random_number'
            extra='开放平台分配的随机数串，随配置一并保存'
          >
            <Input placeholder='开放平台分配的 random_number' />
          </Form.Item>
          <Form.Item
            name='gatewayEnv'
            label='默认网关环境'
            extra='测试环境 apitest.7debao.com；正式环境 api.7debao.com。online-kf 调试页未指定环境时使用这里的默认值'
          >
            <Select
              options={[
                { value: 'test', label: '测试环境 apitest.7debao.com' },
                { value: 'prod', label: '正式环境 api.7debao.com' },
              ]}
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
            perm='system:debao:edit'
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
        {result ? (
          <div className='mt-4 space-y-2'>
            <div>
              <Tag color={result.success ? 'success' : 'error'}>
                {result.success
                  ? `连通成功 · HTTP ${result.httpStatus} · ${result.elapsedMs ?? 0}ms`
                  : '连通失败'}
              </Tag>
              <span className='ml-2 text-xs text-neutral-500'>{result.gateway}</span>
            </div>
            {result.requestUrl ? (
              <pre className='overflow-x-auto rounded bg-neutral-50 p-2 text-xs break-all whitespace-pre-wrap'>
                {result.requestUrl}
              </pre>
            ) : null}
            {result.responseBody ? (
              <pre className='max-h-60 overflow-auto rounded bg-neutral-50 p-2 text-xs whitespace-pre-wrap'>
                {result.responseBody}
              </pre>
            ) : null}
            {result.error ? <p className='text-xs text-red-600'>{result.error}</p> : null}
          </div>
        ) : null}
      </Card>
    </div>
  );
});

export default DebaoConfigPage;
