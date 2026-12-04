import { memo, useCallback, useEffect, useRef, useState } from 'react';
import {
  App,
  Button,
  Card,
  Col,
  DatePicker,
  Descriptions,
  Drawer,
  Progress,
  Row,
  Select,
  Space,
  Statistic,
  Table,
  Tag,
  Typography,
} from 'antd';
import type { ColumnsType } from 'antd/es/table';
import dayjs, { type Dayjs } from 'dayjs';
import PermissionButton from '@/components/Buttons/PermissionButton';
import {
  backfillHrKpiAssessmentApi,
  getHrKpiAssessmentApi,
  getHrKpiAssessmentCandidatesApi,
  getHrUsersApi,
  type HrKpiAssessment,
  type HrKpiAssessmentCandidates,
} from '@/api/hr';
import { hrStageDisplayName } from '@/constants/hrStages';

type TaskRow = HrKpiAssessment['tasks'][number];

const STATUS_OPTIONS = [
  { label: '全部', value: '' },
  { label: '未完成', value: 'OPEN' },
  { label: '已完成', value: 'DONE' },
];

function fmtDate(value?: string) {
  if (!value) return '—';
  return String(value).replace('T', ' ').slice(0, 10);
}

function fmtScore(n?: number) {
  if (n == null || Number.isNaN(n)) return '0';
  const v = Math.round(Number(n) * 100) / 100;
  return Number.isInteger(v) ? String(v) : v.toFixed(2);
}

/** 展示为「已得分 / 满分」，得分可含小数；满分为当月已配置岗位任务总分 */
function scoreOverBase(score?: number, base?: number) {
  const s = score == null || Number.isNaN(score) ? 0 : Number(score);
  const b = base == null || Number.isNaN(base) || base < 0 ? 0 : Number(base);
  const sText = Number.isInteger(s) ? String(Math.round(s)) : s.toFixed(2);
  const bText = Number.isInteger(b) ? String(Math.round(b)) : b.toFixed(2);
  return `${sText} / ${bText}`;
}

/** 相对考核满分的达成比例 0~100 */
function scoreAttainPct(score?: number, max?: number) {
  const s = score == null || Number.isNaN(score) ? 0 : Number(score);
  const m = max == null || Number.isNaN(max) || max <= 0 ? 0 : Number(max);
  if (m <= 0) return 0;
  return Math.min(100, Math.round((s / m) * 1000) / 10);
}

function doneReasonLabel(reason?: string, priority?: string) {
  if (reason === 'QUALIFIED_RESUME') return '合格简历达标';
  if (reason === 'ONBOARD') return priority === 'P1' ? '入职达标' : '入职';
  return reason || '—';
}

function doneReasonColor(reason?: string) {
  if (reason === 'QUALIFIED_RESUME') return 'purple';
  if (reason === 'ONBOARD') return 'cyan';
  return 'default';
}

/** 例：P0 达标 1/2 · P1 到岗 0/1 · P1 简历 1/1 */
function ownerScoreBreakdown(o: {
  p0Done?: number;
  p0Due?: number;
  p1Due?: number;
  p1Done?: number;
  p1DoneOnboard?: number;
  p1DoneResume?: number;
}) {
  const p0 = `必须到岗 ${o.p0Done ?? 0}/${o.p0Due ?? 0}`;
  const p1 = `灵活到岗 ${o.p1Done ?? 0}/${o.p1Due ?? 0}`;
  const detail =
    (o.p1DoneOnboard ?? 0) > 0 || (o.p1DoneResume ?? 0) > 0
      ? `（到岗${o.p1DoneOnboard ?? 0} · 简历${o.p1DoneResume ?? 0}）`
      : '';
  return `${p0} · ${p1}${detail}`;
}

