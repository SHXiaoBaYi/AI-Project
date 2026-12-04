import request from '@/api/request';
import { getToken } from '@/utils/auth';
import { withBase } from '@/utils/basePath';

export interface HrBoardQuery {
  startDate?: string;
  endDate?: string;
  deptId?: number;
  locationCode?: string;
  workAddressId?: number;
  channelCode?: string;
  requisitionId?: number;
  ownerUserId?: number;
  ownerUserIds?: number[];
  priority?: number;
  status?: string;
  jobName?: string;
  jobCategory?: string;
  cycleJob?: string;
  targetText?: string;
  candidateName?: string;
  /** 候选人手机号，全匹配 */
  phone?: string;
  stageCode?: string;
  submitterName?: string;
  submitterUserId?: number;
  drillKind?: 'STAGE' | 'HC' | 'INTERVIEW' | 'INTERVIEWER' | 'FAIL_REASON' | 'VOLUME' | 'PROGRESS';
  /** 漏斗下钻：STOCK=存量（默认） PERIOD=区间到达 */
  funnelMode?: 'STOCK' | 'PERIOD';
  hcMetric?: 'DEMAND' | 'ARRIVED' | 'GAP' | 'CLOSED' | 'FROZEN' | 'RATE';
  interviewMetric?:
    | 'PENDING_INVITE'
    | 'INVITED'
    | 'SHOW_UP'
    | 'ROUND1'
    | 'RETEST'
    | 'FINAL'
    | 'ROUND1_PASS'
    | 'RETEST_PASS'
    | 'FINAL_PASS'
    | 'NO_SHOW';
  failReason?: string;
  axis?: string;
  roundNo?: number;
  interviewerUserId?: number;
  grain?: 'day' | 'week' | 'month' | 'year';
  /** true 只看已挂岗且阶段未结束的投递 */
  pipelineOnly?: boolean;
}

export interface HrFunnelNode {
  stageCode: string;
  stageName: string;
  uncollected?: boolean;
  count: number;
  conversion?: number | null;
  conversionLabel?: string | null;
  mom?: number | null;
  yoy?: number | null;
}

export interface HrChartPoint {
  axis: string;
  series: string;
  seriesKey?: string;
  value: number;
  drillable?: boolean;
}

export interface HrProgressRow {
  id: number;
  jobName: string;
  headcount: number;
  targetText?: string;
  targetDate?: string | null;
  arrived: number;
  gap: number;
  progressStatus: string;
  priority?: number | null;
  priorityLabel?: string;
  status?: string;
  receivedDate?: string;
  onboardDate?: string | null;
  warning?: boolean;
  ownerName?: string;
  location?: string;
}

export interface HrInterviewStats {
  pendingInvite: number;
  invited: number;
  showUp: number;
  round1: number;
  retest: number;
  finalRound: number;
  round1PassRate?: number | null;
  retestPassRate?: number | null;
  finalPassRate?: number | null;
  noShow: number;
  noShowRate?: number | null;
}

export interface HrBoard {
  funnel: HrFunnelNode[];
  /** 区间漏斗：期内首次到达各层人数 */
  periodFunnel?: HrFunnelNode[];
  pendingInterview?: HrFunnelNode[];
  cycleJob?: string | null;
  jobCycle: HrChartPoint[];
  stageCycle: HrChartPoint[];
  hc: {
    demand: number;
    arrived: number;
    gap: number;
    closed: number;
    frozen: number;
    completionRate?: number | null;
    rows: HrProgressRow[];
  };
  interviewStats: HrInterviewStats;
  interviewerPass: HrChartPoint[];
  failReasons: { name: string; value: number; key?: string }[];
  interviewVolume: HrChartPoint[];
}

export interface HrDrillRow {
  applicationId: number;
  requisitionId?: number;
  candidateName: string;
  jobName?: string;
  channel?: string;
  stageName?: string;
  submitter?: string;
  submittedAt?: string;
  interviewer?: string;
  interviewAt?: string;
  ownerName?: string;
  priorityLabel?: string;
  funnelStage?: string;
  reachedAt?: string;
}

export interface HrInterviewRecordRow {
  recordId: number;
  applicationId: number;
  candidateName: string;
  jobName?: string;
  roundNo?: number;
  roundName?: string;
  conclusion?: string;
  failReason?: string;
  comment?: string;
  interviewedAt?: string;
  interviewerUserId?: number;
  interviewerName?: string;
}

export interface HrBoardDrill {
  kind: string;
  candidates: HrDrillRow[];
  requisitions: HrProgressRow[];
  interviews: HrInterviewRecordRow[];
}

export function getHrBoardApi(data: HrBoardQuery) {
  return request.post<unknown, HrBoard>('/hr/board', data);
}

export function getHrBoardJobsApi() {
  return request.get<unknown, string[]>('/hr/board/jobs');
}

export interface HrJobDetailRow {
  id: number;
  jobName?: string;
  status?: string;
  statusLabel?: string;
  location?: string;
  locationCode?: string;
  deptName?: string;
  ownerName?: string;
  priority?: number;
  priorityLabel?: string;
  targetText?: string;
  headcount?: number;
  receivedDate?: string;
  recruitingDays?: number;
  dayProgress?: string;
  weekProgress?: string;
}

/** 岗位实时明细（日/周进展，不分页） */
export function getHrJobDetailsApi(data: HrBoardQuery = {}) {
  return request.post<unknown, HrJobDetailRow[]>('/hr/board/job-details', data);
}

export interface HrPanelQuery {
  panelStatus?: string;
  deptId?: number;
  jobName?: string;
  ownerUserId?: number;
  ownerUserIds?: number[];
  jobPriorityCode?: string;
  workAddressId?: number;
  /** YYYY-MM-DD */
  startDate?: string;
  /** YYYY-MM-DD */
  endDate?: string;
  grain?: 'day' | 'week' | 'month' | 'year';
  pageNum?: number;
  pageSize?: number;
}

export interface HrPanelStats {
  openJobCount?: number;
  bgCheckCount?: number;
  pendingOnboardCount?: number;
  todayScreenCount?: number;
  todayPhoneCount?: number;
  todayInviteCount?: number;
  todayInterviewCount?: number;
  todayInterviewPassCount?: number;
}

