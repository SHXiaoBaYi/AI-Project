import { memo, useEffect, useMemo, useRef, useState } from 'react';
import type { ActionType, ProColumnType } from '@ant-design/pro-components';
import { DownloadOutlined } from '@ant-design/icons';
import { Button, Card, DatePicker, Drawer, Radio, Space, Statistic, Table, Tag, message } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import type { Dayjs } from 'dayjs';
import dayjs from 'dayjs';
import BaseProTable from '@/components/BaseProTable';
import ActionButtons from '@/components/Buttons/ActionButtons';
import PermissionButton from '@/components/Buttons/PermissionButton';
import { AiAnalysisDrawer } from '@/components/hr/AiAnalysisDrawer';
import { HrJobDetailDrawer } from '@/components/hr/HrJobDetailDrawer';
import HrRequisitionLogDrawer from '@/components/hr/HrRequisitionLogDrawer';
import HrRequisitionMonthTaskDrawer, { type HrMonthTaskTarget } from '@/components/hr/HrRequisitionMonthTaskDrawer';
import { ResumeDrawer } from '@/components/hr/ResumeDrawer';
import {
  buildCandidateListColumns,
  CANDIDATE_LIST_DRAWER_WIDTH,
  type HrCandidateListRow,
} from '@/components/hr/candidateListColumns';
import { demoRangeByGrain, type DemoBoardGrain } from '@/constants/demoData';
import { usePermission } from '@/hooks/usePermission';
import { useResizableColumns } from '@/hooks/useResizableColumns';
import { downloadElementImage } from '@/utils/downloadElementImage';
import {
  getHrDepartmentsApi,
  getHrDictOptionsApi,
  getHrPanelApi,
  getHrPanelDetailApi,
  getHrUsersApi,
  updateHrPanelDeadlineApi,
  type HrPanelJobRow,
  type HrPanelMetric,
  type HrPanelPersonRow,
  type HrPanelQuery,
  type HrPanelStats,
} from '@/api/hr';

const PANEL_STATUS = [
  { label: '招聘中', value: 'OPEN' },
  { label: '已关闭', value: 'CLOSED' },
];

interface Dept {
  id: number;
  name: string;
  children?: Dept[];
}

function flattenDepts(rows: Dept[], prefix = ''): { value: number; label: string }[] {
  return rows.flatMap((row) => {
    const label = prefix ? `${prefix} / ${row.name}` : row.name;
    return [{ value: row.id, label }, ...flattenDepts(row.children || [], label)];
  });
}

function numId(value: unknown): number | undefined {
  if (value == null || value === '') return undefined;
  const n = Number(value);
  return Number.isFinite(n) ? n : undefined;
}

function renderJobPriority(record: HrPanelJobRow) {
  if (record.jobPriorityCode === 'P1' && record.monthTaskLabel) return record.monthTaskLabel;
  return record.jobPriorityLabel || '—';
}

function DeadlineCell({
  value,
  editable,
  saving,
  onChange,
}: {
  value?: string | null;
  editable: boolean;
  saving: boolean;
  onChange: (next: string | null) => void;
}) {
  if (!editable) return value || '—';
  return (
    <div
      onClick={(event) => event.stopPropagation()}
      onMouseDown={(event) => event.stopPropagation()}
    >
      <DatePicker
        size='small'
        className='w-[132px]'
        allowClear
        inputReadOnly
        placeholder='选择日期'
        format='YYYY-MM-DD'
        value={value ? dayjs(value) : null}
        disabled={saving}
        getPopupContainer={() => document.body}
        onChange={(next) => onChange(next ? next.format('YYYY-MM-DD') : null)}
      />
    </div>
  );
}

type PanelCandidateRow = HrPanelPersonRow & HrCandidateListRow;

function normalizeRange(grain: DemoBoardGrain, start: Dayjs, end: Dayjs): [Dayjs, Dayjs] {
  if (grain === 'week') return [start.startOf('week'), end.endOf('week')];
  if (grain === 'month') return [start.startOf('month'), end.endOf('month')];
  if (grain === 'year') return [start.startOf('year'), end.endOf('year')];
  return [start.startOf('day'), end.endOf('day')];
}

