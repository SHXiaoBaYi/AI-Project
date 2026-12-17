import { useRef, useState } from 'react';
import { ProFormSelect, ProFormTextArea, type ActionType, type ProColumnType } from '@ant-design/pro-components';
import { App, Popconfirm, Tag } from 'antd';
import BaseProTable from '@/components/BaseProTable';
import BaseModalForm from '@/components/BaseModalForm';
import ActionButtons from '@/components/Buttons/ActionButtons';
import PermissionButton from '@/components/Buttons/PermissionButton';
import {
  deleteRobotOrderCollectedApi,
  listRobotOrderCollectGroupsApi,
  listRobotOrderCollectedApi,
  manualCollectRobotOrderApi,
  purgeEmptyRobotOrderCollectedApi,
  type RobotOrderCollected,
} from '@/api/robot';

const AGENT_COLOR: Record<string, string> = {
  SHIP: 'blue',
  COLLECT: 'green',
  ERP: 'orange',
};

export default function RobotOrderCollectedPage() {
  const actionRef = useRef<ActionType>(null);
  const { message } = App.useApp();
  const [manualOpen, setManualOpen] = useState(false);

  const columns: ProColumnType<RobotOrderCollected>[] = [
    {
      title: '操作',
      valueType: 'option',
      width: 80,
      fixed: 'left',
      search: false,
      render: (_, row) => (
        <ActionButtons
          items={[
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
      title: '聊天人',
      dataIndex: 'chatName',
      width: 120,
      search: false,
      render: (_, row) => row.chatName || row.staffId || '',
    },
    { title: '会话', dataIndex: 'chatPlace', width: 160, ellipsis: true, search: false },
    { title: '发货人', dataIndex: 'senderName', width: 90, search: false },
    { title: '发货电话', dataIndex: 'senderMobile', width: 120, search: false },
    { title: '收货人', dataIndex: 'receiverName', width: 90, search: false },
    { title: '收货电话', dataIndex: 'receiverMobile', width: 120, search: false },
    { title: '地址', dataIndex: 'address', ellipsis: true, search: false },
    { title: '商品', dataIndex: 'productName', width: 140, search: false },
    { title: '数量', dataIndex: 'quantity', width: 70, search: false },
    { title: '营业员', dataIndex: 'salesperson', width: 90, search: false },
    { title: '会员', dataIndex: 'memberName', width: 90, search: false },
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
        scroll={{ x: 1880 }}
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
          });
          return { data: res.rows || [], success: true, total: res.total || 0 };
        }}
      />
      <BaseModalForm
        title='手动收录'
        open={manualOpen}
        onOpenChange={setManualOpen}
        width={640}
        onFinish={async (values) => {
          const res = await manualCollectRobotOrderApi({
            openConversationId: String(values.openConversationId),
            content: String(values.content),
          });
          message.success(res.message || '已收录');
          actionRef.current?.reload();
          return true;
        }}
      >
        <p className='mb-3 text-sm text-neutral-500'>
          把前台没识别到的订单原文贴进来。写入方式和在这个群里 @小灵通
          发送这段文字一样，按现在的时间记入该群，下一次报单、审单、下载 ERP 会带上。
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
        <ProFormTextArea
          name='content'
          label='订单原文'
          rules={[{ required: true, message: '请粘贴订单原文' }]}
          fieldProps={{ rows: 12 }}
        />
      </BaseModalForm>
    </>
  );
}