export interface HrPanelJobRow {
  id: number;
  panelStatus?: string;
  panelStatusLabel?: string;
  deptName?: string;
  jobName?: string;
  /** HC 需求人数 */
  headcount?: number;
  ownerName?: string;
  jobPriorityCode?: string;
  jobPriorityLabel?: string;
  /** 岗位为 P1 且本月已配置任务要求时的展示，如「P1 3份合格简历」 */
  monthTaskLabel?: string;
  workLocation?: string;
  receivedDate?: string;
  deadlineDate?: string;
  recruitingDays?: number;
  progressSummary?: string;
}

export interface HrPanelResult {
  stats?: HrPanelStats;
  total?: number;
  rows?: HrPanelJobRow[];
}

export type HrPanelMetric =
  | 'OPEN_JOB'
  | 'BG_CHECK'
  | 'PENDING_ONBOARD'
  | 'TODAY_SCREEN'
  | 'TODAY_PHONE'
  | 'TODAY_INVITE'
  | 'TODAY_INTERVIEW'
  | 'TODAY_INTERVIEW_PASS';

export interface HrPanelPersonRow {
  applicationId: number;
  candidateName?: string;
  displayName?: string;
  pending?: boolean;
  basicInfo?: string;
  candidateNo?: string;
  currentTitle?: string;
  currentCompany?: string;
  recommendedAt?: string;
  remainingHours?: number | null;
  referrerName?: string;
  resumeName?: string;
  aiScore?: number | null;
  aiCount?: number | null;
  jobName?: string;
  deptName?: string;
  ownerName?: string;
  stageName?: string;
  occurredAt?: string;
  resultLabel?: string;
}

export interface HrPanelDetailQuery extends HrPanelQuery {
  metric: HrPanelMetric;
}

export interface HrPanelDetailResult {
  metric?: string;
  title?: string;
  kind?: 'JOB' | 'PERSON' | string;
  total?: number;
  jobs?: HrPanelJobRow[];
  people?: HrPanelPersonRow[];
}

export function getHrPanelApi(data: HrPanelQuery = {}) {
  return request.post<unknown, HrPanelResult>('/hr/panel', data);
}

export function getHrPanelDetailApi(data: HrPanelDetailQuery) {
  return request.post<unknown, HrPanelDetailResult>('/hr/panel/detail', data);
}

export function updateHrPanelDeadlineApi(data: { requisitionId: number; deadlineDate?: string | null }) {
  return request.put('/hr/panel/deadline', data);
}

export function getHrDrillApi(data: HrBoardQuery) {
  return request.post<unknown, HrBoardDrill>('/hr/board/drill', data);
}

export function getHrMetricsApi() {
  return request.get<unknown, { name: string; formula: string }[]>('/hr/board/metrics');
}

export function saveHrViewApi(viewName: string, filter: HrBoardQuery) {
  return request.post('/hr/board/view', { viewName, filter, isDefault: false });
}

export function getHrViewsApi() {
  return request.get<unknown, { id: number; viewName: string; filterJson: HrBoardQuery }[]>('/hr/board/view');
}

export function getHrRequisitionsApi(data: HrBoardQuery = {}) {
  return request.post<unknown, Record<string, unknown>[]>('/hr/requisition/list', data);
}

export type HrJobCardStatus = 'PENDING' | 'ACTIVE' | 'CLOSED';

export type HrJobCardQuery = {
  pageNum?: number;
  pageSize?: number;
  deptId?: number;
  jobName?: string;
  ownerUserId?: number;
  ownerUserIds?: number[];
  cardStatus?: HrJobCardStatus;
  priority?: number;
  jobPriorityCode?: string;
  workAddressId?: number;
};

export type HrJobCard = {
  id: number;
  jobName: string;
  salaryRange?: string;
  educationReq?: string;
  experienceReq?: string;
  skillReq?: string;
  resumeRequirement?: string;
  jobSummary?: string;
  receivedDate?: string;
  targetText?: string;
  onboardDate?: string;
  ownerNames?: string;
  ownerUserIds?: number[];
  ownerCount?: number;
  deptId?: number;
  deptName?: string;
  status?: string;
  cardStatus?: HrJobCardStatus;
  cardStatusLabel?: string;
  priority?: number;
  priorityLabel?: string;
  headcount?: number;
  candidateCount?: number;
  pendingCount?: number;
  interviewingCount?: number;
  onboardedCount?: number;
  todayScreenCount?: number;
  todayPhoneCount?: number;
  todayInviteCount?: number;
  todayInterviewCount?: number;
  todayInterviewPassCount?: number;
  bgCheckCount?: number;
  pendingOnboardCount?: number;
  locationCode?: string;
  workLocation?: string;
  jobPriorityCode?: string;
  jobPriorityLabel?: string;
};

export type HrJobCardGroup = {
  deptId?: number;
  deptName: string;
  jobCount: number;
  jobs: HrJobCard[];
};

export type HrJobCardBoard = {
  total?: number;
  rows?: HrJobCard[];
  groups?: HrJobCardGroup[];
};

/** 岗位看板卡片：筛选 + 分页 */
export function getHrJobCardsApi(data: HrJobCardQuery = {}) {
  return request.post<unknown, HrJobCardBoard>('/hr/requisition/cards', data);
}

export type HrJobCandidate = {
  applicationId: number;
  candidateId?: number;
  displayName?: string;
  pending?: boolean;
  gender?: string;
  age?: number | null;
  education?: string;
  basicInfo?: string;
  candidateNo?: string;
  currentTitle?: string;
  currentCompany?: string;
  recommendedAt?: string;
  remainingHours?: number | null;
  referrerName?: string;
  currentStage?: string;
  stageName?: string;
  resumeName?: string;
  aiScore?: number | null;
  aiCount?: number | null;
};

export type HrJobFunnelStatus =
  | 'PENDING'
  | 'INTERVIEWING'
  | 'ONBOARDED'
  | 'TODAY_SCREEN'
  | 'TODAY_PHONE'
  | 'TODAY_INVITE'
  | 'TODAY_INTERVIEW'
  | 'TODAY_INTERVIEW_PASS'
  | 'BG_CHECK'
  | 'PENDING_ONBOARD';

