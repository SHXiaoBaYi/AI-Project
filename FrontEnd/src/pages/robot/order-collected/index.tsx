import { useRef, useState } from 'react';
import {
  ProFormDateTimePicker,
  ProFormDigit,
  ProFormSelect,
  ProFormText,
  ProFormTextArea,
  type ActionType,
  type ProColumnType,
} from '@ant-design/pro-components';
import dayjs from 'dayjs';
import { App, Popconfirm, Tag, Upload } from 'antd';
import type { UploadFile } from 'antd/es/upload/interface';
import BaseProTable from '@/components/BaseProTable';
import BaseModalForm from '@/components/BaseModalForm';
import ActionButtons from '@/components/Buttons/ActionButtons';
import PermissionButton from '@/components/Buttons/PermissionButton';
import {
  deleteRobotOrderCollectedApi,
  listRobotOrderCollectGroupsApi,
  listRobotOrderCollectedApi,
  manualCollectRobotOrderApi,
  manualCollectRobotOrderImageApi,
  purgeEmptyRobotOrderCollectedApi,
  updateRobotOrderCollectedApi,
  type RobotOrderCollected,
} from '@/api/robot';

const AGENT_COLOR: Record<string, string> = {
  SHIP: 'blue',
  COLLECT: 'green',
  ERP: 'orange',
};

function formatCollectedAt(value: unknown) {
  if (value == null || value === '') {
    return undefined;
  }
  if (dayjs.isDayjs(value)) {
    return value.format('YYYY-MM-DD HH:mm:ss');
  }
  const parsed = dayjs(String(value));
  return parsed.isValid() ? parsed.format('YYYY-MM-DD HH:mm:ss') : String(value);
}

