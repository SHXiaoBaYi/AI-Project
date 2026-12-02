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

export type LexiangKbNode = {
  id: string;
  name: string;
  entryType?: string;
  hasChildren?: boolean;
  rootEntryId?: string;
};

export type LexiangKbContent = {
  id: string;
  name: string;
  entryType?: string;
  text?: string;
  truncated?: boolean;
};

export type LexiangKbSummary = {
  summary: string;
  documentNames?: string[];
};

const kbSilent = { silent: true, timeout: 30000 };

export function listLexiangTeamsApi() {
  return request.get<unknown, LexiangKbNode[]>('/system/lexiang/kb/teams', kbSilent);
}

export function listLexiangSpacesApi(teamId: string) {
  return request.get<unknown, LexiangKbNode[]>('/system/lexiang/kb/spaces', { ...kbSilent, params: { teamId } });
}

export function listLexiangEntriesApi(spaceId: string, parentId?: string) {
  return request.get<unknown, LexiangKbNode[]>('/system/lexiang/kb/entries', {
    ...kbSilent,
    params: { spaceId, parentId: parentId || undefined },
  });
}

export function getLexiangEntryContentApi(entryId: string) {
  return request.get<unknown, LexiangKbContent>(`/system/lexiang/kb/entries/${entryId}/content`, kbSilent);
}

export function summarizeLexiangEntriesApi(entryIds: string[]) {
  return request.post<unknown, LexiangKbSummary>(
    '/system/lexiang/kb/summarize',
    { entryIds },
    {
      silent: true,
      timeout: 120000,
    },
  );
}