export function getHrJobCandidatesApi(data: {
  requisitionId: number;
  funnelStatus?: HrJobFunnelStatus;
  pageNum?: number;
  pageSize?: number;
}) {
  return request.post<unknown, { total: number; rows: HrJobCandidate[] }>('/hr/requisition/candidates', data);
}

export type HrJobCommPieSlice = {
  name: string;
  key?: string;
  value: number;
};

export type HrJobCommDetail = {
  applicationId: number;
  displayName: string;
  recordType: 'PHONE_FAIL' | 'SCREEN_FAIL' | string;
  recordTypeLabel?: string;
  result?: string;
  reason?: string;
  remark?: string;
  occurredAt?: string;
  currentStage?: string;
  stageName?: string;
  resumeName?: string;
};

export type HrJobCommStats = {
  phoneFailReasons: HrJobCommPieSlice[];
  screenFailReasons: HrJobCommPieSlice[];
  details: HrJobCommDetail[];
};

export function getHrJobCommStatsApi(data: { requisitionId: number }) {
  return request.post<unknown, HrJobCommStats>('/hr/requisition/comm-stats', data);
}

export type HrPipelinePhase = 'SCREEN' | 'PHONE' | 'INTERVIEW' | 'ONBOARD';

export type HrPipelineCandidate = {
  applicationId: number;
  displayName: string;
  phone?: string;
  email?: string;
  currentStage?: string;
  stageName?: string;
  phase?: HrPipelinePhase;
  screenResult?: string;
  phoneResult?: string;
  phoneCalledAt?: string;
  phoneInterviewAt?: string;
  phoneRejectReason?: string;
  resumeName?: string;
  portfolioCount?: number;
  salaryAmount?: number;
  onboardDate?: string;
  submittedAt?: string;
  latestInterviewConclusion?: string;
  latestInterviewerName?: string;
  latestInterviewAt?: string;
};

export type HrPipelineBoard = {
  requisitionId: number;
  jobName?: string;
  deptName?: string;
  phases: {
    phase: HrPipelinePhase;
    phaseLabel: string;
    count: number;
    candidates: HrPipelineCandidate[];
  }[];
};

export type HrPipelineDetail = {
  applicationId: number;
  requisitionId?: number;
  displayName: string;
  phone?: string;
  email?: string;
  jobName?: string;
  currentStage?: string;
  stageName?: string;
  phase?: HrPipelinePhase;
  phaseLabel?: string;
  screenResult?: string;
  screenRejectReason?: string;
  resumeName?: string;
  submittedAt?: string;
  phoneScreen?: {
    calledAt?: string;
    result?: string;
    interviewAt?: string;
    rejectReason?: string;
    remark?: string;
  };
  offer?: { salaryAmount?: number; status?: string; offeredAt?: string };
  onboard?: { onboardDate?: string; probationStatus?: string };
  timeline?: {
    stageCode?: string;
    stageName?: string;
    source?: string;
    eventAt?: string;
    summary?: string;
  }[];
  interviews?: {
    roundNo?: number;
    roundName?: string;
    interviewerName?: string;
    conclusion?: string;
    failReason?: string;
    comment?: string;
    interviewedAt?: string;
  }[];
  documents?: {
    id: number;
    kind?: string;
    fileName?: string;
    createTime?: string;
    downloadable?: boolean;
  }[];
};

export type HrKpiGrain = 'day' | 'week' | 'month' | 'quarter';

export type HrKpiQuery = {
  startDate?: string;
  endDate?: string;
  grain?: HrKpiGrain;
  ownerUserId?: number;
  ownerUserIds?: number[];
  importanceLevel?: number;
  priority?: number;
  difficultyLevel?: number;
};

export type HrKpiChartPoint = {
  axis: string;
  series: string;
  value: number;
};

export type HrKpiRadarPoint = {
  ownerName: string;
  metric: string;
  value: number;
};

export type HrKpiBoard = {
  summary: {
    openJobs?: number;
    onboardedCount?: number;
    onTimeRate?: number | null;
    overdueCount?: number;
    overdueCompletedCount?: number;
    overQuotaCount?: number;
    conversionRate?: number | null;
    avgCycleDays?: number | null;
  };
  owners: {
    ownerUserId?: number;
    ownerName?: string;
    openJobs?: number;
    onboardedCount?: number;
    onTimeRate?: number | null;
    overdueCount?: number;
    overdueCompletedCount?: number;
    overQuotaCount?: number;
    conversionRate?: number | null;
    avgCycleDays?: number | null;
  }[];
  overdueJobs: {
    id: number;
    jobName?: string;
    deptName?: string;
    ownerNames?: string;
    status?: string;
    importanceLabel?: string;
    priorityLabel?: string;
    difficultyLabel?: string;
    headcount?: number;
    arrived?: number;
    receivedDate?: string;
    targetDate?: string;
    onboardDate?: string;
    overdueDays?: number;
    progressStatus?: string;
  }[];
  onboardings: {
    applicationId: number;
    candidateName?: string;
    jobName?: string;
    ownerNames?: string;
    onboardDate?: string;
    cycleDays?: number;
  }[];
  onboardTrend: HrKpiChartPoint[];
  conversionFunnel: HrKpiChartPoint[];
  stageCycle: HrKpiChartPoint[];
  ownerRadar: HrKpiRadarPoint[];
  gradeDistribution: HrKpiChartPoint[];
};

export function getHrKpiBoardApi(data: HrKpiQuery = {}) {
  return request.post<unknown, HrKpiBoard>('/hr/kpi/board', data);
}

export type HrKpiAssessmentQuery = {
  settleMonth?: string;
  ownerUserIds?: number[];
  status?: string;
};

