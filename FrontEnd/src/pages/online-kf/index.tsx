import { useEffect, useMemo, useState } from 'react';
import { useLocation } from 'react-router-dom';
import {
  getLexiangEntryContentApi,
  listLexiangEntriesApi,
  listLexiangSpacesApi,
  listLexiangTeamsApi,
  summarizeLexiangEntriesApi,
  type LexiangKbContent,
  type LexiangKbNode,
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

const ENTRY_LABEL: Record<string, string> = {
  page: '线上文档',
  folder: '文件夹',
  file: '文件',
  video: '视频',
  audio: '音频',
  smartsheet: '智能表格',
};

function errorText(error: unknown) {
  const http = error as { response?: { status?: number; data?: { msg?: string } }; message?: string };
  if (/timeout/i.test(http.message || '')) {
    return '请求超时。总结可少选几篇再试。';
  }
  if (http.response?.status === 401 || http.response?.status === 403) {
    return '请先用有「乐享知识库」权限的账号在本浏览器登录后台，再回到本页。本页免登，读取知识库仍走后台权限。';
  }
  if (error instanceof Error && error.message && !error.message.startsWith('Request failed')) {
    return error.message;
  }
  return http.response?.data?.msg || http.message || '请求失败';
}

/** 七鱼侧边栏调试页：展示地址参数，并试读乐享知识、用 DeepSeek 总结选中文档。 */
export default function OnlineKfPage() {
  const location = useLocation();
  const [copied, setCopied] = useState(false);
  const [messages, setMessages] = useState<InboundMessage[]>([]);

  const [kbError, setKbError] = useState('');
  const [kbBusy, setKbBusy] = useState('');
  const [manualTeamId, setManualTeamId] = useState('');
  const [teams, setTeams] = useState<LexiangKbNode[]>([]);
  const [teamId, setTeamId] = useState('');
  const [spaces, setSpaces] = useState<LexiangKbNode[]>([]);
  const [spaceId, setSpaceId] = useState('');
  const [folderStack, setFolderStack] = useState<LexiangKbNode[]>([]);
  const [entries, setEntries] = useState<LexiangKbNode[]>([]);
  const [selectedIds, setSelectedIds] = useState<string[]>([]);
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

  const loadSpaces = (nextTeamId: string) =>
    run('正在读取知识库…', async () => {
      const list = (await listLexiangSpacesApi(nextTeamId)) ?? [];
      setTeamId(nextTeamId);
      setSpaces(list);
      setSpaceId('');
      setEntries([]);
      setFolderStack([]);
      setContent(null);
      setSummary('');
      setSelectedIds([]);
    });

  const loadEntries = (nextSpaceId: string, parent?: LexiangKbNode, stack?: LexiangKbNode[]) =>
    run('正在读取目录…', async () => {
      const list = (await listLexiangEntriesApi(nextSpaceId, parent?.id)) ?? [];
      setSpaceId(nextSpaceId);
      setFolderStack(stack ?? []);
      setEntries(list);
    });

  const openEntry = (entry: LexiangKbNode) => {
    if (entry.entryType === 'folder') {
      const nextStack = [...folderStack, entry];
      void loadEntries(spaceId, entry, nextStack);
      return;
    }
    if (entry.entryType !== 'page') {
      setKbError(
        `「${entry.name || entry.id}」是${ENTRY_LABEL[entry.entryType || ''] || '非线上文档'}，目前只能拉取线上文档正文。`,
      );
      return;
    }
    void run('正在读取正文…', async () => {
      const doc = await getLexiangEntryContentApi(entry.id);
      setContent(doc);
      setSelectedIds((prev) => (prev.includes(entry.id) ? prev : [...prev, entry.id].slice(0, 5)));
    });
  };

  const toggleSelected = (id: string) => {
    setSelectedIds((prev) => {
      if (prev.includes(id)) return prev.filter((item) => item !== id);
      if (prev.length >= 5) return prev;
      return [...prev, id];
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
        <div className='mb-2 font-medium'>乐享知识库测试</div>
        <p className='mb-3 text-slate-500'>
          示例 1：读取团队和知识库。示例 2：点开一篇线上文档看正文。示例 3：勾选文档后用 DeepSeek 总结。一次最多 5
          篇。需要本浏览器已登录后台。
        </p>
        <div className='mb-3 flex flex-wrap gap-2'>
          <button
            type='button'
            className='rounded bg-slate-900 px-2 py-1 text-xs text-white disabled:opacity-50'
            disabled={!!kbBusy}
            onClick={() =>
              void run('正在读取团队…', async () => {
                const list = (await listLexiangTeamsApi()) ?? [];
                setTeams(list);
                setSpaces([]);
                setEntries([]);
                setContent(null);
                setSummary('');
              })
            }
          >
            {kbBusy || '示例 1 · 读取团队'}
          </button>
        </div>
        {kbError ? <p className='mb-3 break-all text-red-600'>{kbError}</p> : null}
        {teams.length > 0 ? (
          <div className='mb-3 flex flex-wrap gap-2'>
            {teams.map((team) => (
              <button
                key={team.id}
                type='button'
                className={`rounded border px-2 py-1 text-xs ${teamId === team.id ? 'border-slate-900 bg-slate-900 text-white' : 'border-slate-200'}`}
                disabled={!!kbBusy}
                onClick={() => void loadSpaces(team.id)}
              >
                {team.name || team.id}
              </button>
            ))}
          </div>
        ) : null}
        <div className='mb-3 flex gap-2'>
          <input
            value={manualTeamId}
            onChange={(event) => setManualTeamId(event.target.value)}
            placeholder='团队列表为空时，粘贴团队 ID'
            className='min-w-0 flex-1 rounded border border-slate-200 px-2 py-1 text-xs'
          />
          <button
            type='button'
            className='rounded border border-slate-200 px-2 py-1 text-xs disabled:opacity-50'
            disabled={!!kbBusy || !manualTeamId.trim()}
            onClick={() => void loadSpaces(manualTeamId.trim())}
          >
            按团队读取
          </button>
        </div>
        {spaces.length > 0 ? (
          <div className='mb-3'>
            <div className='mb-1 text-xs text-slate-500'>知识库</div>
            <div className='flex flex-wrap gap-2'>
              {spaces.map((space) => (
                <button
                  key={space.id}
                  type='button'
                  className={`rounded border px-2 py-1 text-xs ${spaceId === space.id ? 'border-slate-900 bg-slate-900 text-white' : 'border-slate-200'}`}
                  disabled={!!kbBusy}
                  onClick={() => void loadEntries(space.id)}
                >
                  {space.name || space.id}
                </button>
              ))}
            </div>
          </div>
        ) : null}
        {spaceId ? (
          <div className='mb-3'>
            <div className='mb-1 flex flex-wrap items-center gap-2 text-xs text-slate-500'>
              <span>目录</span>
              {folderStack.length > 0 ? (
                <button
                  type='button'
                  className='rounded border border-slate-200 px-2 py-0.5'
                  disabled={!!kbBusy}
                  onClick={() => {
                    const next = folderStack.slice(0, -1);
                    const parent = next[next.length - 1];
                    void loadEntries(spaceId, parent, next);
                  }}
                >
                  返回上一级
                </button>
              ) : null}
              <span className='break-all'>{folderStack.map((item) => item.name || item.id).join(' / ')}</span>
            </div>
            {entries.length === 0 ? (
              <p className='text-slate-500'>这个目录下没有节点。</p>
            ) : (
              <ul className='space-y-1'>
                {entries.map((entry) => {
                  const isPage = entry.entryType === 'page';
                  return (
                    <li
                      key={entry.id}
                      className='flex items-start gap-2 rounded bg-slate-50 px-2 py-1'
                    >
                      <input
                        type='checkbox'
                        className='mt-0.5'
                        disabled={!isPage}
                        checked={selectedIds.includes(entry.id)}
                        onChange={() => toggleSelected(entry.id)}
                      />
                      <button
                        type='button'
                        className='min-w-0 flex-1 text-left break-all'
                        disabled={!!kbBusy}
                        onClick={() => openEntry(entry)}
                      >
                        <span className='mr-1 text-slate-400'>{ENTRY_LABEL[entry.entryType || ''] || '节点'}</span>
                        {entry.name || entry.id}
                      </button>
                    </li>
                  );
                })}
              </ul>
            )}
          </div>
        ) : null}
        <button
          type='button'
          className='rounded bg-slate-900 px-2 py-1 text-xs text-white disabled:opacity-50'
          disabled={!!kbBusy || selectedIds.length === 0}
          onClick={() =>
            void run('DeepSeek 总结中…', async () => {
              const result = await summarizeLexiangEntriesApi(selectedIds);
              setSummary(result?.summary || '');
            })
          }
        >
          示例 3 · 用 DeepSeek 总结选中的 {selectedIds.length} 篇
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
