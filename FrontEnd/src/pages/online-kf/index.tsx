import { useEffect, useMemo, useState } from 'react';
import { useLocation } from 'react-router-dom';
import {
  getDebaoAppApi,
  testDebaoConnectionApi,
  traceDebaoByMobileApi,
  type DebaoAppVO,
  type DebaoEnv,
  type DebaoTestVO,
  type DebaoTraceVO,
} from '@/api/debao';
import {
  getLexiangCallerApi,
  getLexiangEntryContentApi,
  listMyLexiangKnowledgeApi,
  summarizeLexiangHitsApi,
  type LexiangCaller,
  type LexiangKbContent,
  type LexiangKbHit,
} from '@/api/lexiang';

type InboundMessage = {
  at: string;
  origin: string;
  data: string;
};

function formatMessageData(data: unknown) {
  if (typeof data === 'string') return data;
  try {
    return JSON.stringify(data, null, 2);
  } catch {
    return String(data);
  }
}

function errorText(error: unknown) {
  const http = error as { response?: { status?: number; data?: { msg?: string } }; message?: string };
  if (/timeout/i.test(http.message || '')) {
    return '请求超时。请再总结一次。';
  }
  if (http.response?.status === 401) {
    return '请先在本浏览器登录后台，再回到本页。本页免登，读取知识仍使用当前登录人的乐享身份。';
  }
  if (http.response?.status === 502 || http.response?.status === 503) {
    return '后台没有响应。请先重启接到这个页面的后端；本地前端默认把接口转到测试环境，新接口要发到那台机器，或把代理改到本机后端。';
  }
  if (error instanceof Error && error.message && !error.message.startsWith('Request failed')) {
    return error.message;
  }
  return http.response?.data?.msg || http.message || '请求失败';
}

function isParentMessage(event: MessageEvent) {
  if (window.parent === window || event.source !== window.parent) return false;
  const payload = event.data;
  if (payload && typeof payload === 'object' && 'source' in payload) {
    const source = String((payload as { source?: unknown }).source || '');
    if (/react-devtools|webpack|vite|extension/i.test(source)) return false;
  }
  return true;
}

const FILE_LABEL: Record<string, string> = {
  page: '线上文档',
  file: '文件',
  folder: '文件夹',
  video: '视频',
  audio: '音频',
  smartsheet: '智能表格',
  image: '图片',
  pdf: 'PDF',
  doc: 'Word',
  xls: 'Excel',
  ppt: '幻灯片',
  flink: '外链',
  wps: 'WPS',
  txt: '文本',
  md: 'Markdown',
};

const PARCEL_TYPE: Record<string, string> = {
  '1': '已发货未揽件',
  '2': '已发货未中转',
  '3': '已中转未派送',
  '4': '已派送未签收',
  '5': '已派送已签收',
  '6': '异常单',
};

const EXCEPTION_TYPE: Record<string, string> = {
  '0': '正常',
  '1': '揽件超时',
  '2': '中转超时',
  '3': '派送超时',
  '4': '虚假签收',
  '5': '问题件',
  '6': '退件',
};

function callerLabel(caller: LexiangCaller | null) {
  if (!caller) return '';
  const name = caller.nickname || caller.username || '';
  return caller.staffName
    ? `${name}（乐享：${caller.staffName} / ${caller.staffId}）`
    : `${name}（乐享帐号 ${caller.staffId}）`;
}