export type HrKpiAssessment = {
  settleMonth?: string;
  /** 基准分，默认 30 */
  baseScore?: number;
  /** 来自考核计分规则 p0Score（每 HC 记分） */
  weightP0?: number;
  /** 来自考核计分规则 p1Score（每达标一次记分） */
  weightP1?: number;
  /** P0：入职几人记一次 */
  p0OnboardCount?: number;
  /** P1：合格简历份数门槛 */
  p1QualifiedResumeCount?: number;
  /** P1：入职人数门槛 */
  p1OnboardCount?: number;
  scoreRuleHint?: string;
  overallCompletionRate?: number;
  overallDoneWeight?: number;
  overallTotalWeight?: number;
  /** 整体已得分（各人已得分之和，整数），展示分子 */
  overallScore?: number;
  /** 整体满分=负责人数×基准分，展示分母，如 11 / 180 */
  /** 整体满分=各负责人任务满分之和，与页面卡片分母一致 */
  overallScoreMax?: number;
  /** 参与核算的招聘负责人数 */
  ownerCount?: number;
  owners: {
    ownerUserId: number;
    ownerName?: string;
    dueCount: number;
    doneCount: number;
    openCount: number;
    p0Due: number;
    p0Done: number;
    p1Due: number;
    p1Done: number;
    /** P1 因入职达标次数 */
    p1DoneOnboard?: number;
    /** P1 因合格简历满门槛达标次数 */
    p1DoneResume?: number;
    /** P1 未满门槛的合格简历进度份数 */
    p1ResumePartialCount?: number;
    /** P1 未满门槛简历折算分 */
    p1ResumePartialScore?: number;
    totalWeight?: number;
    doneWeight?: number;
    /** 0~1 */
    completionRate?: number;
    /** 已得分（可含小数），前端展示为 已得分/基准分 */
    score: number;
  }[];
  tasks: {
    id: number;
    requisitionId: number;
    jobName?: string;
    ownerUserId: number;
    ownerName?: string;
    slotNo: number;
    priorityCode?: string;
    publishedAt?: string;
    dueAt?: string;
    originDueAt?: string;
    status: string;
    doneAt?: string;
    doneReason?: string;
    weight?: number;
    earnedWeight?: number;
    score?: number;
  }[];
};

export function getHrKpiAssessmentApi(data: HrKpiAssessmentQuery = {}) {
  return request.post<unknown, HrKpiAssessment>('/hr/kpi/assessment', data);
}

export type HrKpiAssessmentCandidates = {
  requisitionId: number;
  jobName?: string;
  settleMonth?: string;
  doneReason?: string;
  /** 达标门槛（入职人数或合格简历份数） */
  target?: number;
  hitCount?: number;
  items: {
    applicationId: number;
    candidateId?: number;
    candidateName?: string;
    phone?: string;
    currentStage?: string;
    submitterName?: string;
    hitAt?: string;
    /** 凑够门槛、计入达标的那几位 */
    counted?: boolean;
  }[];
};

export function getHrKpiAssessmentCandidatesApi(data: {
  requisitionId: number;
  settleMonth?: string;
  doneReason?: string;
}) {
  return request.post<unknown, HrKpiAssessmentCandidates>('/hr/kpi/assessment/candidates', data);
}

export function updateHrKpiTaskDueApi(id: number, dueAt: string) {
  return request.put(`/hr/kpi/task/${id}/due`, { dueAt });
}

export type HrKpiScoreRule = {
  /** 考核基准分，面板展示为 实得分/基准分 */
  baseScore: number;
  p0OnboardCount: number;
  p0Score: number;
  p1QualifiedResumeCount: number;
  p1OnboardCount: number;
  p1Score: number;
  dueMonths: number;
  updateTime?: string;
};

export function getHrKpiScoreRuleApi() {
  return request.get<unknown, HrKpiScoreRule>('/hr/kpi/score-rule');
}

export function saveHrKpiScoreRuleApi(data: HrKpiScoreRule) {
  return request.put('/hr/kpi/score-rule', data);
}

export function backfillHrKpiAssessmentApi() {
  return request.post<unknown, number>('/hr/kpi/assessment/backfill');
}

export async function downloadHrKpiApi(data: HrKpiQuery = {}, filename = '招聘KPI报表.xlsx') {
  const token = getToken();
  const res = await fetch(withBase('/api/hr/kpi/export'), {
    method: 'POST',
    headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
    body: JSON.stringify(data),
  });
  if (!res.ok) {
    throw new Error('导出失败');
  }
  const blob = await res.blob();
  const objectUrl = window.URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = objectUrl;
  const disposition = res.headers.get('Content-Disposition') || '';
  const matched = /filename\*?=(?:UTF-8''|")?([^";]+)/i.exec(disposition);
  a.download = matched ? decodeURIComponent(matched[1]) : filename;
  a.click();
  window.URL.revokeObjectURL(objectUrl);
}

export function getHrPipelineBoardApi(requisitionId: number) {
  return request.post<unknown, HrPipelineBoard>('/hr/pipeline/board', { requisitionId });
}

export function getHrPipelineDetailApi(applicationId: number) {
  return request.get<unknown, HrPipelineDetail>(`/hr/pipeline/detail/${applicationId}`);
}

export function saveHrPipelineScreenApi(data: {
  applicationId: number;
  result: 'PASS' | 'FAIL';
  rejectReason?: string;
  remark?: string;
}) {
  return request.post<unknown, void>('/hr/pipeline/screen', data);
}

export function saveHrPipelinePhoneApi(data: {
  applicationId: number;
  calledAt: string;
  result: 'PASS' | 'FAIL';
  interviewAt?: string;
  rejectReason?: string;
  remark?: string;
}) {
  return request.post<unknown, void>('/hr/pipeline/phone', data);
}

export function saveHrPipelineOnboardApi(data: {
  applicationId: number;
  subStatus: string;
  salaryAmount?: number;
  onboardDate?: string;
  remark?: string;
}) {
  return request.post<unknown, void>('/hr/pipeline/onboard', data);
}

export function getHrApplicationsApi(data: HrBoardQuery = {}) {
  return request.post<unknown, Record<string, unknown>[]>('/hr/application/list', data);
}

export interface HrTalentPortfolio {
  id: number;
  fileName: string;
}

