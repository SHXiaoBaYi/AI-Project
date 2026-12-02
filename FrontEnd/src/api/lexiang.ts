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
