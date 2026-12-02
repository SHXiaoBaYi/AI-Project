import { useEffect, useMemo, useState } from 'react';
import { useLocation } from 'react-router-dom';
import {
  getLexiangCallerApi,
  getLexiangEntryContentApi,
  searchLexiangKnowledgeApi,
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
    return '请求超时。总结可少选几条再试。';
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
  const [query, setQuery] = useState('');
  const [hits, setHits] = useState<LexiangKbHit[]>([]);
  const [selected, setSelected] = useState<number[]>([]);
  const [content, setContent] = useState<LexiangKbContent | null>(null);
  const [summary, setSummary] = useState('');

  const href = window.location.href;
  const params = useMemo(() => Array.from(new URLSearchParams(location.search).entries()), [location.search]);

  useEffect(() => {
    const onMessage = (event: MessageEvent) => {
      setMessages((prev) =>
        [
          {
            at: new Date().toLocaleTimeString(),
            origin: event.origin || '(空)',
            data: formatMessageData(event.data),
          },
          ...prev,
        ].slice(0, 20),
      );
    };
    window.addEventListener('message', onMessage);
    return () => window.removeEventListener('message', onMessage);
  }, []);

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

  useEffect(() => {
    void run('正在确认乐享身份…', async () => {
      setCaller((await getLexiangCallerApi()) ?? null);
    });
    // 只在进入页面时确认一次当前登录人
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const toggleSelected = (index: number) => {
    setSelected((prev) => {
      if (prev.includes(index)) return prev.filter((item) => item !== index);
      if (prev.length >= 5) return prev;
      return [...prev, index];
    });
  };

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
          按当前登录人绑定的乐享员工帐号搜索，乐享只返回这个人有权限的内容。勾选后可用 DeepSeek 总结，一次最多 5 条。
        </p>
        {caller?.bound ? (
          <p className='mb-3 text-xs text-slate-600'>当前身份：{callerLabel(caller)}</p>
        ) : (
          <p className='mb-3 text-amber-700'>
            {caller
              ? '当前账号还没绑定乐享员工帐号。请到「系统管理 → 乐享知识库」绑定后再搜索。'
              : '正在确认当前登录人，或本浏览器尚未登录后台。'}
          </p>
        )}
        <div className='mb-3 flex gap-2'>
          <input
            value={query}
            onChange={(event) => setQuery(event.target.value)}
            placeholder='输入要查找的知识，例如：退货流程'
            className='min-w-0 flex-1 rounded border border-slate-200 px-2 py-1 text-xs'
            onKeyDown={(event) => {
              if (event.key !== 'Enter' || !query.trim() || !caller?.bound || kbBusy) return;
              void run('正在搜索可见知识…', async () => {
                const list = (await searchLexiangKnowledgeApi(query.trim())) ?? [];
                setHits(list);
                setSelected([]);
                setContent(null);
                setSummary('');
              });
            }}
          />
          <button
            type='button'
            className='rounded bg-slate-900 px-2 py-1 text-xs text-white disabled:opacity-50'
            disabled={!!kbBusy || !query.trim() || !caller?.bound}
            onClick={() =>
              void run('正在搜索可见知识…', async () => {
                const list = (await searchLexiangKnowledgeApi(query.trim())) ?? [];
                setHits(list);
                setSelected([]);
                setContent(null);
                setSummary('');
              })
            }
          >
            {kbBusy || '读取我能看的知识'}
          </button>
        </div>
        {kbError ? <p className='mb-3 break-all text-red-600'>{kbError}</p> : null}
        {hits.length > 0 ? (
          <ul className='mb-3 space-y-2'>
            {hits.map((hit, index) => (
              <li
                key={`${hit.url || hit.title}-${index}`}
                className='rounded bg-slate-50 px-2 py-2'
              >
                <div className='flex items-start gap-2'>
                  <input
                    type='checkbox'
                    className='mt-0.5'
                    checked={selected.includes(index)}
                    onChange={() => toggleSelected(index)}
                  />
                  <div className='min-w-0 flex-1'>
                    <div className='font-medium break-all'>{hit.title || '未命名'}</div>
                    {hit.content ? (
                      <p className='mt-1 line-clamp-3 text-xs break-all whitespace-pre-wrap text-slate-600'>
                        {hit.content}
                      </p>
                    ) : null}
                    <div className='mt-1 flex flex-wrap items-center gap-2 text-xs text-slate-500'>
                      {hit.fileType ? <span>{hit.fileType}</span> : null}
                      {hit.url ? (
                        <a
                          className='break-all text-slate-700 underline'
                          href={hit.url}
                          target='_blank'
                          rel='noreferrer'
                        >
                          在乐享打开
                        </a>
                      ) : null}
                      {hit.entryId ? (
                        <button
                          type='button'
                          className='rounded border border-slate-200 px-2 py-0.5 disabled:opacity-50'
                          disabled={!!kbBusy}
                          onClick={() =>
                            void run('正在读取全文…', async () => {
                              setContent(await getLexiangEntryContentApi(hit.entryId || ''));
                            })
                          }
                        >
                          读取全文
                        </button>
                      ) : null}
                    </div>
                  </div>
                </div>
              </li>
            ))}
          </ul>
        ) : null}
        <button
          type='button'
          className='rounded bg-slate-900 px-2 py-1 text-xs text-white disabled:opacity-50'
          disabled={!!kbBusy || selected.length === 0}
          onClick={() =>
            void run('DeepSeek 总结中…', async () => {
              const items = selected
                .map((index) => hits[index])
                .filter(Boolean)
                .map((hit) => ({
                  title: hit.title,
                  content: hit.content,
                  entryId: hit.entryId,
                }));
              const result = await summarizeLexiangHitsApi(items);
              setSummary(result?.summary || '');
            })
          }
        >
          用 DeepSeek 总结选中的 {selected.length} 条
        </button>
        {content ? (
          <div className='mt-3'>
            <div className='mb-1 font-medium break-all'>示例 2 · {content.name || content.id}</div>
            {content.truncated ? (
              <p className='mb-1 text-xs text-slate-500'>正文过长，页面只展示前 20000 字。</p>
            ) : null}
            <pre className='max-h-80 overflow-auto rounded bg-slate-50 p-2 text-xs whitespace-pre-wrap'>
              {content.text || '（正文为空）'}
            </pre>
          </div>
        ) : null}
        {summary ? (
          <div className='mt-3'>
            <div className='mb-1 font-medium'>DeepSeek 总结</div>
            <pre className='max-h-80 overflow-auto rounded bg-slate-50 p-2 text-xs whitespace-pre-wrap'>{summary}</pre>
          </div>
        ) : null}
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
          <p className='text-slate-500'>还没有收到父页面消息。七鱼若用 postMessage 传会话，会显示在这里。</p>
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