export interface HrTalentRow {
  candidateId: number;
  displayName: string;
  phone?: string;
  email?: string;
  gender?: string;
  age?: number;
  education?: string;
  basicInfo?: string;
  candidateNo?: string;
  currentTitle?: string;
  currentCompany?: string;
  city?: string;
  workYears?: string;
  expectedSalary?: string;
  skillTags?: string;
  schoolName?: string;
  major?: string;
  schoolTags?: string;
  poolStatus?: string;
  poolStatusName?: string;
  applicationCount?: number;
  activeApplicationId?: number;
  activeRequisitionId?: number;
  activeJobName?: string;
  activeStage?: string;
  activeStageName?: string;
  pending?: boolean;
  remainingHours?: number | null;
  lastContactAt?: string;
  nextFollowAt?: string;
  resumeName?: string;
  aiScore?: number;
  aiCount?: number;
  applicationIds?: number[];
  portfolios?: HrTalentPortfolio[];
}

export interface HrTalentMatch {
  candidateId: number;
  displayName?: string;
  candidateNo?: string;
  phone?: string;
  email?: string;
  currentCompany?: string;
  currentTitle?: string;
  poolStatus?: string;
  poolStatusName?: string;
}

export interface HrTalentProfile {
  talent: HrTalentRow;
  applications: {
    applicationId: number;
    requisitionId?: number;
    jobName?: string;
    channelName?: string;
    stageCode?: string;
    stageName?: string;
    terminal?: boolean;
    submittedAt?: string;
    submitterName?: string;
    resumeName?: string;
  }[];
  notes: { id: number; content?: string; nextFollowAt?: string; operatorName?: string; createTime?: string }[];
  phones: {
    applicationId?: number;
    jobName?: string;
    calledAt?: string;
    result?: string;
    rejectReason?: string;
    remark?: string;
  }[];
  interviews: {
    applicationId?: number;
    jobName?: string;
    roundNo?: number;
    conclusion?: string;
    interviewerName?: string;
    interviewedAt?: string;
    comment?: string;
  }[];
  offers: {
    applicationId?: number;
    jobName?: string;
    status?: string;
    offeredAt?: string;
    salaryAmount?: string;
    rejectReason?: string;
  }[];
}

export function pageHrTalentsApi(data: Record<string, unknown>) {
  return request.post<unknown, { total: number; rows: HrTalentRow[] }>('/hr/talent/page', data);
}

export function matchHrTalentApi(data: { phone?: string; email?: string; excludeCandidateId?: number }) {
  return request.post<unknown, HrTalentMatch[]>('/hr/talent/match', data);
}

export function getHrTalentProfileApi(candidateId: number) {
  return request.get<unknown, HrTalentProfile>(`/hr/talent/${candidateId}`);
}

export function saveHrTalentApi(data: Record<string, unknown> & { editing?: boolean }) {
  return data.editing
    ? request.put<unknown, { candidateId: number; applicationId?: number; merged?: boolean }>('/hr/talent', data)
    : request.post<unknown, { candidateId: number; applicationId?: number; merged?: boolean }>('/hr/talent', data);
}

export function recommendHrTalentApi(data: {
  candidateId: number;
  requisitionId: number;
  channelCode?: string;
  submitterUserId?: number;
  submittedAt?: string;
}) {
  return request.post<unknown, number>('/hr/talent/recommend', data);
}

export function addHrTalentNoteApi(data: { candidateId: number; content: string; nextFollowAt?: string }) {
  return request.post<unknown, void>('/hr/talent/note', data);
}

export function deleteHrTalentApi(id: number) {
  return request.delete(`/hr/talent/${id}`);
}

export function deleteHrTalentBatchApi(ids: number[]) {
  return request.delete('/hr/talent/batch', { data: ids });
}

export interface HrBlacklistRow {
  id: number;
  keyword?: string;
  displayName?: string;
  phone?: string;
  email?: string;
  jobSummary?: string;
  reason?: string;
  remark?: string;
  operatorName?: string;
  blacklistedAt?: string;
}

export interface HrBlacklistLog {
  id: number;
  action?: string;
  actionName?: string;
  displayName?: string;
  phone?: string;
  email?: string;
  reason?: string;
  remark?: string;
  operatorName?: string;
  operatedAt?: string;
}

export function getHrBlacklistApi(keyword?: string) {
  return request.post<unknown, HrBlacklistRow[]>('/hr/blacklist/list', { keyword });
}

export function moveHrBlacklistInApi(data: { applicationIds: number[]; reason: string; remark: string }) {
  return request.post<unknown, void>('/hr/blacklist/in', data);
}

export function moveHrBlacklistOutApi(data: { ids: number[]; reason: string; remark: string }) {
  return request.post<unknown, void>('/hr/blacklist/out', data);
}

export function getHrBlacklistLogsApi(data: {
  keyword?: string;
  action?: string;
  pageNum?: number;
  pageSize?: number;
}) {
  return request.post<unknown, { total: number; rows: HrBlacklistLog[] }>('/hr/blacklist/log/list', data);
}

export function saveHrApplicationApi(data: Record<string, unknown>) {
  return data.id
    ? request.put<unknown, number>('/hr/application', data)
    : request.post<unknown, number>('/hr/application', data);
}

export function adjustHrApplicationStageApi(data: {
  applicationId: number;
  stageCode: string;
  businessAt: string;
  reason: string;
}) {
  return request.post<unknown, void>('/hr/application/stage/adjust', data);
}

export type HrStageAdjustLog = {
  id: number;
  applicationId?: number;
  candidateName?: string;
  jobName?: string;
  fromStage?: string;
  fromStageName?: string;
  toStage?: string;
  toStageName?: string;
  businessAt?: string;
  reason?: string;
  operatorNickname?: string;
  operatorUsername?: string;
  operatedAt?: string;
};

export function listHrStageAdjustLogsApi(data: {
  pageNum?: number;
  pageSize?: number;
  applicationId?: number;
  keyword?: string;
}) {
  return request.post<unknown, { total: number; rows: HrStageAdjustLog[] }>('/hr/application/stage/log/list', data);
}

export function uploadHrResumeApi(applicationId: number, file: File) {
  const formData = new FormData();
  formData.append('file', file);
  return request.post<unknown, void>(`/hr/application/${applicationId}/resume`, formData, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 120000,
  });
}

