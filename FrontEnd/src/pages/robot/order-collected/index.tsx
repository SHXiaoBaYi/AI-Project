import { useRef } from 'react';
import type { ActionType, ProColumnType } from '@ant-design/pro-components';
import { App, Popconfirm, Tag } from 'antd';
import BaseProTable from '@/components/BaseProTable';
import ActionButtons from '@/components/Buttons/ActionButtons';
import PermissionButton from '@/components/Buttons/PermissionButton';
import {
  deleteRobotOrderCollectedApi,
  listRobotOrderCollectedApi,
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
    <BaseProTable<RobotOrderCollected>
      actionRef={actionRef}
      rowKey='id'
      columns={columns}
      scroll={{ x: 1600 }}
      headerTitle='三个机器人收集的订单'
      toolBarRender={() => [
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
  );
}
