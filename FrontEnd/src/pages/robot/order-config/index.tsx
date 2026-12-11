import { memo, useEffect, useRef, useState } from 'react';
import type { ActionType, ProColumnType } from '@ant-design/pro-components';
import { App, Alert, Card, Form, Input, InputNumber, Modal, Switch, TimePicker } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import BaseProTable from '@/components/BaseProTable';
import ActionButtons from '@/components/Buttons/ActionButtons';
import PermissionButton from '@/components/Buttons/PermissionButton';
import { usePermission } from '@/hooks/usePermission';
import {
  createRobotOrderImportRuleApi,
  deleteRobotOrderImportRuleApi,
  getRobotOrderImportConfigApi,
  listRobotOrderImportRulesApi,
  saveRobotOrderImportHintApi,
  updateRobotOrderImportRuleApi,
  type RobotOrderImportRule,
} from '@/api/robot';

const DEFAULT_HINT =
  '提示：按「导单配置」规则，匹配群在设定时刻会主动拉取群消息并汇总「上次成功 → 现在」（从未成功则从机器人进群时间起），按模板发出发货单 / ERP 精品（有冷鲜再加冷鲜顺丰表）；请以该时刻后最新附件为准。群内粘贴订单请 @机器人；立刻出表请 @「生成发货单」，核对发货单后 @「已核对发货单」，按 ERP 精品表和冷鲜顺丰表写入企得宝。';

type RuleFormValues = {
  ruleName?: string;
  groupTitleKeyword: string;
  collectTime: Dayjs;
  enabled: boolean;
  unifyChangeEnabled: boolean;
  sortOrder?: number;
};