export type HrResumeParsePreview = {
  displayName?: string;
  gender?: string;
  age?: number;
  education?: string;
  currentTitle?: string;
  currentCompany?: string;
  phone?: string;
  email?: string;
  channelCode?: string;
  channelName?: string;
  jobHint?: string;
  cityHint?: string;
  salaryHint?: string;
  yearsHint?: string;
  schoolName?: string;
  major?: string;
  schoolTags?: string;
  city?: string;
  workYears?: string;
  expectedSalary?: string;
  skillTags?: string;
  nameFound?: boolean;
  phoneFound?: boolean;
  emailFound?: boolean;
  parseMode?: string;
  tip?: string;
  fileName?: string;
};

/** 上传前解析简历（AI 优先识别可回填字段） */
export function parseHrResumeApi(file: File) {
  const formData = new FormData();
  formData.append('file', file);
  return request.post<unknown, HrResumeParsePreview>('/hr/application/resume/parse', formData, {
    headers: { 'Content-Type': 'multipart/form-data' },
  });
}

export type HrCandidatePortfolio = {
  id: number;
  candidateId?: number;
  fileName: string;
  fileExt?: string;
  fileSize?: number;
  createTime?: string;
};

export function listHrPortfolioApi(applicationId: number) {
  return request.get<unknown, HrCandidatePortfolio[]>(`/hr/application/${applicationId}/portfolio`);
}

export function uploadHrPortfolioApi(applicationId: number, file: File) {
  const formData = new FormData();
  formData.append('file', file);
  return request.post<unknown, number>(`/hr/application/${applicationId}/portfolio`, formData, {
    headers: { 'Content-Type': 'multipart/form-data' },
  });
}

export function deleteHrPortfolioApi(portfolioId: number) {
  return request.delete(`/hr/application/portfolio/${portfolioId}`);
}

export function downloadHrPortfolioUrl(portfolioId: number) {
  return withBase(`/api/hr/application/portfolio/${portfolioId}/file`);
}

/** 下载作品集附件（带鉴权） */
export async function downloadHrPortfolioApi(portfolioId: number, fileName?: string) {
  const token = getToken();
  const res = await fetch(downloadHrPortfolioUrl(portfolioId), {
    headers: token ? { Authorization: `Bearer ${token}` } : {},
  });
  if (!res.ok) {
    let msg = '作品集下载失败';
    try {
      const body = (await res.json()) as { msg?: string };
      if (body?.msg) msg = body.msg;
    } catch {
      /* 非 JSON */
    }
    throw new Error(msg);
  }
  const blob = await res.blob();
  const objectUrl = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = objectUrl;
  a.download = fileName || `portfolio-${portfolioId}`;
  a.click();
  URL.revokeObjectURL(objectUrl);
}

export function deleteHrApplicationApi(id: number) {
  return request.delete(`/hr/application/${id}`);
}

export function deleteHrApplicationBatchApi(ids: number[]) {
  return request.delete('/hr/application/batch', { data: ids });
}

export function getHrStagesApi() {
  return request.get<
    unknown,
    {
      stageCode?: string;
      stage_code?: string;
      stageName?: string;
      stage_name?: string;
      phase?: string;
      funnelBucket?: string;
      terminal?: number | boolean;
    }[]
  >('/hr/stage/options');
}

export function getHrStageCatalogApi() {
  return request.get<
    unknown,
    {
      stages?: {
        code?: string;
        name?: string;
        sortNo?: number;
        terminal?: boolean;
        phase?: string;
        funnelBucket?: string;
      }[];
      phases?: { code?: string; name?: string; order?: number }[];
      funnel?: {
        code?: string;
        name?: string;
        order?: number;
        conversionLabel?: string;
        memberStageCodes?: string[];
      }[];
      aliases?: Record<string, string>;
    }
  >('/hr/stages/catalog');
}

export function getHrApplicationApi(id: number) {
  return request.get<unknown, Record<string, unknown>>(`/hr/application/${id}`);
}

export function getHrDepartmentsApi() {
  return request.get<unknown, Record<string, unknown>[]>('/hr/department/tree');
}

export function saveHrDepartmentApi(data: {
  id?: number;
  parentId?: number;
  name: string;
  leaderUserId?: number;
  sortOrder?: number;
}) {
  return data.id ? request.put('/hr/department', data) : request.post('/hr/department', data);
}

export function getHrTargetOptionsApi() {
  return request.get<unknown, { id: number; name: string; sort_no?: number; sortNo?: number }[]>('/hr/target/options');
}

export function saveHrTargetApi(data: { id?: number; name: string; sortNo?: number }) {
  return data.id ? request.put('/hr/target', data) : request.post('/hr/target', data);
}

export function deleteHrTargetApi(id: number) {
  return request.delete(`/hr/target/${id}`);
}

export function getHrFailReasonOptionsApi() {
  return request.get<unknown, { id: number; name: string; sort_no?: number; sortNo?: number }[]>(
    '/hr/fail-reason/options',
  );
}

export function saveHrFailReasonApi(data: { id?: number; name: string; sortNo?: number }) {
  return data.id ? request.put('/hr/fail-reason', data) : request.post('/hr/fail-reason', data);
}

export function deleteHrFailReasonApi(id: number) {
  return request.delete(`/hr/fail-reason/${id}`);
}

export type HrDictType = 'WORK_ADDRESS' | 'BG_FAIL' | 'OFFER_UNSENT' | 'UNSUITABLE' | 'JOB_PRIORITY';

export type HrBaseDict = {
  id: number;
  dictType?: string;
  code?: string;
  category?: string;
  name: string;
  sortNo?: number;
  sort_no?: number;
};

export function getHrDictOptionsApi(type: HrDictType) {
  return request.get<unknown, HrBaseDict[]>(`/hr/dict/${type}/options`);
}

export function saveHrDictApi(
  type: HrDictType,
  data: { id?: number; code?: string; category?: string; name: string; sortNo?: number },
) {
  return data.id ? request.put(`/hr/dict/${type}`, data) : request.post(`/hr/dict/${type}`, data);
}

