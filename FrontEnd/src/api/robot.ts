import request from './request';
import type { PageResult } from '@/types/api';

export type RobotIntent = {
  id: number;
  intentCode: string;
  intentName: string;
  enabled: number;
  sampleUtterances?: string;
  handlerBean?: string;
  allowGroup?: number;
  allowDm?: number;
  sortOrder?: number;
  remark?: string;
};

export type LinkMonitor = {
  id: number;
  url: string;
  name?: string;
  remark?: string;
  scopeType?: string;
  source?: string;
  openConversationId?: string;
  conversationType?: string;
  groupTitle?: string;
  status: string;
  intervalSec?: number;
  lastCheckAt?: string;
  lastOk?: number;
  lastStatusCode?: number;
  lastError?: string;
  lastAlertAt?: string;
  createBy?: string;
  createTime?: string;
};

export type LinkMonitorFillContext = {
  sessionKey: string;
  state: string;
  draftUrls: string[];
  draftCount: number;
};

export type LinkMonitorFillSubmitResult = {
  message?: string;
  committed?: number;
  draftCount?: number;
  draftUrls?: string[];
  okUrls?: string[];
  fail?: string[];
  alertGroupHint?: string;
};

export function listRobotIntentsApi() {
  return request.get<unknown, RobotIntent[]>('/robot/intents');
}

export function updateRobotIntentApi(
  id: number,
  data: Partial<{
    intentName: string;
    enabled: number;
    sampleUtterances: string;
    allowGroup: number;
    allowDm: number;
    remark: string;
  }>,
) {
  return request.put(`/robot/intents/${id}`, data);
}

export function listRobotSessionsApi(params: { pageNum?: number; pageSize?: number; state?: string }) {
  return request.get<unknown, PageResult<Record<string, unknown>>>('/robot/sessions', { params });
}

export function endRobotSessionApi(id: number) {
  return request.post(`/robot/sessions/${id}/end`);
}

export function listRobotMessagesApi(params: { pageNum?: number; pageSize?: number; intentCode?: string }) {
  return request.get<unknown, PageResult<Record<string, unknown>>>('/robot/messages', { params });
}

export function listLinkMonitorsApi(params: {
  pageNum?: number;
  pageSize?: number;
  status?: string;
  keyword?: string;
}) {
  return request.get<unknown, PageResult<LinkMonitor>>('/robot/link-monitors', { params });
}

export function addLinkMonitorApi(data: { url: string; name?: string; remark?: string }) {
  return request.post<unknown, { id: number }>('/robot/link-monitors', data);
}

export function updateLinkMonitorApi(
  id: number,
  data: Partial<{ name: string; remark: string; intervalSec: number; timeoutMs: number; status: string }>,
) {
  return request.put(`/robot/link-monitors/${id}`, data);
}

export function deleteLinkMonitorApi(id: number) {
  return request.delete(`/robot/link-monitors/${id}`);
}

export function probeLinkMonitorApi(id: number) {
  return request.post<
    unknown,
    {
      ok: boolean;
      error?: string;
      alerted?: boolean;
      inconclusive?: boolean;
    }
  >(`/robot/link-monitors/${id}/probe`);
}

export function listLinkMonitorChecksApi(id: number) {
  return request.get<unknown, Record<string, unknown>[]>(`/robot/link-monitors/${id}/checks`);
}

export function listLinkMonitorAlertsApi(id: number) {
  return request.get<unknown, Record<string, unknown>[]>(`/robot/link-monitors/${id}/alerts`);
}

export type LinkMonitorProbeCookie = {
  configured: boolean;
  enabled: boolean;
  cookieHeader: string;
  hostSuffixes: string;
  remark?: string;
  updateBy?: string;
  updateTime?: string;
  cookiePreview?: string;
};

export function getLinkMonitorProbeCookieApi() {
  return request.get<unknown, LinkMonitorProbeCookie>('/robot/link-monitor/probe-cookie');
}

export function saveLinkMonitorProbeCookieApi(data: {
  cookieHeader?: string;
  hostSuffixes?: string;
  enabled?: boolean;
  remark?: string;
}) {
  return request.put<unknown, LinkMonitorProbeCookie>('/robot/link-monitor/probe-cookie', data);
}

export function clearLinkMonitorProbeCookieApi() {
  return request.delete<unknown, LinkMonitorProbeCookie>('/robot/link-monitor/probe-cookie');
}

export function getLinkMonitorFillContextApi(ticket: string) {
  return request.get<unknown, LinkMonitorFillContext>('/robot/link-monitor/fill/context', {
    params: { ticket },
  });
}

export function submitLinkMonitorFillApi(data: {
  ticket: string;
  urlsText?: string;
  action: 'append' | 'commit' | 'cancel';
}) {
  return request.post<unknown, LinkMonitorFillSubmitResult>('/robot/link-monitor/fill/submit', data);
}

export type RobotOrderImportRule = {
  id: number;
  ruleName?: string;
  groupTitleKeyword?: string;
  collectTime?: string;
  enabled?: number;
  unifyChangeEnabled?: number;
  resultHint?: string;
  sortOrder?: number;
  lastRunAt?: string;
  lastRunMsg?: string;
  periods?: RobotOrderTradePeriod[];
};

export type RobotOrderTradePeriod = {
  id: number;
  ruleId?: number;
  periodCode?: string;
  startTime?: string;
  endTime?: string;
  enabled?: number;
  sortOrder?: number;
};

export type RobotOrderImportSettings = {
  resultHint?: string;
  rules?: RobotOrderImportRule[];
  periods?: RobotOrderTradePeriod[];
};

