import { useEffect, useMemo, useState } from 'react';
import { useLocation } from 'react-router-dom';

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

/** 七鱼侧边栏 iframe 调试页：只展示当前地址和父页面投递的消息，不请求后台。 */
export default function OnlineKfPage() {
  const location = useLocation();
  const [copied, setCopied] = useState(false);
  const [messages, setMessages] = useState<InboundMessage[]>([]);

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