export default function RobotOrderCollectedPage() {
  const actionRef = useRef<ActionType>(null);
  const { message } = App.useApp();
  const [manualOpen, setManualOpen] = useState(false);
  const [manualFile, setManualFile] = useState<File | null>(null);
  const [editing, setEditing] = useState<RobotOrderCollected | null>(null);

  const columns: ProColumnType<RobotOrderCollected>[] = [
    {
      title: '操作',
      valueType: 'option',
      width: 120,
      fixed: 'left',
      search: false,
      render: (_, row) => (
        <ActionButtons
          items={[
            {
              key: 'edit',
              perm: 'robot:collect:edit',
              label: '修改',
              onClick: () => setEditing(row),
            },
            {
              key: 'delete',
              perm: 'robot:collect:purge',
              label: '删除',
              confirmTitle: '删除这条收集记录？',
              onClick: () => {
                void deleteRobotOrderCollectedApi(row.id).then(() => {
                  message.success('已删除');
                  actionRef.current?.reload();
                });
              },
            },
          ]}
        />
      ),
    },
    {
      title: '机器人',
      dataIndex: 'agentCode',
      width: 130,
      valueType: 'select',
      valueEnum: {
        SHIP: '发货单机器人',
        COLLECT: '小灵通',
        ERP: 'ERP订单助手',
      },
      render: (_, row) => (
        <Tag color={AGENT_COLOR[row.agentCode || ''] || 'default'}>{row.agentName || row.agentCode}</Tag>
      ),
    },
    {
      title: '加单',
      dataIndex: 'addon',
      width: 90,
      valueType: 'select',
      valueEnum: {
        '1': { text: '加单' },
        '0': { text: '普通' },
      },
      render: (_, row) => (row.addon ? <Tag color='red'>加单</Tag> : null),
    },
    {
      title: '收录人',
      dataIndex: 'chatName',
      width: 120,
      search: false,
      render: (_, row) => row.chatName || row.staffId || '',
    },
    { title: '会话', dataIndex: 'chatPlace', width: 160, ellipsis: true, search: false },
    {
      title: '会话',
      dataIndex: 'openConversationId',
      hideInTable: true,
      valueType: 'select',
      fieldProps: { showSearch: true, optionFilterProp: 'label' },
      request: async () => {
        const rows = await listRobotOrderCollectGroupsApi();
        return (rows || []).map((group) => ({
          label: group.title || group.openConversationId,
          value: group.openConversationId,
        }));
      },
    },
    { title: '发货人', dataIndex: 'senderName', width: 90, search: false },
    { title: '发货电话', dataIndex: 'senderMobile', width: 120, search: false },
    { title: '收货人', dataIndex: 'receiverName', width: 90, search: false },
    { title: '收货电话', dataIndex: 'receiverMobile', width: 120, search: false },
    { title: '地址', dataIndex: 'address', ellipsis: true, search: false },
    { title: '商品', dataIndex: 'productName', width: 140, search: false },
    { title: '数量', dataIndex: 'quantity', width: 70, search: false },
    { title: '营业员', dataIndex: 'salesperson', width: 90, search: false },
    { title: '会员', dataIndex: 'memberName', width: 90, search: false },
    { title: '会员号', dataIndex: 'memberMobile', width: 120, search: false },
    { title: '收集时间', dataIndex: 'createTime', width: 170, search: false },
    {
      title: '关键字',
      dataIndex: 'keyword',
      hideInTable: true,
    },
    { title: '原文', dataIndex: 'content', ellipsis: true, search: false },
  ];

  return (
    <>
      <BaseProTable<RobotOrderCollected>
        actionRef={actionRef}
        rowKey='id'
        columns={columns}
        scroll={{ x: 2100 }}
        headerTitle='三个机器人收集的订单'
        toolBarRender={() => [
          <PermissionButton
            key='manual'
            perm='robot:collect:add'
            type='primary'
            onClick={() => setManualOpen(true)}
          >
            手动收录
          </PermissionButton>,
          <Popconfirm
            key='purge'
            title='删除没有收件人、商品和地址的收集记录？'
            onConfirm={() => {
              void purgeEmptyRobotOrderCollectedApi().then((res) => {
                message.success(res.message || '已处理');
                actionRef.current?.reload();
              });
            }}
          >
            <PermissionButton
              perm='robot:collect:purge'
              danger
            >
              删除没有内容的收集
            </PermissionButton>
          </Popconfirm>,
        ]}
        request={async (params) => {
          const res = await listRobotOrderCollectedApi({
            pageNum: params.current,
            pageSize: params.pageSize,
            agentCode: params.agentCode ? String(params.agentCode) : undefined,
            keyword: params.keyword ? String(params.keyword) : undefined,
            openConversationId: params.openConversationId ? String(params.openConversationId) : undefined,
            addon: params.addon === '1' || params.addon === '0' ? String(params.addon) : undefined,
          });
          return { data: res.rows || [], success: true, total: res.total || 0 };
        }}
      />
      <BaseModalForm
        title='手动收录'
        open={manualOpen}
        onOpenChange={(open) => {
          setManualOpen(open);
          if (!open) {
            setManualFile(null);
          }
        }}
        width={640}
        onFinish={async (values) => {
          const content = values.content == null ? '' : String(values.content).trim();
          if (!manualFile && !content) {
            message.warning('请粘贴订单原文，或上传订单图片');
            return false;
          }
          const collectedAt = formatCollectedAt(values.collectedAt);
          const collectorName = values.collectorName == null ? '' : String(values.collectorName).trim();
          const res = manualFile
            ? await manualCollectRobotOrderImageApi(
                String(values.openConversationId),
                manualFile,
                content,
                collectedAt,
                collectorName,
              )
            : await manualCollectRobotOrderApi({
                openConversationId: String(values.openConversationId),
                content,
                collectedAt,
                collectorName,
              });
          message.success(res.message || '已收录');
          setManualFile(null);
          actionRef.current?.reload();
          return true;
        }}
      >
        <p className='mb-3 text-sm text-neutral-500'>
          文字会先交给 DeepSeek
          解析，解析出订单后再收录到所选群。图片会先识别成文字，再走同一条解析和收录。收录时间填群里发出这条消息的时间，留空则用现在。收录人填当时发消息的人。下载
          ERP 按收录时间排序。
        </p>
        <ProFormSelect
          name='openConversationId'
          label='群'
          rules={[{ required: true, message: '请选择群' }]}
          request={async () => {
            const rows = await listRobotOrderCollectGroupsApi();
            return (rows || []).map((group) => ({
              label: group.title || group.openConversationId,
              value: group.openConversationId,
            }));
          }}
        />
        <div className='mb-4'>
          <div className='mb-2 text-sm'>订单图片</div>
          <Upload
            accept='image/png,image/jpeg,image/webp,image/gif'
            maxCount={1}
            fileList={
              manualFile ? [{ uid: 'manual-image', name: manualFile.name, status: 'done' } satisfies UploadFile] : []
            }
            beforeUpload={(file) => {
              const okType = file.type.startsWith('image/') || /\.(png|jpe?g|webp|gif)$/i.test(file.name);
              if (!okType) {
                message.warning('请上传 png、jpg、webp 或 gif 图片');
                return Upload.LIST_IGNORE;
              }
              if (file.size > 8 * 1024 * 1024) {
                message.warning('图片请小于 8MB');
                return Upload.LIST_IGNORE;
              }
              setManualFile(file);
              return false;
            }}
            onRemove={() => {
              setManualFile(null);
            }}
          >
            <PermissionButton
              perm='robot:collect:add'
              htmlType='button'
            >
              选择图片
            </PermissionButton>
          </Upload>
        </div>
        <div className='grid grid-cols-2 gap-x-3'>
          <ProFormDateTimePicker
            name='collectedAt'
            label='收录时间'
            fieldProps={{ className: 'w-full', showTime: true, format: 'YYYY-MM-DD HH:mm:ss' }}
          />
          <ProFormText
            name='collectorName'
            label='收录人'
            placeholder='群里发这条消息的人'
          />
        </div>
        <ProFormTextArea
          name='content'
          label='订单原文'
          placeholder='没有图片时粘贴订单原文。有图片时这里可以留空，也可以补一句说明。'
          fieldProps={{ rows: 8 }}
        />
      </BaseModalForm>
      <BaseModalForm
        title='修改收集'
        open={editing != null}
        onOpenChange={(open) => {
          if (!open) {
            setEditing(null);
          }
        }}
        width={640}
        initialValues={
          editing
            ? {
                ...editing,
                collectedAt: editing.createTime ? dayjs(editing.createTime) : undefined,
                collectorName: editing.chatName || '',
              }
            : undefined
        }
        onFinish={async (values) => {
          if (!editing) {
            return false;
          }
          await updateRobotOrderCollectedApi(editing.id, {
            senderName: String(values.senderName ?? ''),
            senderMobile: String(values.senderMobile ?? ''),
            receiverName: String(values.receiverName ?? ''),
            receiverMobile: String(values.receiverMobile ?? ''),
            address: String(values.address ?? ''),
            productName: String(values.productName ?? ''),
            quantity: values.quantity == null || values.quantity === '' ? undefined : Number(values.quantity),
            salesperson: String(values.salesperson ?? ''),
            memberName: String(values.memberName ?? ''),
            memberMobile: String(values.memberMobile ?? ''),
            remark: String(values.remark ?? ''),
            collectedAt: formatCollectedAt(values.collectedAt),
            collectorName: values.collectorName == null ? '' : String(values.collectorName).trim(),
          });
          message.success('已改正');
          setEditing(null);
          actionRef.current?.reload();
          return true;
        }}
      >
        <p className='mb-3 text-sm text-neutral-500'>
          只改这一条收货人。原文里对应的姓名、电话、地址、商品和数量会一起改，还没出的报单、审单、下载 ERP
          用改后的内容。发货人、营业员、会员号写在整段原文上，同一条消息里的其他行也会跟着变。
        </p>
        <div className='grid grid-cols-2 gap-x-3'>
          <ProFormText
            name='senderName'
            label='发货人'
          />
          <ProFormText
            name='senderMobile'
            label='发货电话'
          />
          <ProFormText
            name='receiverName'
            label='收货人'
          />
          <ProFormText
            name='receiverMobile'
            label='收货电话'
          />
          <ProFormText
            name='productName'
            label='商品'
            rules={[{ required: true, message: '请填写商品' }]}
          />
          <ProFormDigit
            name='quantity'
            label='数量'
            min={0}
            fieldProps={{ precision: 3 }}
          />
          <ProFormDateTimePicker
            name='collectedAt'
            label='收录时间'
            fieldProps={{ className: 'w-full', showTime: true, format: 'YYYY-MM-DD HH:mm:ss' }}
          />
          <ProFormText
            name='collectorName'
            label='收录人'
          />
          <ProFormText
            name='salesperson'
            label='营业员'
          />
          <ProFormText
            name='memberName'
            label='会员'
          />
          <ProFormText
            name='memberMobile'
            label='会员号'
          />
        </div>
        <ProFormTextArea
          name='address'
          label='地址'
          fieldProps={{ rows: 2 }}
        />
        <ProFormTextArea
          name='remark'
          label='备注'
          fieldProps={{ rows: 2 }}
        />
      </BaseModalForm>
    </>
  );
}