const RobotOrderConfigPage = memo(function RobotOrderConfigPage() {
  const { message } = App.useApp();
  const { has } = usePermission();
  const canEdit = has('robot:order-config:edit');
  const actionRef = useRef<ActionType>(null);
  const [hintForm] = Form.useForm();
  const [ruleForm] = Form.useForm<RuleFormValues>();
  const [hintSaving, setHintSaving] = useState(false);
  const [ruleOpen, setRuleOpen] = useState(false);
  const [ruleSaving, setRuleSaving] = useState(false);
  const [editing, setEditing] = useState<RobotOrderImportRule | null>(null);
  const [ruleCount, setRuleCount] = useState(0);

  const load = async () => {
    const data = await getRobotOrderImportConfigApi();
    hintForm.setFieldsValue({ resultHint: data?.resultHint || DEFAULT_HINT });
    setRuleCount(data?.rules?.length || 0);
    actionRef.current?.reload();
  };

  useEffect(() => {
    void load();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const openCreate = () => {
    setEditing(null);
    ruleForm.setFieldsValue({
      ruleName: '',
      groupTitleKeyword: '下单',
      collectTime: dayjs('16:00', 'HH:mm'),
      enabled: true,
      unifyChangeEnabled: true,
      sortOrder: (ruleCount + 1) * 10,
    });
    setRuleOpen(true);
  };

  const openEdit = (row: RobotOrderImportRule) => {
    setEditing(row);
    ruleForm.setFieldsValue({
      ruleName: row.ruleName || '',
      groupTitleKeyword: row.groupTitleKeyword || '下单',
      collectTime: dayjs(row.collectTime || '16:00', 'HH:mm'),
      enabled: row.enabled !== 0,
      unifyChangeEnabled: row.unifyChangeEnabled !== 0,
      sortOrder: row.sortOrder ?? 0,
    });
    setRuleOpen(true);
  };

  const saveRule = async () => {
    const values = await ruleForm.validateFields();
    const payload = {
      ruleName: values.ruleName?.trim() || undefined,
      groupTitleKeyword: values.groupTitleKeyword.trim(),
      collectTime: values.collectTime.format('HH:mm'),
      enabled: values.enabled ? 1 : 0,
      unifyChangeEnabled: values.unifyChangeEnabled ? 1 : 0,
      sortOrder: values.sortOrder,
    };
    setRuleSaving(true);
    try {
      if (editing) {
        await updateRobotOrderImportRuleApi(editing.id, payload);
        message.success('规则已更新');
      } else {
        await createRobotOrderImportRuleApi(payload);
        message.success('规则已新增');
      }
      setRuleOpen(false);
      await load();
    } finally {
      setRuleSaving(false);
    }
  };

  const columns: ProColumnType<RobotOrderImportRule>[] = [
    {
      title: '操作',
      valueType: 'option',
      width: 140,
      render: (_, row) => (
        <ActionButtons
          items={[
            {
              key: 'edit',
              label: '编辑',
              perm: 'robot:order-config:edit',
              onClick: () => openEdit(row),
            },
            {
              key: 'delete',
              label: '删除',
              perm: 'robot:order-config:edit',
              confirmTitle: `删除规则「${row.groupTitleKeyword}@${row.collectTime}」？`,
              onClick: async () => {
                await deleteRobotOrderImportRuleApi(row.id);
                message.success('已删除');
                await load();
              },
            },
          ]}
        />
      ),
    },
    { title: '名称', dataIndex: 'ruleName', width: 160, ellipsis: true, search: false },
    { title: '群名关键字', dataIndex: 'groupTitleKeyword', width: 120, search: false },
    { title: '每日时刻', dataIndex: 'collectTime', width: 100, search: false },
    {
      title: '启用',
      dataIndex: 'enabled',
      width: 70,
      search: false,
      render: (_, r) => (r.enabled === 1 ? '是' : '否'),
    },
    {
      title: '统一出表',
      dataIndex: 'unifyChangeEnabled',
      width: 90,
      search: false,
      render: (_, r) => (r.unifyChangeEnabled === 1 ? '是' : '否'),
    },
    { title: '排序', dataIndex: 'sortOrder', width: 70, search: false },
    { title: '最近执行', dataIndex: 'lastRunAt', width: 170, search: false },
    { title: '执行说明', dataIndex: 'lastRunMsg', ellipsis: true, search: false },
  ];

  return (
    <div className='flex flex-col gap-4'>
      <Card
        title='导单结果提示'
        className='max-w-4xl'
      >
        <p className='mb-3 text-sm text-neutral-500'>
          即时 @导单 成功后的摘要末尾会附上这段提示。汇总规则（群关键字 + 每日时刻）可配置多条，互不影响。
        </p>
        <Form
          form={hintForm}
          layout='vertical'
          disabled={!canEdit}
        >
          <Form.Item
            name='resultHint'
            label='提示文案'
            rules={[{ required: true, message: '请填写提示文案' }]}
          >
            <Input.TextArea
              rows={3}
              maxLength={1000}
              showCount
            />
          </Form.Item>
        </Form>
        <PermissionButton
          perm='robot:order-config:edit'
          type='primary'
          loading={hintSaving}
          onClick={async () => {
            const v = await hintForm.validateFields();
            setHintSaving(true);
            try {
              await saveRobotOrderImportHintApi(String(v.resultHint).trim() || DEFAULT_HINT);
              message.success('提示文案已保存');
              await load();
            } finally {
              setHintSaving(false);
            }
          }}
        >
          保存提示
        </PermissionButton>
      </Card>

      <Card
        className='max-w-6xl'
        styles={{ body: { paddingTop: 12 } }}
      >
        <Alert
          className='mb-3'
          type='info'
          showIcon
          message='汇总规则可配置多条'
          description='每条规则独立设置「群名包含关键字」与「每日汇总时刻」。到点后匹配已建档群，采集上次生成成功到本次采集时刻之间全部 @机器人 的订单，去重并套用修改后出表；例如可同时配置「下单@16:00」与「精品下单@20:00」。'
        />
        <BaseProTable<RobotOrderImportRule>
          actionRef={actionRef}
          rowKey='id'
          columns={columns}
          headerTitle='导单汇总规则'
          search={false}
          toolBarRender={() => [
            <PermissionButton
              key='add'
              perm='robot:order-config:edit'
              type='primary'
              onClick={openCreate}
            >
              新增规则
            </PermissionButton>,
          ]}
          request={async () => {
            const list = (await listRobotOrderImportRulesApi()) || [];
            setRuleCount(list.length);
            return { data: list, success: true, total: list.length };
          }}
          pagination={false}
        />
      </Card>

      <Modal
        title={editing ? '编辑汇总规则' : '新增汇总规则'}
        open={ruleOpen}
        confirmLoading={ruleSaving}
        onCancel={() => setRuleOpen(false)}
        onOk={() => void saveRule()}
        destroyOnHidden
      >
        <Form
          form={ruleForm}
          layout='vertical'
          className='mt-2'
        >
          <Form.Item
            name='ruleName'
            label='规则名称'
          >
            <Input
              maxLength={100}
              placeholder='如：默认下单群汇总'
            />
          </Form.Item>
          <Form.Item
            name='groupTitleKeyword'
            label='群名包含关键字'
            rules={[{ required: true, message: '请填写关键字' }]}
            extra='匹配机器人已建档且群标题包含该字样的群'
          >
            <Input
              maxLength={64}
              placeholder='下单'
            />
          </Form.Item>
          <Form.Item
            name='collectTime'
            label='每日汇总时刻'
            rules={[{ required: true, message: '请选择时刻' }]}
          >
            <TimePicker
              format='HH:mm'
              minuteStep={1}
              needConfirm={false}
              className='w-full'
            />
          </Form.Item>
          <Form.Item
            name='enabled'
            label='启用'
            valuePropName='checked'
          >
            <Switch
              checkedChildren='开'
              unCheckedChildren='关'
            />
          </Form.Item>
          <Form.Item
            name='unifyChangeEnabled'
            label='发现变更后统一出表并发群'
            valuePropName='checked'
          >
            <Switch
              checkedChildren='开'
              unCheckedChildren='关'
            />
          </Form.Item>
          <Form.Item
            name='sortOrder'
            label='排序'
          >
            <InputNumber
              className='w-full'
              min={0}
              max={9999}
            />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
});

export default RobotOrderConfigPage;