export type RobotOrderTradePeriodSave = {
  periodCode: string;
  startTime: string;
  endTime: string;
  enabled: number;
  sortOrder?: number;
  ruleId: number;
};

export type RobotOrderImportRuleSave = {
  ruleName?: string;
  groupTitleKeyword: string;
  collectTime: string;
  enabled: number;
  unifyChangeEnabled: number;
  sortOrder?: number;
  resultHint?: string;
};

export function getRobotOrderImportConfigApi() {
  return request.get<unknown, RobotOrderImportSettings>('/robot/order-import-config');
}

export function saveRobotOrderImportHintApi(resultHint: string) {
  return request.put('/robot/order-import-config/hint', { resultHint });
}

export function listRobotOrderImportRulesApi() {
  return request.get<unknown, RobotOrderImportRule[]>('/robot/order-import-rules');
}

export function createRobotOrderImportRuleApi(data: RobotOrderImportRuleSave) {
  return request.post<unknown, { id: number }>('/robot/order-import-rules', data);
}

export function updateRobotOrderImportRuleApi(id: number, data: RobotOrderImportRuleSave) {
  return request.put(`/robot/order-import-rules/${id}`, data);
}

export function deleteRobotOrderImportRuleApi(id: number) {
  return request.delete(`/robot/order-import-rules/${id}`);
}

export function createRobotOrderTradePeriodApi(data: RobotOrderTradePeriodSave) {
  return request.post<unknown, { id: number }>('/robot/order-trade-periods', data);
}

export function updateRobotOrderTradePeriodApi(id: number, data: RobotOrderTradePeriodSave) {
  return request.put(`/robot/order-trade-periods/${id}`, data);
}

export function deleteRobotOrderTradePeriodApi(id: number) {
  return request.delete(`/robot/order-trade-periods/${id}`);
}

export type RobotOrderTesterPurge = {
  accountCount?: number;
  deletedRows?: number;
  message?: string;
};

export function purgeRobotOrderTesterDataApi() {
  return request.post<unknown, RobotOrderTesterPurge>('/robot/order-import-config/purge-tester-data');
}

export type RobotOrderCollected = {
  id: number;
  agentCode?: string;
  agentName?: string;
  chatName?: string;
  chatPlace?: string;
  senderName?: string;
  senderMobile?: string;
  receiverName?: string;
  receiverMobile?: string;
  address?: string;
  productName?: string;
  quantity?: number;
  salesperson?: string;
  memberName?: string;
  memberMobile?: string;
  remark?: string;
  bizDate?: string;
  periodCode?: string;
  staffId?: string;
  addon?: boolean;
  content?: string;
  createTime?: string;
};

export type RobotOrderCollectedPurge = {
  lineCount?: number;
  batchCount?: number;
  rawCount?: number;
  message?: string;
};

export function listRobotOrderCollectedApi(params: {
  pageNum?: number;
  pageSize?: number;
  agentCode?: string;
  keyword?: string;
  openConversationId?: string;
  addon?: string;
}) {
  return request.get<unknown, PageResult<RobotOrderCollected>>('/robot/order-collected', { params });
}

export function purgeEmptyRobotOrderCollectedApi() {
  return request.post<unknown, RobotOrderCollectedPurge>('/robot/order-collected/purge-empty');
}

export function deleteRobotOrderCollectedApi(id: number) {
  return request.delete(`/robot/order-collected/${id}`);
}

export function updateRobotOrderCollectedApi(
  id: number,
  data: {
    senderName?: string;
    senderMobile?: string;
    receiverName?: string;
    receiverMobile?: string;
    address?: string;
    productName?: string;
    quantity?: number;
    salesperson?: string;
    memberName?: string;
    memberMobile?: string;
    remark?: string;
    collectedAt?: string;
    collectorName?: string;
  },
) {
  return request.put(`/robot/order-collected/${id}`, data);
}

export type RobotOrderCollectGroup = {
  openConversationId: string;
  title?: string;
};

export type RobotOrderManualCollect = {
  lineCount?: number;
  message?: string;
};

export function listRobotOrderCollectGroupsApi() {
  return request.get<unknown, RobotOrderCollectGroup[]>('/robot/order-collected/groups');
}

export function manualCollectRobotOrderApi(data: {
  openConversationId: string;
  content: string;
  collectedAt?: string;
  collectorName?: string;
}) {
  return request.post<unknown, RobotOrderManualCollect>('/robot/order-collected/manual', data);
}

export function manualCollectRobotOrderImageApi(
  openConversationId: string,
  file: File,
  content?: string,
  collectedAt?: string,
  collectorName?: string,
) {
  const formData = new FormData();
  formData.append('openConversationId', openConversationId);
  formData.append('file', file);
  if (content && content.trim()) {
    formData.append('content', content.trim());
  }
  if (collectedAt) {
    formData.append('collectedAt', collectedAt);
  }
  if (collectorName && collectorName.trim()) {
    formData.append('collectorName', collectorName.trim());
  }
  return request.post<unknown, RobotOrderManualCollect>('/robot/order-collected/manual-image', formData, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 120000,
  });
}

export type RobotOrderDebaoLookup = {
  orderNo?: string;
  found?: boolean;
  elapsedMs?: number;
  error?: string;
  filterSummary?: string;
  reply?: string;
};

export function lookupRobotDebaoOrderApi(orderNo: string) {
  return request.post<unknown, RobotOrderDebaoLookup>(
    '/robot/order-import-config/debao-order',
    { orderNo },
    { timeout: 0 },
  );
}