export function deleteHrDictApi(type: HrDictType, id: number) {
  return request.delete(`/hr/dict/${type}/${id}`);
}

export function getHrUsersApi(scope?: 'owner' | 'interviewer') {
  return request.get<unknown, { userId: number; username: string; nickname: string; dingtalkBound: number }[]>(
    '/hr/user/options',
    { params: scope ? { scope } : undefined },
  );
}

export function saveHrRequisitionApi(data: Record<string, unknown>) {
  return data.id ? request.put('/hr/requisition', data) : request.post('/hr/requisition', data);
}

export function changeHrRequisitionStatusApi(id: number, status: string) {
  return request.post(`/hr/requisition/${id}/status`, { status });
}

export function deleteHrRequisitionApi(id: number) {
  return request.delete(`/hr/requisition/${id}`);
}

export function deleteHrRequisitionBatchApi(ids: number[]) {
  return request.delete('/hr/requisition/batch', { data: ids });
}

export type HrRequisitionLogEntrySource = 'REQUISITION' | 'PANEL';

export type HrRequisitionLog = {
  id: number;
  requisitionId?: number;
  jobName?: string;
  action?: string;
  actionLabel?: string;
  summary?: string;
  entrySource?: HrRequisitionLogEntrySource | string;
  entrySourceLabel?: string;
  beforeJson?: string;
  afterJson?: string;
  operatorUserId?: number;
  operatorUsername?: string;
  operatorNickname?: string;
  operatedAt?: string;
};

export function listHrRequisitionLogsApi(data: {
  pageNum?: number;
  pageSize?: number;
  requisitionId?: number;
  action?: string;
  entrySource?: string;
  keyword?: string;
  createTimeStart?: string;
  createTimeEnd?: string;
}) {
  return request.post<unknown, { total: number; rows: HrRequisitionLog[] }>('/hr/requisition/log/list', data);
}

export type HrRequisitionMonthTask = {
  id?: number;
  requisitionId: number;
  jobName?: string;
  settleMonth: string;
  priorityCode: string;
  achieveMode?: string;
  achieveModeLabel?: string;
  /** 入职人数门槛 */
  targetCount: number;
  /** 合格简历份数门槛（P1，与入职为「或」） */
  resumeTarget?: number;
  score: number;
  remark?: string;
  updateBy?: string;
  updateTime?: string;
};

export function listHrRequisitionMonthTasksApi(requisitionId: number) {
  return request.get<unknown, HrRequisitionMonthTask[]>(`/hr/requisition/${requisitionId}/month-tasks`);
}

export function saveHrRequisitionMonthTaskApi(data: {
  id?: number;
  requisitionId: number;
  settleMonth: string;
  priorityCode: string;
  targetCount: number;
  resumeTarget?: number;
  score: number;
  remark?: string;
  entrySource?: HrRequisitionLogEntrySource;
}) {
  return request.put<unknown, number>('/hr/requisition/month-task', data);
}

export function deleteHrRequisitionMonthTaskApi(id: number, entrySource?: HrRequisitionLogEntrySource) {
  return request.delete(`/hr/requisition/month-task/${id}`, {
    params: entrySource ? { entrySource } : undefined,
  });
}

export function getHrChannelsApi() {
  return request.get<unknown, { channelCode: string; channelName: string }[]>('/hr/channel/options');
}

export function getHrSchoolsApi(data: {
  pageNum?: number;
  pageSize?: number;
  kind?: 'DOMESTIC' | 'QS';
  name?: string;
  region?: string;
  tags?: string;
}) {
  return request.post<
    unknown,
    {
      total: number;
      rows: {
        id: number;
        name: string;
        nameEn?: string;
        code?: string;
        schoolType?: string;
        tags?: string;
        eduLevel?: string;
        region?: string;
        authority?: string;
        qsRank?: string;
        rankNo?: number;
        abbr?: string;
        score?: number;
        intro?: string;
      }[];
    }
  >('/hr/school/list', data);
}

export function createHrInviteApi(data: {
  applicationId: number;
  roundNo: number;
  interviewerUserId?: number;
  interviewerUserIds?: number[];
  ccUserIds?: number[];
  interviewAt: string;
  durationMin?: number;
  location?: string;
  /** 是否创建钉钉日程并上传简历到钉盘写入描述；后端默认已自动创建，助手场景可显式传 true */
  createDingTalkCalendar?: boolean;
  /** 是否发钉钉工作通知；助手场景传 false */
  sendDingTalkWorkNotice?: boolean;
}) {
  return request.post<unknown, { id: number; warning?: string }>('/hr/invite', data);
}

export function cancelHrInviteApi(id: number) {
  return request.post(`/hr/invite/${id}/cancel`);
}

export async function fetchHrResumeApi(id: number) {
  const token = getToken();
  const res = await fetch(withBase(`/api/hr/application/${id}/resume`), {
    headers: { Authorization: `Bearer ${token}` },
    redirect: 'follow',
  });
  const contentType = res.headers.get('content-type') || '';
  const buffer = await res.arrayBuffer();
  // 业务异常常以 HTTP 200 + JSON Result 返回，不能当文件打开
  const looksJson =
    contentType.includes('application/json') ||
    (buffer.byteLength > 0 && buffer.byteLength < 4096 && new TextDecoder().decode(buffer.slice(0, 1)) === '{');
  if (!res.ok || looksJson) {
    let msg = '简历打不开';
    try {
      const body = JSON.parse(new TextDecoder().decode(buffer)) as { msg?: string; code?: number };
      if (body?.msg) msg = body.msg;
    } catch {
      if (!res.ok) msg = `简历打不开（${res.status}）`;
    }
    throw new Error(msg);
  }
  return { blob: new Blob([buffer], { type: contentType || undefined }), contentType };
}

export function listHrInvitesApi(data: Record<string, unknown>) {
  return request.post<unknown, Record<string, unknown>[]>('/hr/invite/list', data);
}

export function updateHrInviteApi(id: number, data: Record<string, unknown>) {
  return request.put<unknown, { id: number; warning?: string }>(`/hr/invite/${id}`, data);
}

