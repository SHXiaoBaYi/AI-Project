import request from './request';

export type DebaoEnv = 'test' | 'prod';

export type DebaoAppVO = {
  clientId: string;
  clientSecretMasked?: string;
  hasClientSecret?: boolean;
  randomNumber?: string;
  gatewayEnv?: string;
  enabled?: number;
};

export type DebaoAppDTO = {
  clientId: string;
  clientSecret?: string;
  randomNumber?: string;
  gatewayEnv?: DebaoEnv;
  enabled: number;
};

export function getDebaoAppApi() {
  return request.get<unknown, DebaoAppVO>('/system/debao');
}

export function saveDebaoAppApi(data: DebaoAppDTO) {
  return request.put('/system/debao', data);
}

export type DebaoTestDTO = {
  env?: DebaoEnv;
  clientId?: string;
  clientSecret?: string;
  partnerId?: string;
  method?: string;
  bizParams?: Record<string, unknown>;
};

export type DebaoTestVO = {
  success: boolean;
  gateway?: string;
  method?: string;
  sign?: string;
  requestUrl?: string;
  requestBody?: string;
  responseBody?: string;
  httpStatus?: number;
  elapsedMs?: number;
  commonParams?: Record<string, string>;
  error?: string;
};

/** 企业得宝(7debao) POP 网关连接测试；凭证留空时后端回退到已保存配置 */
export function testDebaoConnectionApi(data: DebaoTestDTO) {
  return request.post<unknown, DebaoTestVO>('/online-kf/debao/test', data, {
    silent: true,
    timeout: 30000,
  });
}

/** 配置页用的测试入口（需要 system:debao:edit 权限） */
export function testDebaoAppApi(data: DebaoTestDTO) {
  return request.post<unknown, DebaoTestVO>('/system/debao/test', data, {
    silent: true,
    timeout: 30000,
  });
}

export type DebaoTraceDTO = {
  mobile: string;
  beginDate?: string;
  endDate?: string;
  timeType?: string;
  shopId?: number;
  onlyDelivered?: boolean;
};

export type DebaoTraceRouteNode = {
  acceptTime?: string;
  acceptAddress?: string;
  remark?: string;
  parcelType?: string;
};

export type DebaoTraceOrder = {
  orderNo?: string;
  tradeNo?: string;
  orderStatus?: string;
  deliveryDate?: string;
  receiverName?: string;
  receiverMobile?: string;
  receiverRegion?: string;
  warehouseName?: string;
  logisticsNo?: string;
  systemLogisticsCompanyCode?: string;
  parcelType?: string;
  exceptionType?: string;
  traces: DebaoTraceRouteNode[];
  error?: string;
};

export type DebaoTraceVO = {
  mobile?: string;
  beginDate?: string;
  endDate?: string;
  timeType?: string;
  scannedOrders?: number;
  matchedOrders?: number;
  tracedWaybills?: number;
  orders: DebaoTraceOrder[];
  error?: string;
  elapsedMs?: number;
};

/** 按手机号查订单物流轨迹（订单过滤 + 路由轨迹组合查询，耗时较长） */
export function traceDebaoByMobileApi(data: DebaoTraceDTO) {
  return request.post<unknown, DebaoTraceVO>('/online-kf/debao/trace', data, {
    silent: true,
    timeout: 120000,
  });
}
