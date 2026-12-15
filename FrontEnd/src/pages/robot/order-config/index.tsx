import { memo, useEffect, useRef, useState } from 'react';
import type { ActionType, ProColumnType } from '@ant-design/pro-components';
import { App, Alert, Card, Form, Input, InputNumber, Modal, Switch, TimePicker } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import BaseProTable from '@/components/BaseProTable';
import ActionButtons from '@/components/Buttons/ActionButtons';
import PermissionButton from '@/components/Buttons/PermissionButton';
import {
  createRobotOrderImportRuleApi,
  createRobotOrderTradePeriodApi,
  deleteRobotOrderImportRuleApi,
  deleteRobotOrderTradePeriodApi,
  getRobotOrderImportConfigApi,
  listRobotOrderImportRulesApi,
  lookupRobotDebaoOrderApi,
  purgeRobotOrderTesterDataApi,
  updateRobotOrderImportRuleApi,
  updateRobotOrderTradePeriodApi,
  type RobotOrderDebaoLookup,
  type RobotOrderImportRule,
  type RobotOrderTradePeriod,
} from '@/api/robot';

/** 与后端 OrderImportConfigDefaults.RESULT_HINT 对齐；打开页时若库为空会用此初始化展示。 */
const DEFAULT_HINT =
  '提示：下单群须 @ 小灵通收录订单（平时不回复）。本规则的交易单号时间段到点后，按上一段自动回群推送下载ERP、报单、审单。群内不生成发货单，也不自动写入企得宝。';

/** 规则遗留字段占位，实际触发以 A/B 时段为准。 */
const LEGACY_COLLECT_TIME = '20:00';

type RuleFormValues = {
  ruleName?: string;
  groupTitleKeyword: string;
  enabled: boolean;
  /** 是否到点回群推送下载ERP、报单、审单 */
  periodPushEnabled: boolean;
  sortOrder?: number;
  resultHint?: string;
};

type PeriodFormValues = {
  periodCode: string;
  startTime: Dayjs;
  endTime: Dayjs;
  enabled: boolean;
  sortOrder?: number;
};

