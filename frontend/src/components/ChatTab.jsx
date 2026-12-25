import { useEffect, useRef, useState } from 'react';
import { AlertTriangle, Clock, MessageSquare, Send, ShieldBan } from 'lucide-react';
import { api } from '../lib/api.js';
import { formatTimeShort } from '../lib/matchUtils.js';

export function ChatTab({ matchId, messages, auth, onMessageSent, onOpenAuth }) {
  const [text, setText] = useState('');
  const [sending, setSending] = useState(false);
  const [alert, setAlert] = useState(null);
  const [pendingMessages, setPendingMessages] = useState([]);
  const bottomRef = useRef(null);

  const displayedMessages = [...messages, ...pendingMessages];

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ behavior: 'smooth', block: 'end' });
  }, [displayedMessages.length]);

  useEffect(() => {
    setAlert(null);
    setPendingMessages([]);
  }, [matchId]);

  const handleSubmit = async (e) => {
    e.preventDefault();
    if (!auth?.token) {
      onOpenAuth();
      return;
    }
    const clean = text.trim();
    if (!clean) return;

    const tempId = `opt-${Date.now()}`;
    const optimisticMsg = {
      id: tempId,
      userId: auth.user.id,
      userName: auth.user.name,
      text: clean,
      createdAt: new Date().toISOString(),
      optimistic: true,
    };

    setSending(true);
    setAlert(null);
    setText('');
    setPendingMessages((prev) => [...prev, optimisticMsg]);

    try {
      const saved = await api.postChat(matchId, auth.token, clean);
      setPendingMessages((prev) => prev.filter((m) => m.id !== tempId));
      onMessageSent(saved);
    } catch (err) {
      // Revert optimistic bubble and restore text for easy retry on failure
      setPendingMessages((prev) => prev.filter((m) => m.id !== tempId));
      setText(clean);
      if (err.status === 429) {
        setAlert({
          type: 'ratelimit',
          text: err.message || 'Rate limit exceeded (max 5 messages per 10 seconds).',
        });
      } else if (err.status === 422) {
        setAlert({
          type: 'moderation',
          text: err.message || 'Message blocked by AI moderation.',
        });
      } else if (err.status === 401) {
        onOpenAuth();
      } else {
        setAlert({
          type: 'error',
          text: err.message || 'Failed to send message.',
        });
      }
    } finally {
      setSending(false);
    }
  };

  return (
    <section className="flex h-[520px] flex-col overflow-hidden rounded-2xl border border-slate-800/90 bg-[#0d1626] shadow-lg sm:h-[580px]">
      <div className="flex items-center justify-between border-b border-slate-800/80 px-4 py-3">
        <div className="flex items-center gap-2">
          <MessageSquare className="h-4 w-4 text-emerald-400" />
          <h2 className="text-sm font-bold text-white">Live Fan Chat</h2>
        </div>
        <span className="text-[10px] font-medium text-slate-400">
          AI Moderated • 5 msg / 10s
        </span>
      </div>

      {/* Message stream */}
      <div className="flex-1 space-y-2.5 overflow-y-auto p-3.5">
        {displayedMessages.length === 0 ? (
          <div className="flex h-full items-center justify-center px-6 text-center text-xs text-slate-500">
            <div>
              <div className="mx-auto mb-2.5 flex h-10 w-10 items-center justify-center rounded-full bg-slate-800/80 ring-1 ring-slate-700">
                <MessageSquare className="h-5 w-5 text-emerald-400/80" />
              </div>
              <p className="text-sm font-semibold text-slate-300">Start the conversation</p>
              <p className="mt-1 text-slate-400">
                Cheer for your team or share your over prediction with fans watching live!
              </p>
            </div>
          </div>
        ) : (
          displayedMessages.map((msg) => {
            const isMine = auth?.user?.id === msg.userId;
            return (
              <div
                key={msg.id}
                className={`flex flex-col ${isMine ? 'items-end' : 'items-start'}`}
              >
                <div
                  className={`max-w-[85%] rounded-2xl px-3 py-2 text-sm transition ${
                    msg.optimistic
                      ? 'rounded-br-sm border border-dashed border-emerald-500/45 bg-emerald-500/10 text-emerald-100/85'
                      : isMine
                        ? 'rounded-br-sm bg-emerald-500/20 text-emerald-50 ring-1 ring-emerald-500/35'
                        : 'rounded-bl-sm bg-slate-900 text-slate-100 ring-1 ring-slate-800'
                  }`}
                >
                  <div className="mb-0.5 flex items-center gap-2 text-[10px]">
                    <span className={`font-bold ${isMine ? 'text-emerald-300' : 'text-sky-300'}`}>
                      {msg.userName}
                    </span>
                    <span className="inline-flex items-center gap-1 text-slate-500">
                      {msg.optimistic ? (
                        <>
                          <Clock className="h-2.5 w-2.5 animate-pulse text-emerald-400" />
                          Sending…
                        </>
                      ) : (
                        formatTimeShort(msg.createdAt)
                      )}
                    </span>
                  </div>
                  <p className="break-words leading-snug">{msg.text}</p>
                </div>
              </div>
            );
          })
        )}
        <div ref={bottomRef} />
      </div>

      {/* Inline alerts for 429 / 422 */}
      {alert && (
        <div
          role="alert"
          className={`mx-3 mb-2 flex items-start gap-2 rounded-xl border px-3 py-2 text-xs ${
            alert.type === 'ratelimit'
              ? 'border-amber-500/40 bg-amber-500/15 text-amber-200'
              : 'border-rose-500/40 bg-rose-500/15 text-rose-200'
          }`}
        >
          {alert.type === 'ratelimit' ? (
            <AlertTriangle className="mt-0.5 h-3.5 w-3.5 shrink-0" />
          ) : (
            <ShieldBan className="mt-0.5 h-3.5 w-3.5 shrink-0" />
          )}
          <span>{alert.text}</span>
        </div>
      )}

      {/* Composer */}
      <form
        onSubmit={handleSubmit}
        className="flex items-center gap-2 border-t border-slate-800/80 bg-slate-950/40 p-2.5"
      >
        <input
          type="text"
          maxLength={500}
          value={text}
          onChange={(e) => setText(e.target.value)}
          placeholder={auth?.token ? 'Say something to the crowd…' : 'Sign in to join fan chat…'}
          className="h-10 flex-1 rounded-xl border border-slate-700/80 bg-slate-950 px-3 text-sm text-white placeholder-slate-500 outline-none focus:border-emerald-500"
        />
        <button
          type="submit"
          disabled={sending || (auth?.token && !text.trim())}
          className="inline-flex h-10 min-w-[44px] shrink-0 items-center justify-center gap-1.5 rounded-xl bg-emerald-500 px-3.5 text-xs font-bold text-slate-950 transition hover:bg-emerald-400 disabled:cursor-not-allowed disabled:opacity-50"
        >
          <Send className="h-3.5 w-3.5" />
          <span className="hidden sm:inline">{auth?.token ? (sending ? 'Sending…' : 'Send') : 'Sign in'}</span>
        </button>
      </form>
    </section>
  );
}