const AssessmentPage = memo(function AssessmentPage() {
  const { message } = App.useApp();
  const [month, setMonth] = useState<Dayjs>(dayjs().startOf('month'));
  const [owners, setOwners] = useState<number[]>([]);
  const [status, setStatus] = useState('');
  const [userOptions, setUserOptions] = useState<{ value: number; label: string }[]>([]);
  const [data, setData] = useState<HrKpiAssessment | null>(null);
  const [loading, setLoading] = useState(false);
  const [backfilling, setBackfilling] = useState(false);
  const tableHostRef = useRef<HTMLDivElement>(null);
  const [tableBodyY, setTableBodyY] = useState(320);
  const [detailTask, setDetailTask] = useState<TaskRow | null>(null);
  const [detail, setDetail] = useState<HrKpiAssessmentCandidates | null>(null);
  const [detailLoading, setDetailLoading] = useState(false);

  const openCandidates = useCallback(
    async (row: TaskRow) => {
      setDetailTask(row);
      setDetail(null);
      setDetailLoading(true);
      try {
        const res = await getHrKpiAssessmentCandidatesApi({
          requisitionId: row.requisitionId,
          settleMonth: month.format('YYYY-MM-01'),
          doneReason: row.doneReason,
        });
        setDetail(res);
      } finally {
        setDetailLoading(false);
      }
    },
    [month],
  );

  useEffect(() => {
    getHrUsersApi('owner').then((list) =>
      setUserOptions(
        list.map((item) => {
          const row = item as { userId?: number; user_id?: number; nickname: string };
          return { value: Number(row.userId ?? row.user_id), label: row.nickname };
        }),
      ),
    );
  }, []);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const res = await getHrKpiAssessmentApi({
        settleMonth: month.format('YYYY-MM-01'),
        ownerUserIds: owners.length ? owners : undefined,
        status: status || undefined,
      });
      setData(res);
    } finally {
      setLoading(false);
    }
  }, [month, owners, status]);

  useEffect(() => {
    load();
  }, [load]);

  useEffect(() => {
    const host = tableHostRef.current;
    if (!host || typeof ResizeObserver === 'undefined') return;
    const measure = () => {
      const head =
        (host.querySelector('.ant-table-header') as HTMLElement | null) ||
        (host.querySelector('.ant-table-thead') as HTMLElement | null);
      const pagination = host.querySelector('.ant-table-pagination') as HTMLElement | null;
      const headH = head?.offsetHeight || 39;
      const pageH = pagination ? pagination.offsetHeight + 16 : 56;
      setTableBodyY(Math.max(120, host.clientHeight - headH - pageH));
    };
    measure();
    const ro = new ResizeObserver(measure);
    ro.observe(host);
    return () => ro.disconnect();
  }, [data?.tasks?.length, loading]);

  const weightP0 = data?.weightP0 ?? 2;
  const weightP1 = data?.weightP1 ?? 1;
  const ownerRows = data?.owners ?? [];
  const sumOwnerScore = ownerRows.reduce((n, o) => n + (Number(o.score) || 0), 0);
  const sumOwnerMaxWeight = ownerRows.reduce((n, o) => n + (Number(o.totalWeight) || 0), 0);
  /** 整体与各人卡片同源：已得分/满分均为负责人汇总之和 */
  const overallScore = ownerRows.length > 0 ? Math.round(sumOwnerScore * 100) / 100 : (data?.overallScore ?? 0);
  const overallMax = ownerRows.length > 0 ? Math.round(sumOwnerMaxWeight * 100) / 100 : (data?.overallScoreMax ?? 0);
  const overallAttain = scoreAttainPct(overallScore, overallMax);
  const overallP0Done = (data?.owners ?? []).reduce((n, o) => n + (o.p0Done ?? 0), 0);
  const overallP1Onboard = (data?.owners ?? []).reduce((n, o) => n + (o.p1DoneOnboard ?? 0), 0);
  const overallP1ResumeDone = (data?.owners ?? []).reduce((n, o) => n + (o.p1DoneResume ?? 0), 0);

  const candidateColumns: ColumnsType<HrKpiAssessmentCandidates['items'][number]> = [
    { title: '#', key: 'idx', width: 48, render: (_v, _r, i) => i + 1 },
    { title: '候选人', dataIndex: 'candidateName', width: 100, ellipsis: true, render: (v) => v || '—' },
    { title: '电话', dataIndex: 'phone', width: 120, render: (v) => v || '—' },
    {
      title: detail?.doneReason === 'QUALIFIED_RESUME' ? '合格时间' : '入职时间',
      dataIndex: 'hitAt',
      width: 110,
      render: fmtDate,
    },
    { title: '当前阶段', dataIndex: 'currentStage', width: 110, render: (v) => hrStageDisplayName(v) },
    { title: '提交人', dataIndex: 'submitterName', width: 88, ellipsis: true, render: (v) => v || '—' },
    {
      title: '计入达标',
      dataIndex: 'counted',
      width: 80,
      render: (v: boolean) => (v ? <Tag color='success'>计入</Tag> : <Tag>超出</Tag>),
    },
  ];

  const taskColumns: ColumnsType<TaskRow> = [
    { title: '负责人', dataIndex: 'ownerName', width: 88, ellipsis: true },
    { title: '岗位', dataIndex: 'jobName', ellipsis: true },
    {
      title: '优先级',
      dataIndex: 'priorityCode',
      width: 72,
      render: (v: string) => (
        <Tag color={v === 'P0' ? 'red' : 'blue'}>{v === 'P0' ? '必须到岗' : v === 'P1' ? '灵活到岗' : v || '—'}</Tag>
      ),
    },
    { title: 'HC', dataIndex: 'slotNo', width: 56 },
    {
      title: '记分',
      dataIndex: 'weight',
      width: 64,
      render: (v, row) => {
        const w = (v as number | undefined) ?? (row.priorityCode === 'P0' ? weightP0 : weightP1);
        return fmtScore(Number(w));
      },
    },
    {
      title: '状态',
      dataIndex: 'status',
      width: 80,
      render: (v: string, row) =>
        v === 'DONE' ? (
          <Tag color='success'>已完成</Tag>
        ) : Number(row.earnedWeight ?? 0) > 0 ? (
          <Tag color='gold'>进行中</Tag>
        ) : (
          <Tag color='processing'>未完成</Tag>
        ),
    },
    {
      title: '计入得分',
      dataIndex: 'earnedWeight',
      width: 88,
      render: (v, row) => {
        if (v != null && v !== '') return fmtScore(Number(v));
        return row.status === 'DONE'
          ? fmtScore(Number(row.weight ?? (row.priorityCode === 'P0' ? weightP0 : weightP1)))
          : '0';
      },
    },
    { title: '发布', dataIndex: 'publishedAt', width: 110, render: fmtDate },
    { title: '任务截止日期', dataIndex: 'dueAt', width: 120, render: fmtDate },
    {
      title: '完成方式',
      dataIndex: 'doneReason',
      width: 120,
      render: (v: string | undefined, row) => {
        if (row.status === 'DONE' && v) {
          return (
            <Tag
              color={doneReasonColor(v)}
              className='cursor-pointer'
              onClick={() => openCandidates(row)}
            >
              {doneReasonLabel(v, row.priorityCode)} ›
            </Tag>
          );
        }
        return '—';
      },
    },
  ];

  return (
    <div className='flex h-[calc(100vh-100px)] min-h-0 flex-col gap-3 overflow-hidden p-1'>
      <Card
        size='small'
        className='shrink-0 overflow-x-hidden'
      >
        <Space wrap>
          <span className='text-sm text-neutral-500'>核算月</span>
          <DatePicker
            picker='month'
            value={month}
            allowClear={false}
            onChange={(v) => v && setMonth(v.startOf('month'))}
          />
          <span className='text-sm text-neutral-500'>负责人</span>
          <Select
            mode='multiple'
            allowClear
            placeholder='全部'
            className='max-w-[280px] min-w-[180px]'
            options={userOptions}
            value={owners}
            onChange={setOwners}
            maxTagCount='responsive'
            optionFilterProp='label'
            showSearch
          />
          <span className='text-sm text-neutral-500'>状态</span>
          <Select
            className='w-[110px]'
            options={STATUS_OPTIONS}
            value={status}
            onChange={setStatus}
          />
          <PermissionButton
            perm='hr:kpi:view'
            loading={backfilling}
            onClick={async () => {
              setBackfilling(true);
              try {
                const n = await backfillHrKpiAssessmentApi();
                message.success(`历史回填完成，处理 ${n} 个 P0/P1 岗位`);
                load();
              } finally {
                setBackfilling(false);
              }
            }}
          >
            回填历史数据
          </PermissionButton>
          <Button
            onClick={() => load()}
            loading={loading}
          >
            刷新
          </Button>
        </Space>
        <Typography.Paragraph
          type='secondary'
          className='!mt-2 !mb-0 text-xs leading-relaxed'
        >
          {data?.scoreRuleHint ||
            '完成日不晚于任务截止日期的，得分记入截止日期所在月；超过截止日期仍未达标的，按原周期顺延，从该截止日期重新计数，此前的合格简历作废。'}
        </Typography.Paragraph>
      </Card>

      <div className='max-h-[38%] shrink-0 overflow-x-hidden overflow-y-auto'>
        <Row gutter={[12, 12]}>
          <Col
            xs={24}
            sm={12}
            lg={8}
            xl={6}
          >
            <Card
              size='small'
              className='overflow-hidden border-sky-200 bg-sky-50/60'
              loading={loading && !data}
            >
              <div className='mb-2 truncate font-medium text-sky-800'>整体得分</div>
              <Statistic
                title='考核得分'
                value={scoreOverBase(overallScore, overallMax)}
              />
              <Progress
                percent={overallAttain}
                size='small'
                showInfo={false}
                className='!mt-2 !mb-1'
                strokeColor='#0ea5e9'
              />
              <div className='text-xs text-neutral-500'>达成 {overallAttain}%</div>
              <div className='mt-2 text-xs leading-relaxed text-neutral-500'>
                各人已得分之和 / 各人任务满分之和（与上方卡片分母一致）
                <br />
                必须到岗 {overallP0Done} · 灵活到岗-入职 {overallP1Onboard}
                {overallP1ResumeDone > 0 ? ` · 灵活到岗-简历 ${overallP1ResumeDone}` : ''}
              </div>
            </Card>
          </Col>
          {(data?.owners ?? []).map((o) => {
            const ownerMax = o.totalWeight != null && o.totalWeight > 0 ? o.totalWeight : 0;
            const attain = scoreAttainPct(o.score, ownerMax);
            return (
              <Col
                key={o.ownerUserId}
                xs={24}
                sm={12}
                lg={8}
                xl={6}
              >
                <Card
                  size='small'
                  className='overflow-hidden'
                >
                  <div className='mb-2 truncate font-medium'>{o.ownerName || o.ownerUserId}</div>
                  <Statistic
                    title='考核得分'
                    value={scoreOverBase(o.score, ownerMax)}
                  />
                  <Progress
                    percent={attain}
                    size='small'
                    showInfo={false}
                    className='!mt-2 !mb-1'
                  />
                  <div className='text-xs text-neutral-500'>达成 {attain}%</div>
                  <div className='mt-2 text-xs leading-relaxed text-neutral-500'>
                    HC {o.doneCount}/{o.dueCount} · 未完成 {o.openCount}
                    <br />
                    {ownerScoreBreakdown(o)}
                  </div>
                </Card>
              </Col>
            );
          })}
          {!loading && !(data?.owners ?? []).length ? (
            <Col span={24}>
              <Card size='small'>
                <div className='py-6 text-center text-neutral-400'>本月暂无考核任务</div>
              </Card>
            </Col>
          ) : null}
        </Row>
      </div>

      <Card
        size='small'
        title='任务明细'
        className='flex min-h-0 flex-1 flex-col overflow-hidden [&_.ant-card-body]:flex [&_.ant-card-body]:min-h-0 [&_.ant-card-body]:flex-1 [&_.ant-card-body]:flex-col [&_.ant-card-body]:overflow-hidden [&_.ant-card-body]:!pt-3'
      >
        <div
          ref={tableHostRef}
          className='min-h-0 flex-1 overflow-hidden overflow-x-hidden'
        >
          <Table
            rowKey={(row) => `${row.requisitionId ?? 0}-${row.ownerUserId ?? 0}`}
            size='small'
            loading={loading}
            dataSource={data?.tasks ?? []}
            columns={taskColumns}
            scroll={{ y: tableBodyY }}
            tableLayout='fixed'
            pagination={{ pageSize: 20, showSizeChanger: true, size: 'small' }}
          />
        </div>
      </Card>

      <Drawer
        title='达标候选人'
        width={760}
        open={!!detailTask}
        onClose={() => setDetailTask(null)}
        destroyOnHidden
      >
        <Descriptions
          size='small'
          column={2}
          className='mb-3'
          items={[
            { key: 'job', label: '岗位', children: detail?.jobName || detailTask?.jobName || '—' },
            { key: 'owner', label: '负责人', children: detailTask?.ownerName || '—' },
            { key: 'month', label: '核算月', children: detail?.settleMonth || month.format('YYYY-MM') },
            {
              key: 'reason',
              label: '完成方式',
              children: (
                <Tag color={doneReasonColor(detail?.doneReason ?? detailTask?.doneReason)}>
                  {doneReasonLabel(detail?.doneReason ?? detailTask?.doneReason, detailTask?.priorityCode)}
                </Tag>
              ),
            },
            {
              key: 'progress',
              label: '命中 / 门槛',
              children: detail
                ? `${detail.hitCount ?? 0} / ${detail.target ?? 0}${detail.doneReason === 'QUALIFIED_RESUME' ? ' 份' : ' 人'}`
                : '—',
            },
          ]}
        />
        <Table
          rowKey='applicationId'
          size='small'
          loading={detailLoading}
          dataSource={detail?.items ?? []}
          columns={candidateColumns}
          pagination={false}
          scroll={{ x: 'max-content' }}
          locale={{ emptyText: '核算月内暂无命中候选人' }}
        />
      </Drawer>
    </div>
  );
});

export default AssessmentPage;
