import request from './request';

export type LexiangTokenState = 'NONE' | 'VALID' | 'EXPIRING' | 'EXPIRED' | string;

export type LexiangAppVO = {
  appKey: string;
  appSecretMasked?: string;
  hasAppSecret?: boolean;
  enabled: number;
  tokenUrl?: string;
  tokenState?: LexiangTokenState;
  tokenType?: string;
  expireAt?: string;
  obtainedAt?: string;
  windowFetchCount?: number;
  rateLimit?: number;
  rateWindowSeconds?: number;
  refreshAheadSeconds?: number;
};

export type LexiangAppDTO = {
  appKey: string;
  appSecret?: string;
  enabled: number;
};

export type LexiangProbeVO = {
  tokenType?: string;
  expiresIn?: number;
  expireAt?: string;
  /** 与已保存凭证一致时才会写入全站缓存 */
  cached?: boolean;
};

export function getLexiangAppApi() {
  return request.get<unknown, LexiangAppVO>('/system/lexiang');
}

export function saveLexiangAppApi(data: LexiangAppDTO) {
  return request.put('/system/lexiang', data);
}

export function testLexiangAppApi(data: LexiangAppDTO) {
  return request.post<unknown, LexiangProbeVO>('/system/lexiang/test', data);
}

export type LexiangUserBind = {
  userId: number;
  username?: string;
  nickname?: string;
  staffId?: string;
  staffName?: string;
};

export type LexiangCaller = LexiangUserBind & {
  bound?: boolean;
};

export type LexiangKbHit = {
  title: string;
  content?: string;
  url?: string;
  fileType?: string;
  entryId?: string;
};

export type LexiangKbContent = {
  id: string;
  name: string;
  entryType?: string;
  text?: string;
  truncated?: boolean;
  openUrl?: string;
  downloadUrl?: string;
  image?: boolean;
};

export type LexiangKbSummary = {
  summary: string;
  documentNames?: string[];
};

const kbSilent = { silent: true, timeout: 30000 };

export function bindLexiangUserApi(data: { userId: number; staffId?: string }) {
  return request.put('/system/lexiang/users', data);
}

export function getLexiangCallerApi() {
  return request.get<unknown, LexiangCaller>('/system/lexiang/kb/me', kbSilent);
}

export function listMyLexiangKnowledgeApi() {
  return request.get<unknown, LexiangKbHit[]>('/system/lexiang/kb/mine', kbSilent);
}

export function getLexiangEntryContentApi(entryId: string) {
  return request.get<unknown, LexiangKbContent>(`/system/lexiang/kb/entries/${entryId}/content`, {
    silent: true,
    timeout: 180000,
  });
}

export function summarizeLexiangHitsApi(
  items: { title: string; content?: string; entryId?: string }[],
  provider: 'deepseek' | 'tongyi' = 'deepseek',
) {
  return request.post<unknown, LexiangKbSummary>(
    '/system/lexiang/kb/summarize',
    { items, provider },
    { silent: true, timeout: 180000 },
  );
}