const STATS: { key: keyof HrPanelStats; metric: HrPanelMetric; title: string; suffix: string }[] = [
  { key: 'openJobCount', metric: 'OPEN_JOB', title: '目前在招岗位', suffix: '个' },
  { key: 'bgCheckCount', metric: 'BG_CHECK', title: '进入背调', suffix: '人' },
  { key: 'pendingOnboardCount', metric: 'PENDING_ONBOARD', title: '进入待入职', suffix: '人' },
  { key: 'todayScreenCount', metric: 'TODAY_SCREEN', title: '筛选简历', suffix: '人' },
  { key: 'todayPhoneCount', metric: 'TODAY_PHONE', title: '电话沟通', suffix: '人' },
  { key: 'todayInviteCount', metric: 'TODAY_INVITE', title: '约面', suffix: '人' },
  { key: 'todayInterviewCount', metric: 'TODAY_INTERVIEW', title: '实际面试', suffix: '人' },
  { key: 'todayInterviewPassCount', metric: 'TODAY_INTERVIEW_PASS', title: '通过面试', suffix: '人' },
];

const HrPanelPage = memo(function HrPanelPage() {
  const actionRef = useRef<ActionType>(null);
  const sheetRef = useRef<HTMLDivElement>(null);
  const [exporting, setExporting] = useState(false);
  const [stats, setStats] = useState<HrPanelStats>({});
  const [depts, setDepts] = useState<{ value: number; label: string }[]>([]);
  const [owners, setOwners] = useState<{ value: number; label: string }[]>([]);
  const [priorities, setPriorities] = useState<{ value: string; label: string }[]>([]);
  const [addresses, setAddresses] = useState<{ value: number; label: string }[]>([]);
  const [grain, setGrain] = useState<DemoBoardGrain>('day');
  const [range, setRange] = useState<[Dayjs, Dayjs]>(() => [dayjs().startOf('day'), dayjs().endOf('day')]);
  const lastQueryRef = useRef<HrPanelQuery>({});
  const [drawerOpen, setDrawerOpen] = useState(false);
  const [drawerTitle, setDrawerTitle] = useState('');
  const [drawerMetric, setDrawerMetric] = useState<HrPanelMetric | null>(null);
  const [drawerKind, setDrawerKind] = useState<'JOB' | 'PERSON'>('PERSON');
  const [drawerLoading, setDrawerLoading] = useState(false);
  const [drawerPage, setDrawerPage] = useState(1);
  const [drawerTotal, setDrawerTotal] = useState(0);
  const [jobRows, setJobRows] = useState<HrPanelJobRow[]>([]);
  const [peopleRows, setPeopleRows] = useState<HrPanelPersonRow[]>([]);
  const [jobDetail, setJobDetail] = useState<HrPanelJobRow | null>(null);
  const [resumePerson, setResumePerson] = useState<PanelCandidateRow | null>(null);
  const [aiPerson, setAiPerson] = useState<PanelCandidateRow | null>(null);
  const candidateColumns = useMemo(() => buildCandidateListColumns<PanelCandidateRow>(setAiPerson), []);
  const [taskOpen, setTaskOpen] = useState(false);
  const [taskTarget, setTaskTarget] = useState<HrMonthTaskTarget | null>(null);
  const [logOpen, setLogOpen] = useState(false);
  const { has } = usePermission();
  const canEditDeadline = has('hr:requisition:edit');
  const [deadlineSavingId, setDeadlineSavingId] = useState<number | null>(null);
  const [deadlineDraft, setDeadlineDraft] = useState<Record<number, string | null>>({});
  const saveDeadlineRef = useRef<(record: HrPanelJobRow, next: string | null) => Promise<void>>(async () => {});
  const deadlineLockRef = useRef(false);

  const deadlineOf = (record: HrPanelJobRow) =>
    Object.prototype.hasOwnProperty.call(deadlineDraft, record.id) ? deadlineDraft[record.id] : record.deadlineDate;

  useEffect(() => {
    void getHrDepartmentsApi().then((tree) => setDepts(flattenDepts((tree ?? []) as unknown as Dept[])));
    void getHrUsersApi('owner').then((list) =>
      setOwners(
        (list ?? []).map((item) => ({
          value: Number(
            (item as { userId?: number; user_id?: number }).userId ?? (item as { user_id?: number }).user_id,
          ),
          label: String((item as { nickname?: string }).nickname || ''),
        })),
      ),
    );
    void getHrDictOptionsApi('JOB_PRIORITY').then((rows) =>
      setPriorities(
        (rows ?? []).map((row) => ({
          value: row.code || '',
          label: [row.code, row.name].filter(Boolean).join(' '),
        })),
      ),
    );
    void getHrDictOptionsApi('WORK_ADDRESS').then((rows) =>
      setAddresses(
        (rows ?? []).map((row) => ({
          value: row.id,
          label: row.category ? `${row.category} · ${row.name}` : row.name,
        })),
      ),
    );
  }, []);

  const onGrainChange = (g: DemoBoardGrain) => {
    setGrain(g);
    setRange(g === 'day' ? [dayjs().startOf('day'), dayjs().endOf('day')] : demoRangeByGrain(g));
  };

  const pickerProps =
    grain === 'week'
      ? { picker: 'week' as const }
      : grain === 'month'
        ? { picker: 'month' as const }
        : grain === 'year'
          ? { picker: 'year' as const }
          : { picker: 'date' as const };

  const dateQuery = useMemo(() => {
    const [start, end] = normalizeRange(grain, range[0], range[1]);
    return {
      grain,
      startDate: start.format('YYYY-MM-DD'),
      endDate: end.format('YYYY-MM-DD'),
    };
  }, [grain, range]);

  const columns: ProColumnType<HrPanelJobRow>[] = useMemo(
    () => [
      {
        title: '操作',
        valueType: 'option',
        width: 100,
        render: (_, record) => (
          <ActionButtons
            items={[
              {
                key: 'monthTask',
                label: '任务要求',
                perm: 'hr:requisition:task',
                onClick: () => {
                  setTaskTarget({ id: record.id, jobName: record.jobName });
                  setTaskOpen(true);
                },
              },
            ]}
          />
        ),
      },
      {
        title: '岗位状态',
        dataIndex: 'panelStatus',
        valueType: 'select',
        width: 100,
        initialValue: 'OPEN',
        fieldProps: { options: PANEL_STATUS, allowClear: true },
        render: (_, record) => (
          <Tag color={record.panelStatus === 'OPEN' ? 'processing' : 'default'}>{record.panelStatusLabel || '—'}</Tag>
        ),
      },
      {
        title: '需求部门',
        dataIndex: 'deptId',
        valueType: 'select',
        hideInTable: true,
        fieldProps: { options: depts, allowClear: true, showSearch: true, optionFilterProp: 'label' },
      },
      {
        title: '需求部门',
        dataIndex: 'deptName',
        search: false,
        width: 140,
        ellipsis: true,
        render: (_, record) => record.deptName || '—',
      },
      {
        title: '岗位名称',
        dataIndex: 'jobName',
        ellipsis: true,
        width: 160,
        render: (_, record) => (
          <Button
            type='link'
            className='h-auto max-w-full truncate px-0'
            onClick={() => setJobDetail(record)}
          >
            {record.jobName || '—'}
          </Button>
        ),
      },
      {
        title: 'HC',
        dataIndex: 'headcount',
        search: false,
        width: 70,
        render: (_, record) => (record.headcount == null ? '—' : record.headcount),
      },
      {
        title: '招聘负责人',
        dataIndex: 'ownerUserIds',
        valueType: 'select',
        hideInTable: true,
        fieldProps: {
          mode: 'multiple',
          maxTagCount: 'responsive',
          options: owners,
          allowClear: true,
          showSearch: true,
          optionFilterProp: 'label',
        },
      },
      {
        title: '负责人',
        dataIndex: 'ownerName',
        search: false,
        width: 120,
        ellipsis: true,
        render: (_, record) => record.ownerName || '—',
      },
      {
        title: '岗位优先级',
        dataIndex: 'jobPriorityCode',
        valueType: 'select',
        width: 220,
        ellipsis: true,
        fieldProps: { options: priorities, allowClear: true, showSearch: true, optionFilterProp: 'label' },
        render: (_, record) => renderJobPriority(record),
      },
      {
        title: '工作地址',
        dataIndex: 'workAddressId',
        valueType: 'select',
        hideInTable: true,
        fieldProps: { options: addresses, allowClear: true, showSearch: true, optionFilterProp: 'label' },
      },
      {
        title: '工作地点',
        dataIndex: 'workLocation',
        search: false,
        width: 120,
        ellipsis: true,
        render: (_, record) => record.workLocation || '—',
      },
      {
        title: '接收日',
        dataIndex: 'receivedDate',
        search: false,
        width: 120,
        render: (_, record) => record.receivedDate || '—',
      },
      {
        title: '任务截止日期',
        dataIndex: 'deadlineDate',
        search: false,
        width: 168,
        render: (_, record) => (
          <DeadlineCell
            value={deadlineOf(record)}
            editable={canEditDeadline}
            saving={deadlineSavingId === record.id}
            onChange={(next) => void saveDeadlineRef.current(record, next)}
          />
        ),
      },
      {
        title: '招聘天数',
        dataIndex: 'recruitingDays',
        search: false,
        width: 100,
        render: (_, record) => (record.recruitingDays == null ? '—' : record.recruitingDays),
      },
      {
        title: '区间进展',
        dataIndex: 'progressSummary',
        search: false,
        ellipsis: true,
        width: 280,
        render: (_, record) => record.progressSummary || '无',
      },
    ],
    [addresses, canEditDeadline, deadlineDraft, deadlineSavingId, depts, owners, priorities],
  );
  const resizable = useResizableColumns('hr-panel-job-list-widths', columns);

  const jobColumns: ColumnsType<HrPanelJobRow> = useMemo(
    () => [
      {
        title: '岗位状态',
        dataIndex: 'panelStatusLabel',
        width: 90,
        render: (_, record) => (
          <Tag color={record.panelStatus === 'OPEN' ? 'processing' : 'default'}>{record.panelStatusLabel || '—'}</Tag>
        ),
      },
      { title: '需求部门', dataIndex: 'deptName', ellipsis: true, width: 140, render: (v) => v || '—' },
      {
        title: '岗位名称',
        dataIndex: 'jobName',
        ellipsis: true,
        width: 160,
        render: (_, record) => (
          <Button
            type='link'
            className='h-auto max-w-full truncate px-0'
            onClick={() => setJobDetail(record)}
          >
            {record.jobName || '—'}
          </Button>
        ),
      },
      { title: 'HC', dataIndex: 'headcount', width: 70, render: (v) => (v == null ? '—' : v) },
      { title: '负责人', dataIndex: 'ownerName', ellipsis: true, width: 120, render: (v) => v || '—' },
      {
        title: '岗位优先级',
        dataIndex: 'jobPriorityLabel',
        ellipsis: true,
        width: 220,
        render: (_, record) => renderJobPriority(record),
      },
      { title: '工作地点', dataIndex: 'workLocation', width: 120, render: (v) => v || '—' },
      { title: '接收日', dataIndex: 'receivedDate', width: 120, render: (v) => v || '—' },
      {
        title: '任务截止日期',
        dataIndex: 'deadlineDate',
        width: 168,
        render: (_, record) => (
          <DeadlineCell
            value={deadlineOf(record)}
            editable={canEditDeadline}
            saving={deadlineSavingId === record.id}
            onChange={(next) => void saveDeadlineRef.current(record, next)}
          />
        ),
      },
      { title: '招聘天数', dataIndex: 'recruitingDays', width: 90, render: (v) => (v == null ? '—' : v) },
      { title: '区间进展', dataIndex: 'progressSummary', ellipsis: true, render: (v) => v || '无' },
    ],
    [canEditDeadline, deadlineDraft, deadlineSavingId],
  );

  const peopleColumns: ColumnsType<PanelCandidateRow> = useMemo(
    () => [
      ...candidateColumns,
      { title: '岗位名称', dataIndex: 'jobName', ellipsis: true, width: 160, render: (v) => v || '—' },
      { title: '需求部门', dataIndex: 'deptName', ellipsis: true, width: 140, render: (v) => v || '—' },
      { title: '负责人', dataIndex: 'ownerName', width: 120, ellipsis: true, render: (v) => v || '—' },
      { title: '当前阶段', dataIndex: 'stageName', width: 120, render: (v) => v || '—' },
      { title: '发生时间', dataIndex: 'occurredAt', width: 150, render: (v) => v || '—' },
      { title: '结果', dataIndex: 'resultLabel', width: 100, render: (v) => v || '—' },
    ],
    [candidateColumns],
  );

  const loadDetail = async (metric: HrPanelMetric, page = 1) => {
    setDrawerLoading(true);
    try {
      const res = await getHrPanelDetailApi({
        ...lastQueryRef.current,
        metric,
        pageNum: page,
        pageSize: 10,
      });
      setDrawerKind(res?.kind === 'JOB' ? 'JOB' : 'PERSON');
      setDrawerTitle(res?.title || '');
      setDrawerTotal(res?.total ?? 0);
      setJobRows(res?.jobs ?? []);
      setPeopleRows(res?.people ?? []);
      setDrawerPage(page);
    } finally {
      setDrawerLoading(false);
    }
  };

  saveDeadlineRef.current = async (record, next) => {
    const current =
      (Object.prototype.hasOwnProperty.call(deadlineDraft, record.id)
        ? deadlineDraft[record.id]
        : record.deadlineDate) || null;
    const normalized = next || null;
    if (current === normalized || deadlineLockRef.current) return;
    deadlineLockRef.current = true;
    setDeadlineDraft((prev) => ({ ...prev, [record.id]: normalized }));
    setDeadlineSavingId(record.id);
    let saved = false;
    try {
      await updateHrPanelDeadlineApi({ requisitionId: record.id, deadlineDate: normalized });
      saved = true;
      message.success(normalized ? '已更新任务截止日期' : '已清除任务截止日期');
      setJobRows((rows) =>
        rows.map((row) => (row.id === record.id ? { ...row, deadlineDate: normalized || undefined } : row)),
      );
      await actionRef.current?.reload();
      setDeadlineDraft((prev) => {
        const copy = { ...prev };
        delete copy[record.id];
        return copy;
      });
    } catch {
      if (!saved) {
        setDeadlineDraft((prev) => {
          const copy = { ...prev };
          delete copy[record.id];
          return copy;
        });
      }
    } finally {
      deadlineLockRef.current = false;
      setDeadlineSavingId(null);
    }
  };

  const openDetail = (metric: HrPanelMetric, title: string) => {
    setDrawerMetric(metric);
    setDrawerTitle(title);
    setDrawerOpen(true);
    void loadDetail(metric, 1);
  };

  const exportSheet = async () => {
    const sheet = sheetRef.current;
    if (!sheet || exporting) return;
    setExporting(true);
    const hide = message.loading('正在生成图片…', 0);
    try {
      await downloadElementImage(sheet, `招聘面板-${dateQuery.startDate}_${dateQuery.endDate}.png`);
      message.success('已导出图片');
    } catch {
      message.error('导出图片失败');
    } finally {
      hide();
      setExporting(false);
    }
  };

  return (
    <div
      ref={sheetRef}
      className='flex flex-col gap-4'
    >
      <Card
        size='small'
        title='招聘面板筛选'
        extra={
          <span data-export-ignore>
            <Button
              type='primary'
              ghost
              icon={<DownloadOutlined />}
              loading={exporting}
              onClick={() => void exportSheet()}
            >
              导出图片
            </Button>
          </span>
        }
      >
        <Space wrap>
          <Radio.Group
            value={grain}
            optionType='button'
            options={[
              { label: '日', value: 'day' },
              { label: '周', value: 'week' },
              { label: '月', value: 'month' },
              { label: '年', value: 'year' },
            ]}
            onChange={(e) => onGrainChange(e.target.value)}
          />
          <DatePicker.RangePicker
            {...pickerProps}
            value={range}
            allowClear={false}
            onChange={(value) => {
              if (value?.[0] && value?.[1]) {
                setRange(normalizeRange(grain, value[0], value[1]));
              }
            }}
          />
          <span className='text-xs text-neutral-500'>
            当前统计：{dateQuery.startDate} ~ {dateQuery.endDate}
            （「目前在招岗位」与下方列表均为当前筛选下的需求条数，不受日期影响；进入背调/待入职、筛选简历、电话、约面、面试及列表「区间进展」按该区间）
          </span>
        </Space>
      </Card>

      <BaseProTable<HrPanelJobRow>
        rowKey='id'
        actionRef={actionRef}
        headerTitle='岗位列表'
        columns={resizable.columns}
        components={resizable.components}
        params={dateQuery}
        pagination={{ defaultPageSize: 10 }}
        scroll={{ x: resizable.totalWidth }}
        toolBarRender={() => [
          <PermissionButton
            key='log'
            perm='hr:requisition:log'
            onClick={() => setLogOpen(true)}
          >
            操作日志
          </PermissionButton>,
        ]}
        tableExtraRender={() => (
          <div className='mb-3 grid grid-cols-2 gap-3 md:grid-cols-4'>
            {STATS.map((item) => (
              <Card
                key={item.key}
                size='small'
                className='cursor-pointer hover:border-blue-300'
                onClick={() => openDetail(item.metric, item.title)}
              >
                <Statistic
                  title={item.title}
                  value={stats[item.key] ?? 0}
                  suffix={item.suffix}
                  valueStyle={{ color: '#1677ff' }}
                />
              </Card>
            ))}
          </div>
        )}
        request={async (params) => {
          const startDate = String(params.startDate || dateQuery.startDate || '');
          const endDate = String(params.endDate || dateQuery.endDate || '');
          const grain = (params.grain as HrPanelQuery['grain']) || dateQuery.grain;
          const query: HrPanelQuery = {
            grain,
            startDate: startDate || undefined,
            endDate: endDate || undefined,
            panelStatus: (params.panelStatus as string) || undefined,
            deptId: numId(params.deptId),
            jobName: (params.jobName as string) || undefined,
            ownerUserIds: Array.isArray(params.ownerUserIds)
              ? (params.ownerUserIds as unknown[]).map((v) => Number(v)).filter((n) => Number.isFinite(n) && n > 0)
              : undefined,
            jobPriorityCode: (params.jobPriorityCode as string) || undefined,
            workAddressId: numId(params.workAddressId),
          };
          lastQueryRef.current = query;
          const res = await getHrPanelApi({
            ...query,
            pageNum: params.current,
            pageSize: params.pageSize,
          });
          setStats(res?.stats ?? {});
          return { data: res?.rows ?? [], success: true, total: res?.total ?? 0 };
        }}
      />
      <Drawer
        title={drawerTitle || '指标明细'}
        open={drawerOpen}
        width={CANDIDATE_LIST_DRAWER_WIDTH}
        destroyOnHidden
        onClose={() => {
          setDrawerOpen(false);
          setResumePerson(null);
          setAiPerson(null);
        }}
      >
        {drawerKind === 'JOB' ? (
          <Table<HrPanelJobRow>
            rowKey='id'
            size='small'
            loading={drawerLoading}
            dataSource={jobRows}
            columns={jobColumns}
            scroll={{ x: 1200 }}
            pagination={{
              current: drawerPage,
              pageSize: 10,
              total: drawerTotal,
              showSizeChanger: false,
              onChange: (page) => drawerMetric && void loadDetail(drawerMetric, page),
            }}
          />
        ) : (
          <Table<PanelCandidateRow>
            rowKey='applicationId'
            size='small'
            loading={drawerLoading}
            dataSource={peopleRows.map((row) => ({ ...row, displayName: row.displayName || row.candidateName }))}
            columns={peopleColumns}
            scroll={{ x: 1680 }}
            onRow={(record) => ({
              className: 'cursor-pointer',
              onClick: () => setResumePerson(record),
            })}
            pagination={{
              current: drawerPage,
              pageSize: 10,
              total: drawerTotal,
              showSizeChanger: false,
              onChange: (page) => drawerMetric && void loadDetail(drawerMetric, page),
            }}
          />
        )}
      </Drawer>
      {resumePerson ? (
        <ResumeDrawer
          applicationId={resumePerson.applicationId}
          fileName={resumePerson.resumeName}
          open
          onClose={() => setResumePerson(null)}
          showCommRecords
        />
      ) : null}
      {aiPerson ? (
        <AiAnalysisDrawer
          applicationId={aiPerson.applicationId}
          name={aiPerson.displayName || aiPerson.candidateName || '候选人'}
          open
          onClose={() => setAiPerson(null)}
        />
      ) : null}
      <HrJobDetailDrawer
        open={jobDetail != null}
        requisitionId={jobDetail?.id}
        fallback={{
          jobName: jobDetail?.jobName,
          deptName: jobDetail?.deptName,
          cardStatusLabel: jobDetail?.panelStatusLabel,
          ownerName: jobDetail?.ownerName,
          headcount: jobDetail?.headcount,
          workLocation: jobDetail?.workLocation,
          jobPriorityLabel: jobDetail?.jobPriorityLabel,
          jobPriorityCode: jobDetail?.jobPriorityCode,
          receivedDate: jobDetail?.receivedDate,
          status: jobDetail?.panelStatus,
          statusLabel: jobDetail?.panelStatusLabel,
        }}
        onClose={() => setJobDetail(null)}
      />
      <HrRequisitionMonthTaskDrawer
        open={taskOpen}
        onClose={() => {
          setTaskOpen(false);
          setTaskTarget(null);
        }}
        target={taskTarget}
        entrySource='PANEL'
      />
      <HrRequisitionLogDrawer
        open={logOpen}
        onClose={() => setLogOpen(false)}
      />
    </div>
  );
});

export default HrPanelPage;