/** 七鱼侧边栏调试页：展示地址参数，并试读乐享知识、用 DeepSeek 总结选中文档。 */
export default function OnlineKfPage() {
  const location = useLocation();
  const [copied, setCopied] = useState(false);
  const [messages, setMessages] = useState<InboundMessage[]>([]);

  const [kbError, setKbError] = useState('');
  const [kbBusy, setKbBusy] = useState('');
  const [caller, setCaller] = useState<LexiangCaller | null>(null);
  const [hits, setHits] = useState<LexiangKbHit[]>([]);
  const embedded = window.parent !== window;
  const [selectedIndex, setSelectedIndex] = useState<number | null>(null);
  const [content, setContent] = useState<LexiangKbContent | null>(null);
  const [summary, setSummary] = useState('');
  const [tongyiSummary, setTongyiSummary] = useState('');

  // 企业得宝(7debao) POP 连接测试案例
  const [debaoEnv, setDebaoEnv] = useState<DebaoEnv>('test');
  const [debaoClientId, setDebaoClientId] = useState('');
  const [debaoSecret, setDebaoSecret] = useState('');
  const [debaoPartnerId, setDebaoPartnerId] = useState('');
  const [debaoMethod, setDebaoMethod] = useState('');
  const [debaoBiz, setDebaoBiz] = useState('');
  const [debaoBusy, setDebaoBusy] = useState(false);
  const [debaoError, setDebaoError] = useState('');
  const [debaoResult, setDebaoResult] = useState<DebaoTestVO | null>(null);
  const [debaoSaved, setDebaoSaved] = useState<DebaoAppVO | null>(null);

  // 按手机号查订单物流轨迹
  const [traceMobile, setTraceMobile] = useState('');
  const [traceBegin, setTraceBegin] = useState('');
  const [traceEnd, setTraceEnd] = useState('');
  const [traceShopId, setTraceShopId] = useState('');
  const [traceBusy, setTraceBusy] = useState(false);
  const [traceError, setTraceError] = useState('');
  const [traceResult, setTraceResult] = useState<DebaoTraceVO | null>(null);

  useEffect(() => {
    let cancelled = false;
    void (async () => {
      try {
        const savedConfig = await getDebaoAppApi();
        if (!cancelled && savedConfig?.clientId) {
          setDebaoSaved(savedConfig);
          setDebaoClientId((prev) => prev || savedConfig.clientId);
          setDebaoEnv(((savedConfig.gatewayEnv as DebaoEnv) || 'test'));
        }
      } catch {
        // 没登录或没有配置时保持手动输入
      }
    })();
    return () => {
      cancelled = true;
    };
  }, []);

  const href = window.location.href;
  const params = useMemo(() => Array.from(new URLSearchParams(location.search).entries()), [location.search]);

  useEffect(() => {
    if (!embedded) return;
    const onMessage = (event: MessageEvent) => {
      if (!isParentMessage(event)) return;
      const data = formatMessageData(event.data);
      const origin = event.origin || '(空)';
      setMessages((prev) => {
        if (prev.some((item) => item.origin === origin && item.data === data)) return prev;
        return [{ at: new Date().toLocaleTimeString(), origin, data }, ...prev].slice(0, 20);
      });
    };
    window.addEventListener('message', onMessage);
    return () => window.removeEventListener('message', onMessage);
  }, [embedded]);

  const run = async (label: string, action: () => Promise<void>) => {
    setKbBusy(label);
    setKbError('');
    try {
      await action();
    } catch (error) {
      setKbError(errorText(error));
    } finally {
      setKbBusy('');
    }
  };

  const loadMine = () =>
    run('正在读取可见知识…', async () => {
      const list = (await listMyLexiangKnowledgeApi()) ?? [];
      setHits(list);
      setSelectedIndex(null);
      setContent(null);
      setSummary('');
      setTongyiSummary('');
    });

  const runDebaoTest = async () => {
    const hasSaved = !!debaoSaved?.hasClientSecret;
    if (!debaoClientId.trim() && !hasSaved) {
      setDebaoError('请先填写 client_id 和 client_secret，或到「系统管理 → 企得宝开放平台」保存配置。凭证只在本次请求里用来签名，不会保存。');
      return;
    }
    if (!debaoSecret.trim() && !hasSaved) {
      setDebaoError('请填写 client_secret（未保存过配置，留空无法签名）。');
      return;
    }
    setDebaoBusy(true);
    setDebaoError('');
    setDebaoResult(null);
    try {
      let biz: Record<string, unknown> | undefined;
      const bizText = debaoBiz.trim();
      if (bizText) {
        try {
          const parsed: unknown = JSON.parse(bizText);
          if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
            throw new Error('不是 JSON 对象');
          }
          biz = parsed as Record<string, unknown>;
        } catch {
          throw new Error('业务参数需要是 JSON 对象，例如 {"warehouseCode":"WH001"}');
        }
      }
      const result = await testDebaoConnectionApi({
        env: debaoEnv,
        clientId: debaoClientId.trim() || undefined,
        clientSecret: debaoSecret.trim() || undefined,
        partnerId: debaoPartnerId.trim() || undefined,
        method: debaoMethod.trim() || undefined,
        bizParams: biz,
      });
      setDebaoResult(result ?? null);
      if (result && !result.success) {
        setDebaoError(result.error || '网关返回失败，请看下方原始响应。');
      }
    } catch (error) {
      setDebaoError(errorText(error));
    } finally {
      setDebaoBusy(false);
    }
  };

  // datetime-local 的 "2026-12-01T10:00" 转成网关要的 "2026-12-01 10:00:00"
  const toGatewayTime = (value: string) => {
    const text = value.trim();
    if (!text) return undefined;
    return `${text.replace('T', ' ')}${text.length <= 16 ? ':00' : ''}`;
  };

  const runTrace = async () => {
    const mobile = traceMobile.replace(/\D/g, '');
    if (!mobile) {
      setTraceError('请先填写要查询的手机号。');
      return;
    }
    setTraceBusy(true);
    setTraceError('');
    setTraceResult(null);
    try {
      const result = await traceDebaoByMobileApi({
        mobile,
        beginDate: toGatewayTime(traceBegin),
        endDate: toGatewayTime(traceEnd),
        shopId: traceShopId.trim() ? Number(traceShopId.trim()) : undefined,
      });
      setTraceResult(result ?? null);
      if (result?.error) {
        setTraceError(result.error);
      }
    } catch (error) {
      setTraceError(errorText(error));
    } finally {
      setTraceBusy(false);
    }
  };

  useEffect(() => {
    let cancelled = false;
    void (async () => {
      setKbBusy('正在确认乐享身份…');
      setKbError('');
      try {
        const me = (await getLexiangCallerApi()) ?? null;
        if (cancelled) return;
        setCaller(me);
        if (!me?.bound) return;
        setKbBusy('正在读取可见知识…');
        const list = (await listMyLexiangKnowledgeApi()) ?? [];
        if (cancelled) return;
        setHits(list);
      } catch (error) {
        if (!cancelled) setKbError(errorText(error));
      } finally {
        if (!cancelled) setKbBusy('');
      }
    })();
    return () => {
      cancelled = true;
    };
  }, []);

  const choices = hits
    .map((hit, index) => ({ hit, index }))
    .filter(({ hit }) => hit.fileType !== 'folder' && hit.fileType !== 'root');
  const selectedHit = selectedIndex == null ? null : (hits[selectedIndex] ?? null);

  const copyHref = async () => {
    try {
      await navigator.clipboard.writeText(href);
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1500);
    } catch {
      setCopied(false);
    }
  };

  return (
    <div className='min-h-screen bg-slate-100 p-3 text-[13px] leading-relaxed text-slate-800'>
      <h1 className='mb-3 text-base font-semibold'>在线客服接入调试</h1>

      <section className='mb-3 rounded-lg bg-white p-3'>
        <div className='mb-2 font-medium'>我能读到的乐享知识</div>
        <p className='mb-3 text-slate-500'>
          进入页面后列出当前登录人在乐享能读到的知识。从下拉框选一篇，可分别用 DeepSeek 和通义总结，对照两份结果。
        </p>
        {caller?.bound ? (
          <div className='mb-3 flex flex-wrap items-center gap-2 text-xs text-slate-600'>
            <span>当前身份：{callerLabel(caller)}</span>
            <button
              type='button'
              className='rounded border border-slate-200 px-2 py-0.5 disabled:opacity-50'
              disabled={!!kbBusy}
              onClick={() => void loadMine()}
            >
              {kbBusy || '重新读取'}
            </button>
          </div>
        ) : (
          <p className='mb-3 text-amber-700'>
            {caller
              ? '当前账号还没绑定乐享员工帐号。请到「系统管理 → 用户管理」绑定后再读取。'
              : '正在确认当前登录人，或本浏览器尚未登录后台。'}
          </p>
        )}
        {kbError ? <p className='mb-3 break-all text-red-600'>{kbError}</p> : null}
        {caller?.bound && !kbBusy && !kbError && choices.length === 0 ? (
          <p className='mb-3 text-slate-500'>这个乐享帐号当前没有读到可见知识。</p>
        ) : null}
        {choices.length > 0 ? (
          <label className='mb-3 block'>
            <span className='mb-1 block text-xs text-slate-500'>乐享知识（{choices.length}）</span>
            <select
              className='w-full rounded border border-slate-200 bg-white px-2 py-1.5 text-xs'
              value={selectedIndex ?? ''}
              disabled={!!kbBusy}
              onChange={(event) => {
                const next = event.target.value === '' ? null : Number(event.target.value);
                setSelectedIndex(next);
                setContent(null);
                setSummary('');
                setTongyiSummary('');
              }}
            >
              <option value=''>请选择一篇知识</option>
              {choices.map(({ hit, index }) => (
                <option
                  key={`${hit.entryId || hit.url || hit.title}-${index}`}
                  value={index}
                >
                  {`${FILE_LABEL[hit.fileType || ''] || hit.fileType || '知识'} · ${hit.title || '未命名'}`}
                </option>
              ))}
            </select>
          </label>
        ) : null}
        {selectedHit ? (
          <div className='mb-3 flex flex-wrap items-center gap-2 text-xs text-slate-500'>
            {selectedHit.url ? (
              <a
                className='text-slate-700 underline'
                href={selectedHit.url}
                target='_blank'
                rel='noreferrer'
              >
                在乐享打开
              </a>
            ) : null}
            {selectedHit.entryId ? (
              <button
                type='button'
                className='rounded border border-slate-200 px-2 py-0.5 disabled:opacity-50'
                disabled={!!kbBusy}
                onClick={() =>
                  void run('正在读取全文…', async () => {
                    setContent(await getLexiangEntryContentApi(selectedHit.entryId || ''));
                  })
                }
              >
                读取全文
              </button>
            ) : null}
          </div>
        ) : null}
        <div className='flex flex-wrap gap-2'>
          <button
            type='button'
            className='rounded bg-slate-900 px-2 py-1 text-xs text-white disabled:opacity-50'
            disabled={!!kbBusy || !selectedHit}
            onClick={() =>
              void run('DeepSeek 总结中…', async () => {
                if (!selectedHit) return;
                const result = await summarizeLexiangHitsApi(
                  [
                    {
                      title: selectedHit.title,
                      content: selectedHit.content,
                      entryId: selectedHit.entryId,
                    },
                  ],
                  'deepseek',
                );
                setSummary(result?.summary || '');
              })
            }
          >
            用 DeepSeek 总结这篇
          </button>
          <button
            type='button'
            className='rounded bg-sky-700 px-2 py-1 text-xs text-white disabled:opacity-50'
            disabled={!!kbBusy || !selectedHit}
            onClick={() =>
              void run('通义总结中…', async () => {
                if (!selectedHit) return;
                const result = await summarizeLexiangHitsApi(
                  [
                    {
                      title: selectedHit.title,
                      content: selectedHit.content,
                      entryId: selectedHit.entryId,
                    },
                  ],
                  'tongyi',
                );
                setTongyiSummary(result?.summary || '');
              })
            }
          >
            用通义总结这篇
          </button>
        </div>
        {content ? (
          <div className='mt-3'>
            <div className='mb-1 font-medium break-all'>{content.name || content.id}</div>
            <div className='mb-2 flex flex-wrap gap-2 text-xs'>
              {content.openUrl ? (
                <a
                  className='text-slate-700 underline'
                  href={content.openUrl}
                  target='_blank'
                  rel='noreferrer'
                >
                  在乐享打开
                </a>
              ) : null}
              {content.downloadUrl ? (
                <a
                  className='text-slate-700 underline'
                  href={content.downloadUrl}
                  target='_blank'
                  rel='noreferrer'
                >
                  下载原文件
                </a>
              ) : null}
            </div>
            {content.image && content.downloadUrl ? (
              <img
                src={content.downloadUrl}
                alt={content.name || '图片'}
                className='mb-2 max-h-80 max-w-full'
              />
            ) : null}
            {content.truncated ? (
              <p className='mb-1 text-xs text-slate-500'>正文过长，页面只展示前 20000 字。</p>
            ) : null}
            {content.text ? (
              <pre className='max-h-80 overflow-auto rounded bg-slate-50 p-2 text-xs whitespace-pre-wrap'>
                {content.text}
              </pre>
            ) : null}
          </div>
        ) : null}
        {summary ? (
          <div className='mt-3'>
            <div className='mb-1 font-medium'>DeepSeek 总结</div>
            <pre className='max-h-80 overflow-auto rounded bg-slate-50 p-2 text-xs whitespace-pre-wrap'>{summary}</pre>
          </div>
        ) : null}
        {tongyiSummary ? (
          <div className='mt-3'>
            <div className='mb-1 font-medium'>通义总结</div>
            <pre className='max-h-80 overflow-auto rounded bg-slate-50 p-2 text-xs whitespace-pre-wrap'>
              {tongyiSummary}
            </pre>
          </div>
        ) : null}
      </section>

      <section className='mb-3 rounded-lg bg-white p-3'>
        <div className='mb-2 font-medium'>测试连接企业得宝（7debao POP）</div>
        <p className='mb-3 text-slate-500'>
          按开放平台「公共参数」说明发起一次真实调用：公共参数按字母序排列后首尾拼接 client_secret 做 MD5（小写 32 位）得到 sign，
          公共参数拼在 URL 上、业务参数放 body，POST + application/json。默认调 foonsu.erp.warehouse.list 验证连通。
          {debaoSaved?.hasClientSecret
            ? '已读取「系统管理 → 企得宝开放平台」的保存配置，密钥留空即用已保存的。'
            : '尚未保存企得宝配置，请现场填写凭证；也可以先到「系统管理 → 企得宝开放平台」保存。'}
          凭证只用于本次签名，不保存、不写日志。
        </p>
        <div className='mb-3 grid gap-2 md:grid-cols-2'>
          <label className='block'>
            <span className='mb-1 block text-xs text-slate-500'>环境</span>
            <select
              className='w-full rounded border border-slate-200 bg-white px-2 py-1.5 text-xs'
              value={debaoEnv}
              disabled={debaoBusy}
              onChange={(event) => setDebaoEnv(event.target.value as DebaoEnv)}
            >
              <option value='test'>测试环境 apitest.7debao.com</option>
              <option value='prod'>正式环境 api.7debao.com</option>
            </select>
          </label>
          <label className='block'>
            <span className='mb-1 block text-xs text-slate-500'>client_id（必填）</span>
            <input
              className='w-full rounded border border-slate-200 px-2 py-1.5 text-xs'
              value={debaoClientId}
              disabled={debaoBusy}
              placeholder='开放平台分配的 clientId'
              onChange={(event) => setDebaoClientId(event.target.value)}
            />
          </label>
          <label className='block'>
            <span className='mb-1 block text-xs text-slate-500'>client_secret（留空用已保存配置）</span>
            <input
              type='password'
              className='w-full rounded border border-slate-200 px-2 py-1.5 text-xs'
              value={debaoSecret}
              disabled={debaoBusy}
              placeholder={debaoSaved?.hasClientSecret ? `留空用已保存的 ${debaoSaved.clientSecretMasked}` : '开放平台后台分配的 client secret'}
              onChange={(event) => setDebaoSecret(event.target.value)}
            />
          </label>
          <label className='block'>
            <span className='mb-1 block text-xs text-slate-500'>partner_id（留空用默认值）</span>
            <input
              className='w-full rounded border border-slate-200 px-2 py-1.5 text-xs'
              value={debaoPartnerId}
              disabled={debaoBusy}
              placeholder='foonsu-sdk-java-httpdns-20191113'
              onChange={(event) => setDebaoPartnerId(event.target.value)}
            />
          </label>
          <label className='block'>
            <span className='mb-1 block text-xs text-slate-500'>method（留空用默认值）</span>
            <input
              className='w-full rounded border border-slate-200 px-2 py-1.5 text-xs'
              value={debaoMethod}
              disabled={debaoBusy}
              placeholder='foonsu.erp.warehouse.list'
              onChange={(event) => setDebaoMethod(event.target.value)}
            />
          </label>
          <label className='block'>
            <span className='mb-1 block text-xs text-slate-500'>业务参数 JSON（body，可留空）</span>
            <input
              className='w-full rounded border border-slate-200 px-2 py-1.5 text-xs'
              value={debaoBiz}
              disabled={debaoBusy}
              placeholder='{"pageSize":10}'
              onChange={(event) => setDebaoBiz(event.target.value)}
            />
          </label>
        </div>
        <div className='flex flex-wrap items-center gap-2'>
          <button
            type='button'
            className='rounded bg-emerald-700 px-2 py-1 text-xs text-white disabled:opacity-50'
            disabled={debaoBusy}
            onClick={() => void runDebaoTest()}
          >
            {debaoBusy ? '正在请求企业得宝网关…' : '测试连接'}
          </button>
          {debaoResult ? (
            <span className={debaoResult.success ? 'text-emerald-700' : 'text-red-600'}>
              {debaoResult.success
                ? `连通成功 · HTTP ${debaoResult.httpStatus} · ${debaoResult.elapsedMs ?? 0}ms`
                : '连通失败'}
            </span>
          ) : null}
        </div>
        {debaoError ? <p className='mt-2 break-all text-red-600'>{debaoError}</p> : null}
        {debaoResult ? (
          <div className='mt-3 space-y-2'>
            <div>
              <div className='mb-1 text-xs text-slate-500'>实际请求 URL（含签名）</div>
              <pre className='overflow-x-auto rounded bg-slate-50 p-2 text-xs break-all whitespace-pre-wrap'>
                {debaoResult.requestUrl}
              </pre>
            </div>
            <div className='flex flex-wrap gap-2 text-xs text-slate-500'>
              <span>sign：{debaoResult.sign}</span>
              {debaoResult.requestBody ? <span>body：{debaoResult.requestBody}</span> : null}
            </div>
            <div>
              <div className='mb-1 text-xs text-slate-500'>网关原始响应</div>
              <pre className='max-h-80 overflow-auto rounded bg-slate-50 p-2 text-xs whitespace-pre-wrap'>
                {debaoResult.responseBody || '(空)'}
              </pre>
            </div>
          </div>
        ) : null}
      </section>

      <section className='mb-3 rounded-lg bg-white p-3'>
        <div className='mb-2 font-medium'>按手机号查订单物流轨迹</div>
        <p className='mb-3 text-slate-500'>
          企得宝没有直接按手机号查轨迹的接口，这里组合两步：先调 foonsu.erp.orders.list
          在时间窗内分页拉订单（最多扫 1000 条，时间间隔不能超过 31 天），按收件人手机过滤（支持脱敏号通配匹配），
          再对命中订单的运单号（最多 20 个）调 foonsu.erp.routeRecord.list 查路由轨迹。
          时间留空默认查最近 7 天。使用「系统管理 → 企得宝开放平台」保存的凭证。
        </p>
        <div className='mb-3 grid gap-2 md:grid-cols-2'>
          <label className='block'>
            <span className='mb-1 block text-xs text-slate-500'>收件人手机号（必填）</span>
            <input
              className='w-full rounded border border-slate-200 px-2 py-1.5 text-xs'
              value={traceMobile}
              disabled={traceBusy}
              placeholder='如 13812345678'
              onChange={(event) => setTraceMobile(event.target.value)}
            />
          </label>
          <label className='block'>
            <span className='mb-1 block text-xs text-slate-500'>店铺ID（可选）</span>
            <input
              className='w-full rounded border border-slate-200 px-2 py-1.5 text-xs'
              value={traceShopId}
              disabled={traceBusy}
              placeholder='留空查全部店铺'
              onChange={(event) => setTraceShopId(event.target.value)}
            />
          </label>
          <label className='block'>
            <span className='mb-1 block text-xs text-slate-500'>开始时间（留空默认 7 天前）</span>
            <input
              type='datetime-local'
              className='w-full rounded border border-slate-200 px-2 py-1.5 text-xs'
              value={traceBegin}
              disabled={traceBusy}
              onChange={(event) => setTraceBegin(event.target.value)}
            />
          </label>
          <label className='block'>
            <span className='mb-1 block text-xs text-slate-500'>结束时间（留空默认现在）</span>
            <input
              type='datetime-local'
              className='w-full rounded border border-slate-200 px-2 py-1.5 text-xs'
              value={traceEnd}
              disabled={traceBusy}
              onChange={(event) => setTraceEnd(event.target.value)}
            />
          </label>
        </div>
        <div className='flex flex-wrap items-center gap-2'>
          <button
            type='button'
            className='rounded bg-indigo-700 px-2 py-1 text-xs text-white disabled:opacity-50'
            disabled={traceBusy}
            onClick={() => void runTrace()}
          >
            {traceBusy ? '正在查询订单与轨迹…' : '查物流轨迹'}
          </button>
          {traceResult ? (
            <span className='text-xs text-slate-500'>
              扫描订单 {traceResult.scannedOrders ?? 0} · 命中 {traceResult.matchedOrders ?? 0} ·
              查轨迹运单 {traceResult.tracedWaybills ?? 0} · {traceResult.elapsedMs ?? 0}ms
            </span>
          ) : null}
        </div>
        {traceError ? <p className='mt-2 break-all text-red-600'>{traceError}</p> : null}
        {traceResult && traceResult.orders.length === 0 && !traceError ? (
          <p className='mt-2 text-slate-500'>
            时间窗内没有命中该手机号的订单。可以放大时间范围（最长 31 天）试试。
          </p>
        ) : null}
        {traceResult?.orders.map((order) => (
          <div
            key={order.orderNo || order.tradeNo || order.logisticsNo}
            className='mt-3 rounded border border-slate-200 p-2'
          >
            <div className='mb-1 flex flex-wrap items-center gap-2 text-xs'>
              <span className='font-medium'>{order.orderNo || '未知订单'}</span>
              {order.parcelType ? (
                <span className='rounded bg-slate-100 px-1.5 py-0.5 text-slate-600'>
                  {PARCEL_TYPE[order.parcelType] || `包裹状态${order.parcelType}`}
                </span>
              ) : null}
              {order.exceptionType && order.exceptionType !== '0' ? (
                <span className='rounded bg-red-50 px-1.5 py-0.5 text-red-600'>
                  {EXCEPTION_TYPE[order.exceptionType] || `异常${order.exceptionType}`}
                </span>
              ) : null}
            </div>
            <div className='mb-1 text-xs text-slate-500'>
              {order.tradeNo ? `交易单号 ${order.tradeNo} · ` : ''}
              {order.deliveryDate ? `发货 ${order.deliveryDate} · ` : ''}
              {order.warehouseName ? `${order.warehouseName} · ` : ''}
              {order.receiverRegion ? `${order.receiverRegion} · ` : ''}
              {order.receiverName || '未名收件人'}
              {order.receiverMobile ? `（${order.receiverMobile}）` : ''}
            </div>
            <div className='mb-2 text-xs text-slate-600'>
              运单号 <span className='font-mono'>{order.logisticsNo || '(无运单号)'}</span>
              {order.systemLogisticsCompanyCode ? ` · 物流公司编码 ${order.systemLogisticsCompanyCode}` : ''}
            </div>
            {order.error ? <p className='mb-1 text-xs text-red-600'>{order.error}</p> : null}
            {order.traces.length > 0 ? (
              <ul className='space-y-1 border-l-2 border-slate-100 pl-3'>
                {order.traces.map((node, index) => (
                  <li
                    key={`${node.acceptTime}-${index}`}
                    className='text-xs'
                  >
                    <span className='text-slate-400'>{node.acceptTime}</span>
                    <span className='ml-1 text-slate-600'>{node.acceptAddress}</span>
                    <span className='ml-1'>{node.remark}</span>
                  </li>
                ))}
              </ul>
            ) : !order.error ? (
              <p className='text-xs text-slate-400'>网关没有返回路由记录。</p>
            ) : null}
          </div>
        ))}
      </section>

      <section className='mb-3 rounded-lg bg-white p-3'>
        <div className='mb-2 flex items-center justify-between gap-2'>
          <span className='font-medium'>完整地址</span>
          <button
            type='button'
            className='rounded border border-slate-200 px-2 py-0.5 text-xs text-slate-600'
            onClick={copyHref}
          >
            {copied ? '已复制' : '复制'}
          </button>
        </div>
        <pre className='overflow-x-auto rounded bg-slate-50 p-2 text-xs break-all whitespace-pre-wrap'>{href}</pre>
      </section>

      <section className='mb-3 rounded-lg bg-white p-3'>
        <div className='mb-2 font-medium'>查询参数（{params.length}）</div>
        {location.search ? (
          <pre className='mb-2 overflow-x-auto rounded bg-slate-50 p-2 text-xs break-all whitespace-pre-wrap'>
            {location.search}
          </pre>
        ) : null}
        {params.length === 0 ? (
          <p className='text-slate-500'>当前地址没有查询参数。</p>
        ) : (
          <dl className='space-y-2'>
            {params.map(([key, value], index) => (
              <div
                key={`${key}-${index}`}
                className='rounded bg-slate-50 p-2'
              >
                <dt className='font-medium break-all text-slate-500'>{key}</dt>
                <dd className='mt-0.5 break-all'>{value || '(空)'}</dd>
              </div>
            ))}
          </dl>
        )}
      </section>

      <section className='mb-3 rounded-lg bg-white p-3'>
        <div className='mb-1 font-medium'>Hash</div>
        <pre className='overflow-x-auto rounded bg-slate-50 p-2 text-xs break-all whitespace-pre-wrap'>
          {location.hash || '(无)'}
        </pre>
      </section>

      <section className='mb-3 rounded-lg bg-white p-3'>
        <div className='mb-1 font-medium'>Referrer</div>
        <pre className='overflow-x-auto rounded bg-slate-50 p-2 text-xs break-all whitespace-pre-wrap'>
          {document.referrer || '(无)'}
        </pre>
      </section>

      <section className='rounded-lg bg-white p-3'>
        <div className='mb-2 font-medium'>父页面 postMessage（{messages.length}）</div>
        {messages.length === 0 ? (
          <p className='text-slate-500'>
            {embedded
              ? '还没有收到父页面消息。七鱼若用 postMessage 传会话，会显示在这里。相同内容不会重复记录。'
              : '当前页面没有父页面，已停止监听。只有被七鱼嵌进来时，才接收父页面发来的消息。'}
          </p>
        ) : (
          <ul className='space-y-2'>
            {messages.map((item, index) => (
              <li
                key={`${item.at}-${index}`}
                className='rounded bg-slate-50 p-2'
              >
                <div className='mb-1 text-xs text-slate-500'>
                  {item.at} · {item.origin}
                </div>
                <pre className='overflow-x-auto text-xs break-all whitespace-pre-wrap'>{item.data}</pre>
              </li>
            ))}
          </ul>
        )}
      </section>
    </div>
  );
}