/** 为未建日程的邀约补建钉钉日程（简历上传钉盘并写入描述） */
export function createHrInviteCalendarApi(id: number) {
  return request.post(`/hr/invite/${id}/calendar`);
}

export function createHrInviteCalendarBatchApi(ids: number[]) {
  return request.post<unknown, { id?: number; warning?: string; created?: number; unboundInterviewers?: string[] }>(
    '/hr/invite/calendar/batch',
    ids,
  );
}

export function deleteHrInviteApi(id: number) {
  return request.delete<unknown, { id: number; warning?: string }>(`/hr/invite/${id}`);
}

export function deleteHrInviteBatchApi(ids: number[]) {
  return request.delete<unknown, { id: number; warning?: string }>('/hr/invite/batch', { data: ids });
}

export function forwardHrInviteApi(id: number, interviewerUserId: number) {
  return request.post<unknown, { id: number; warning?: string }>(`/hr/invite/${id}/forward`, { interviewerUserId });
}

export function addHrInviteInterviewerApi(id: number, interviewerUserId: number) {
  return request.post<unknown, { id: number; warning?: string }>(`/hr/invite/${id}/interviewer`, { interviewerUserId });
}

export function listHrInterviewRecordsApi(data: Record<string, unknown>) {
  return request.post<unknown, Record<string, unknown>[]>('/hr/interview-record/list', data);
}

export function saveHrInterviewRecordApi(data: Record<string, unknown>) {
  return request.post<unknown, string>('/hr/interview-record', data);
}

export function listHrInterviewReviewsApi(applicationId: number) {
  return request.get<
    unknown,
    {
      id?: number;
      applicationId?: number;
      interviewerUserId?: number;
      inviteId?: number;
      kind: string;
      roundNo: number;
      roundName?: string;
      interviewerName?: string;
      conclusion?: string;
      failReason?: string;
      resumeQualified?: boolean;
      comment?: string;
      interviewedAt?: string;
    }[]
  >(`/hr/application/${applicationId}/reviews`);
}

export function saveHrInterviewVerdictApi(data: {
  applicationId: number;
  roundNo: number;
  conclusion: string;
  failReason?: string;
  comment?: string;
}) {
  return request.post<unknown, string>('/hr/application/verdict', data);
}

export function deleteHrInterviewOwnApi(id: number) {
  return request.delete(`/hr/interview-record/mine/${id}`);
}

export function deleteHrInterviewRecordApi(id: number) {
  return request.delete(`/hr/interview-record/${id}`);
}

export function deleteHrInterviewRecordBatchApi(ids: number[]) {
  return request.delete('/hr/interview-record/batch', { data: ids });
}

export function listMyHrInvitesApi(query?: {
  candidateName?: string;
  jobName?: string;
  reviewed?: boolean;
  startDate?: string;
  endDate?: string;
}) {
  return request.post<unknown, Record<string, unknown>[]>('/hr/invite/mine', query ?? {});
}

export function previewHrDingTalkApi(userId: number) {
  return request.get<unknown, { phone: string; dingtalkUserId: string; unionId: string }>(
    `/hr/dingtalk/preview/${userId}`,
  );
}

export function bindHrDingTalkApi(userId: number) {
  return request.post('/hr/dingtalk/bind', { userId });
}

export function unbindHrDingTalkApi(userId: number) {
  return request.delete(`/hr/dingtalk/${userId}`);
}

export function getHrAiProvidersApi() {
  return request.get<unknown, { provider: string; label: string; model?: string; available: boolean }[]>(
    '/hr/application/ai/providers',
  );
}

export function listHrApplicationAiApi(applicationId: number) {
  return request.get<
    unknown,
    {
      id: number;
      providerName?: string;
      modelName?: string;
      score?: number;
      prosCons?: string;
      interviewAdvice?: string;
      createTime?: string;
    }[]
  >(`/hr/application/${applicationId}/ai`);
}

export function generateHrApplicationAiApi(data: { applicationId: number; provider: string }) {
  return request.post<
    unknown,
    {
      id: number;
      providerName?: string;
      modelName?: string;
      score?: number;
      prosCons?: string;
      interviewAdvice?: string;
      createTime?: string;
    }
  >('/hr/application/ai', data, { timeout: 180000 });
}

export interface HrApplicationImportError {
  rowIndex: number;
  message: string;
}

export interface HrApplicationImportResult {
  success: boolean;
  total: number;
  successCount: number;
  errors: HrApplicationImportError[];
}

export function importHrApplicationsApi(file: File, onProgress?: (percent: number) => void) {
  const formData = new FormData();
  formData.append('file', file);
  return request.post<unknown, HrApplicationImportResult>('/hr/application/import', formData, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 120000,
    onUploadProgress: (event) => {
      if (!event.total) return;
      onProgress?.(Math.min(90, Math.round((event.loaded / event.total) * 90)));
    },
  });
}

export async function downloadHrApplicationTemplateApi() {
  const token = getToken();
  const res = await fetch(withBase('/api/hr/application/import/template'), {
    headers: { Authorization: `Bearer ${token}` },
  });
  if (!res.ok) throw new Error('模板下载失败');
  const blob = await res.blob();
  const objectUrl = window.URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = objectUrl;
  a.download = '候选人导入模板.xlsx';
  document.body.appendChild(a);
  a.click();
  document.body.removeChild(a);
  window.URL.revokeObjectURL(objectUrl);
}

export async function downloadHrDrillApi(data: HrBoardQuery, filename = '招聘明细.xlsx') {
  const token = getToken();
  const res = await fetch(withBase('/api/hr/board/export'), {
    method: 'POST',
    headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
    body: JSON.stringify(data),
  });
  if (!res.ok) {
    throw new Error('导出失败');
  }
  const blob = await res.blob();
  const objectUrl = window.URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = objectUrl;
  const disposition = res.headers.get('Content-Disposition') || '';
  const matched = /filename\*?=(?:UTF-8''|")?([^";]+)/i.exec(disposition);
  a.download = matched ? decodeURIComponent(matched[1]) : filename;
  a.click();
  window.URL.revokeObjectURL(objectUrl);
}