const RobotOrderConfigPage = memo(function RobotOrderConfigPage() {
  const { message, modal } = App.useApp();
  const actionRef = useRef<ActionType>(null);
  const [ruleForm] = Form.useForm<RuleFormValues>();
  const [periodForm] = Form.useForm<PeriodFormValues>();
  const periodActionRef = useRef<ActionType>(null);
  const [ruleOpen, setRuleOpen] = useState(false);
  const [ruleSaving, setRuleSaving] = useState(false);
  const [editing, setEditing] = useState<RobotOrderImportRule | null>(null);
  const [ruleCount, setRuleCount] = useState(0);
  const [periodOpen, setPeriodOpen] = useState(false);
  const [periodSaving, setPeriodSaving] = useState(false);
  const [editingPeriod, setEditingPeriod] = useState<RobotOrderTradePeriod | null>(null);
  const [periodRule, setPeriodRule] = useState<RobotOrderImportRule | null>(null);
  const [periods, setPeriods] = useState<RobotOrderTradePeriod[]>([]);
  const [purging, setPurging] = useState(false);
  const [probing, setProbing] = useState(false);
  const [lookupOrderNo, setLookupOrderNo] = useState('');
  const [lookup, setLookup] = useState<RobotOrderDebaoLookup | null>(null);

  const queryDebaoOrder = async () => {
    const orderNo = lookupOrderNo.trim();
    if (!orderNo || probing) {
      return;
    }
    setProbing(true);
    try {
      const result = await lookupRobotDebaoOrderApi(orderNo);
      setLookup(result || null);
    } finally {
      setProbing(false);
    }
  };

  const load = async () => {
    const data = await getRobotOrderImportConfigApi();
    setRuleCount(data?.rules?.length || 0);
    setPeriods(data?.periods || []);
    actionRef.current?.reload();
    periodActionRef.current?.reload();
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
      enabled: true,
      periodPushEnabled: true,
      sortOrder: (ruleCount + 1) * 10,
      resultHint: DEFAULT_HINT,
    });
    setRuleOpen(true);
  };

  const openEdit = (row: RobotOrderImportRule) => {
    setEditing(row);
    ruleForm.setFieldsValue({
      ruleName: row.ruleName || '',
      groupTitleKeyword: row.groupTitleKeyword || '下单',
      enabled: row.enabled !== 0,
      periodPushEnabled: row.unifyChangeEnabled !== 0,
      sortOrder: row.sortOrder ?? 0,
      resultHint: row.resultHint || DEFAULT_HINT,
    });
    setRuleOpen(true);
  };

  const saveRule = async () => {
    const values = await ruleForm.validateFields();
    const payload = {
      ruleName: values.ruleName?.trim() || undefined,
      groupTitleKeyword: values.groupTitleKeyword.trim(),
      collectTime: editing?.collectTime || LEGACY_COLLECT_TIME,
      enabled: values.enabled ? 1 : 0,
      unifyChangeEnabled: values.periodPushEnabled ? 1 : 0,
      sortOrder: values.sortOrder,
      resultHint: values.resultHint?.trim() || DEFAULT_HINT,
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
      width: 200,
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
              key: 'periods',
              label: '时间段',
              perm: 'robot:order-config:edit',
              onClick: () => {
                setPeriodRule(row);
                periodActionRef.current?.reload();
              },
            },
            {
              key: 'delete',
              label: '删除',
              perm: 'robot:order-config:edit',
              confirmTitle: `删除规则「${row.groupTitleKeyword}」？`,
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
    {
      title: '启用',
      dataIndex: 'enabled',
      width: 70,
      search: false,
      render: (_, r) => (r.enabled === 1 ? '是' : '否'),
    },
    {
      title: '到点推送',
      dataIndex: 'unifyChangeEnabled',
      width: 90,
      search: false,
      render: (_, r) => (r.unifyChangeEnabled === 1 ? '是' : '否'),
    },
    { title: '导单结果提示', dataIndex: 'resultHint', ellipsis: true, search: false },
    { title: '排序', dataIndex: 'sortOrder', width: 70, search: false },
    { title: '最近执行', dataIndex: 'lastRunAt', width: 170, search: false },
    { title: '执行说明', dataIndex: 'lastRunMsg', ellipsis: true, search: false },
  ];

  return (
    <div className='flex flex-col gap-4'>
      <Alert
        type='info'
        showIcon
        className='max-w-6xl'
        message='导单 A/B 模型（已生效）'
        description={
          <ul className='mb-0 list-disc pl-4 text-sm'>
            <li>
              每条下单群规则有自己的导单结果提示和交易单号时间段。到了该规则的时段结束点，按上一段回群推送下载ERP、报单、审单。
            </li>
            <li>下单群须 @ 小灵通才收录；平时不回复。群内不生成发货单，也不自动写入企得宝。</li>
            <li>群里 @小灵通 发送「下载ERP」「报单」「审单」仍可随时自取。一天报单按整天汇总。</li>
          </ul>
        }
      />

      <Card
        title='清除测试数据'
        className='max-w-4xl'
      >
        <p className='mb-3 text-sm text-neutral-500'>
          王方扬与发货单机器人、小灵通、ERP
          订单助手的对话是联调脏数据。这里一键清除这些对话，以及由此产生的订单收录、结构化订单和物流查询记录。已建档下单群里其他人的订单会保留。正式使用后，这个按钮仍然只清理王方扬的测试数据。
        </p>
        <PermissionButton
          perm='robot:order-config:purge'
          danger
          loading={purging}
          onClick={() => {
            modal.confirm({
              title: '清除王方扬的测试数据？',
              content: '将删除他与三个导单机器人的对话和对应订单记录。其他人的下单数据不会删除。',
              okText: '清除',
              cancelText: '取消',
              okButtonProps: { danger: true },
              onOk: async () => {
                setPurging(true);
                try {
                  const result = await purgeRobotOrderTesterDataApi();
                  message.success(result?.message || '测试数据已清除');
                } finally {
                  setPurging(false);
                }
              },
            });
          }}
        >
          一键清除王方扬的测试数据
        </PermissionButton>
      </Card>

      <Card
        title='按订单号查企得宝订单'
        className='max-w-4xl'
      >
        <p className='mb-3 text-sm text-neutral-500'>
          与 ERP
          订单助手相同：先确认订单是否存在。存在则只按订单号查，不带店铺、状态等条件。网关要求必须带起止时间，所以按 30
          天一段往前找，最多查近一个季度。超过一个季度会提示联系客服。
        </p>
        <div className='flex flex-wrap items-center gap-2'>
          <Input
            className='w-72'
            value={lookupOrderNo}
            placeholder='订单号，例如 SO281A0902929669'
            allowClear
            onChange={(e) => setLookupOrderNo(e.target.value)}
            onPressEnter={() => {
              void queryDebaoOrder();
            }}
          />
          <PermissionButton
            perm='robot:order-config:probe'
            loading={probing}
            disabled={!lookupOrderNo.trim()}
            onClick={() => {
              void queryDebaoOrder();
            }}
          >
            查询订单
          </PermissionButton>
        </div>
        {lookup ? (
          <div className='mt-4 flex flex-col gap-2 text-sm'>
            <div>
              {lookup.found ? '已查到' : '未查到'}
              {lookup.elapsedMs != null ? `，耗时 ${lookup.elapsedMs} 毫秒` : ''}
            </div>
            {lookup.filterSummary ? <div>{lookup.filterSummary}</div> : null}
            <pre className='max-h-96 overflow-auto rounded bg-neutral-50 p-3 text-xs break-all whitespace-pre-wrap'>
              {lookup.reply || '（无返回）'}
            </pre>
          </div>
        ) : null}
      </Card>

      <Card
        className='max-w-6xl'
        styles={{ body: { paddingTop: 12 } }}
      >
        <Alert
          className='mb-3'
          type='info'
          showIcon
          message='下单群匹配规则'
          description='按「群名包含关键字」匹配已建档群。导单结果提示和时间段都写在这条规则上。开启「到点推送」后，该规则的时段结束时回群推送下载ERP、报单、审单。关闭则命中的群不参与到点推送。'
        />
        <BaseProTable<RobotOrderImportRule>
          actionRef={actionRef}
          rowKey='id'
          columns={columns}
          headerTitle='下单群规则'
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
        title={`交易单号时间段 · ${periodRule?.ruleName || periodRule?.groupTitleKeyword || ''}`}
        open={periodRule != null}
        footer={null}
        width={760}
        onCancel={() => setPeriodRule(null)}
        destroyOnHidden
      >
        <Alert
          className='mb-3'
          type='info'
          showIcon
          message='只作用于这条下单群规则'
          description='单号形如 kfb2026-12-11B-001。默认 B=14:00–20:00、A=20:00–次日14:00（跨天结束写 14:00）。到点按这里的结束时刻回群推送。'
        />
        <BaseProTable<RobotOrderTradePeriod>
          actionRef={periodActionRef}
          rowKey='id'
          columns={[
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
                      onClick: () => {
                        setEditingPeriod(row);
                        periodForm.setFieldsValue({
                          periodCode: row.periodCode || 'A',
                          startTime: dayjs(row.startTime || '14:00', 'HH:mm'),
                          endTime: dayjs(row.endTime || '20:00', 'HH:mm'),
                          enabled: row.enabled !== 0,
                          sortOrder: row.sortOrder ?? 0,
                        });
                        setPeriodOpen(true);
                      },
                    },
                    {
                      key: 'delete',
                      label: '删除',
                      perm: 'robot:order-config:edit',
                      confirmTitle: `删除时间段「${row.periodCode}」？`,
                      onClick: async () => {
                        await deleteRobotOrderTradePeriodApi(row.id);
                        message.success('时间段已删除');
                        periodActionRef.current?.reload();
                        await load();
                      },
                    },
                  ]}
                />
              ),
            },
            { title: '代号', dataIndex: 'periodCode', width: 80, search: false },
            { title: '开始', dataIndex: 'startTime', width: 100, search: false },
            { title: '结束', dataIndex: 'endTime', width: 100, search: false },
            {
              title: '启用',
              dataIndex: 'enabled',
              width: 70,
              search: false,
              render: (_, r) => (r.enabled === 1 ? '是' : '否'),
            },
            { title: '排序', dataIndex: 'sortOrder', width: 70, search: false },
          ]}
          headerTitle='交易单号时间段'
          search={false}
          toolBarRender={() => [
            <PermissionButton
              key='add-period'
              perm='robot:order-config:edit'
              type='primary'
              onClick={() => {
                setEditingPeriod(null);
                periodForm.setFieldsValue({
                  periodCode: periods.some((p) => p.periodCode === 'B') ? 'A' : 'B',
                  startTime: dayjs(periods.some((p) => p.periodCode === 'B') ? '20:00' : '14:00', 'HH:mm'),
                  endTime: dayjs(periods.some((p) => p.periodCode === 'B') ? '14:00' : '20:00', 'HH:mm'),
                  enabled: true,
                  sortOrder: (periods.length + 1) * 10,
                });
                setPeriodOpen(true);
              }}
            >
              新增时间段
            </PermissionButton>,
          ]}
          request={async () => {
            const rules = (await listRobotOrderImportRulesApi()) || [];
            const current = rules.find((rule) => rule.id === periodRule?.id);
            const list = current?.periods || [];
            setPeriods(list);
            return { data: list, success: true, total: list.length };
          }}
          pagination={false}
        />
      </Modal>

      <Modal
        title={editing ? '编辑下单群规则' : '新增下单群规则'}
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
            name='periodPushEnabled'
            label='到点推送'
            valuePropName='checked'
            extra='开启后，本规则的时间段结束时按上一段回群推送下载ERP、报单、审单'
          >
            <Switch
              checkedChildren='开'
              unCheckedChildren='关'
            />
          </Form.Item>
          <Form.Item
            name='resultHint'
            label='导单结果提示'
            rules={[{ required: true, message: '请填写提示文案' }]}
            extra='到点推送文件后，这段话发回命中的下单群'
          >
            <Input.TextArea
              rows={4}
              maxLength={1000}
              showCount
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

      <Modal
        title={editingPeriod ? '编辑时间段' : '新增时间段'}
        open={periodOpen}
        confirmLoading={periodSaving}
        onCancel={() => setPeriodOpen(false)}
        onOk={async () => {
          const values = await periodForm.validateFields();
          const payload = {
            periodCode: values.periodCode.trim(),
            startTime: values.startTime.format('HH:mm'),
            endTime: values.endTime.format('HH:mm'),
            enabled: values.enabled ? 1 : 0,
            sortOrder: values.sortOrder,
            ruleId: periodRule?.id || editingPeriod?.ruleId || 0,
          };
          setPeriodSaving(true);
          try {
            if (editingPeriod) {
              await updateRobotOrderTradePeriodApi(editingPeriod.id, payload);
              message.success('时间段已更新');
            } else {
              await createRobotOrderTradePeriodApi(payload);
              message.success('时间段已新增');
            }
            setPeriodOpen(false);
            periodActionRef.current?.reload();
            await load();
          } finally {
            setPeriodSaving(false);
          }
        }}
        destroyOnHidden
      >
        <Form
          form={periodForm}
          layout='vertical'
          className='mt-2'
        >
          <Form.Item
            name='periodCode'
            label='时间段代号'
            rules={[{ required: true, message: '请填写代号' }]}
            extra='写入交易单号，例如 A / B'
          >
            <Input
              maxLength={8}
              placeholder='A'
            />
          </Form.Item>
          <Form.Item
            name='startTime'
            label='开始时刻'
            rules={[{ required: true, message: '请选择开始时刻' }]}
          >
            <TimePicker
              format='HH:mm'
              minuteStep={1}
              needConfirm={false}
              className='w-full'
            />
          </Form.Item>
          <Form.Item
            name='endTime'
            label='结束时刻'
            rules={[{ required: true, message: '请选择结束时刻' }]}
            extra='跨天时段结束写次日时刻（如 B 结束 14:00）'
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
