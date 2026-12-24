import { useEffect, useRef, useState } from 'react';
import { Mic, MicOff, Send, Sparkles, Volume2, VolumeX } from 'lucide-react';
import { api } from '../lib/api.js';

const SUGGESTIONS = [
  'Who is the top scorer?',
  'Current run rate and last over summary?',
  'What is the weather in Mumbai?',
];

function getSpeechRecognitionCtor() {
  if (typeof window === 'undefined') return null;
  return window.SpeechRecognition || window.webkitSpeechRecognition || null;
}

export function AskAiTab({ matchId }) {
  const [question, setQuestion] = useState('');
  const [asking, setAsking] = useState(false);
  const [listening, setListening] = useState(false);
  const [readAloud, setReadAloud] = useState(false);
  const [voiceNote, setVoiceNote] = useState('');
  const [items, setItems] = useState([]);
  const recognitionRef = useRef(null);
  const bottomRef = useRef(null);

  const speechSupported = Boolean(getSpeechRecognitionCtor());
  const ttsSupported = typeof window !== 'undefined' && 'speechSynthesis' in window;

  useEffect(() => {
    setItems([]);
    setVoiceNote('');
  }, [matchId]);

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ behavior: 'smooth', block: 'end' });
  }, [items.length, asking]);

  useEffect(() => {
    return () => {
      try {
        recognitionRef.current?.stop();
      } catch {
        // ignore
      }
      if (ttsSupported) {
        try {
          window.speechSynthesis.cancel();
        } catch {
          // ignore
        }
      }
    };
  }, [ttsSupported]);

  const speakAnswer = (text) => {
    if (!readAloud || !ttsSupported || !text) return;
    try {
      window.speechSynthesis.cancel();
      const utterance = new SpeechSynthesisUtterance(text);
      utterance.rate = 1.02;
      window.speechSynthesis.speak(utterance);
    } catch {
      // ignore speech errors
    }
  };

  const submitQuestion = async (rawQ) => {
    const clean = (rawQ ?? question).trim();
    if (!clean || asking) return;
    setQuestion('');
    setVoiceNote('');
    setAsking(true);
    setItems((prev) => [...prev, { id: `q-${Date.now()}`, role: 'user', text: clean }]);

    try {
      const res = await api.askMatch(matchId, clean);
      const answer = res?.answer || 'No answer returned.';
      setItems((prev) => [...prev, { id: `a-${Date.now()}`, role: 'ai', text: answer }]);
      speakAnswer(answer);
    } catch (err) {
      setItems((prev) => [
        ...prev,
        { id: `e-${Date.now()}`, role: 'error', text: err.message || 'Could not reach Ask AI.' },
      ]);
    } finally {
      setAsking(false);
    }
  };

  const toggleVoiceInput = () => {
    const SpeechCtor = getSpeechRecognitionCtor();
    if (!SpeechCtor) {
      setVoiceNote('Voice input requires a browser supporting Web Speech API (e.g., Chrome or Edge).');
      return;
    }

    if (listening && recognitionRef.current) {
      try {
        recognitionRef.current.stop();
      } catch {
        // ignore
      }
      setListening(false);
      return;
    }

    const recognition = new SpeechCtor();
    recognitionRef.current = recognition;
    recognition.lang = 'en-IN';
    recognition.interimResults = true;
    recognition.maxAlternatives = 1;

    let finalTranscript = '';

    recognition.onstart = () => {
      setListening(true);
      setVoiceNote('Listening… speak your question now.');
    };

    recognition.onresult = (event) => {
      let interim = '';
      for (let i = event.resultIndex; i < event.results.length; i += 1) {
        const chunk = event.results[i][0].transcript;
        if (event.results[i].isFinal) {
          finalTranscript += chunk;
        } else {
          interim += chunk;
        }
      }
      setQuestion((finalTranscript || interim).trim());
    };

    recognition.onerror = (event) => {
      setListening(false);
      setVoiceNote(
        event.error === 'not-allowed'
          ? 'Microphone permission denied. Allow mic access or type your question.'
          : 'Could not capture speech. Please try again.'
      );
    };

    recognition.onend = () => {
      setListening(false);
      const spoken = finalTranscript.trim();
      if (spoken) {
        setQuestion(spoken);
        setVoiceNote('');
        submitQuestion(spoken);
      }
    };

    try {
      recognition.start();
    } catch {
      setListening(false);
      setVoiceNote('Could not start voice recognition.');
    }
  };

  return (
    <section className="flex h-[520px] flex-col overflow-hidden rounded-2xl border border-slate-800/90 bg-[#0d1626] shadow-lg sm:h-[580px]">
      <div className="flex items-center justify-between gap-2 border-b border-slate-800/80 px-4 py-3">
        <div className="flex items-center gap-2">
          <Sparkles className="h-4 w-4 text-emerald-400" />
          <div>
            <h2 className="text-sm font-bold leading-none text-white">Ask the Match AI</h2>
            <p className="mt-0.5 text-[10px] text-slate-400">
              Grounded strictly in live PostgreSQL match facts
            </p>
          </div>
        </div>
        {ttsSupported && (
          <button
            type="button"
            onClick={() => setReadAloud((v) => !v)}
            title={readAloud ? 'Disable Read Aloud' : 'Enable Read Aloud'}
            className={`inline-flex items-center gap-1 rounded-full border px-2.5 py-1 text-[10px] font-semibold transition ${
              readAloud
                ? 'border-emerald-500/50 bg-emerald-500/20 text-emerald-200'
                : 'border-slate-700 bg-slate-900 text-slate-400 hover:text-slate-200'
            }`}
          >
            {readAloud ? <Volume2 className="h-3.5 w-3.5" /> : <VolumeX className="h-3.5 w-3.5" />}
            <span>Read Aloud</span>
          </button>
        )}
      </div>

      {/* Suggestion chips */}
      <div className="flex gap-1.5 overflow-x-auto no-scrollbar border-b border-slate-800/60 bg-slate-950/30 px-3 py-2">
        {SUGGESTIONS.map((chip) => (
          <button
            key={chip}
            type="button"
            onClick={() => submitQuestion(chip)}
            className="shrink-0 rounded-full border border-slate-700/80 bg-slate-900/90 px-2.5 py-1 text-[11px] font-medium text-slate-200 transition hover:border-emerald-500/50 hover:text-emerald-200"
          >
            {chip}
          </button>
        ))}
      </div>

      {/* Q&A history */}
      <div className="flex-1 space-y-2.5 overflow-y-auto p-3.5">
        {items.length === 0 ? (
          <div className="flex h-full items-center justify-center px-4 text-center">
            <div>
              <Sparkles className="mx-auto h-7 w-7 text-emerald-400/70" />
              <p className="mt-2 text-sm font-semibold text-slate-200">
                Ask anything about this live match
              </p>
              <p className="mt-1 text-xs text-slate-400">
                Try tapping a quick question above or tap the microphone to ask with your voice.
                Off-match questions (like weather) are cleanly refused without hallucinating.
              </p>
            </div>
          </div>
        ) : (
          items.map((item) => (
            <div
              key={item.id}
              className={`flex ${item.role === 'user' ? 'justify-end' : 'justify-start'}`}
            >
              <div
                className={`max-w-[88%] rounded-2xl px-3.5 py-2.5 text-sm leading-relaxed ${
                  item.role === 'user'
                    ? 'rounded-br-sm bg-emerald-500/20 text-emerald-50 ring-1 ring-emerald-500/35'
                    : item.role === 'error'
                      ? 'rounded-bl-sm bg-rose-500/15 text-rose-200 ring-1 ring-rose-500/35'
                      : 'rounded-bl-sm bg-slate-900 text-slate-100 ring-1 ring-slate-700/80'
                }`}
              >
                {item.role === 'ai' && (
                  <div className="mb-1 flex items-center gap-1 text-[10px] font-bold uppercase tracking-wider text-emerald-400">
                    <Sparkles className="h-3 w-3" />
                    Grounded Fact Answer
                  </div>
                )}
                {item.text}
              </div>
            </div>
          ))
        )}
        {asking && (
          <div className="flex justify-start">
            <div className="rounded-2xl rounded-bl-sm bg-slate-900 px-3.5 py-2.5 text-xs text-slate-400 ring-1 ring-slate-800">
              Checking live match fact sheet…
            </div>
          </div>
        )}
        <div ref={bottomRef} />
      </div>

      {voiceNote && (
        <div className="mx-3 mb-2 rounded-xl border border-slate-700 bg-slate-900/90 px-3 py-1.5 text-[11px] text-slate-300">
          {voiceNote}
        </div>
      )}

      {/* Composer with Voice Button */}
      <form
        onSubmit={(e) => {
          e.preventDefault();
          submitQuestion();
        }}
        className="flex items-center gap-2 border-t border-slate-800/80 bg-slate-950/40 p-2.5"
      >
        <button
          type="button"
          onClick={toggleVoiceInput}
          title={
            speechSupported
              ? listening
                ? 'Stop listening'
                : 'Ask with your voice'
              : 'Voice input not supported in this browser (try Chrome or Edge)'
          }
          aria-label={listening ? 'Stop voice input' : 'Start voice input'}
          className={`inline-flex h-10 w-10 shrink-0 items-center justify-center rounded-xl border transition ${
            listening
              ? 'animate-pulse border-rose-400 bg-rose-500/25 text-rose-200 ring-2 ring-rose-500/40'
              : speechSupported
                ? 'border-slate-700 bg-slate-900 text-emerald-300 hover:border-emerald-500/60'
                : 'border-slate-800 bg-slate-900/60 text-slate-500'
          }`}
        >
          {listening ? <MicOff className="h-4 w-4" /> : <Mic className="h-4 w-4" />}
        </button>
        <input
          type="text"
          maxLength={500}
          value={question}
          onChange={(e) => setQuestion(e.target.value)}
          placeholder={listening ? 'Listening…' : 'Ask about score, top scorer, run rate…'}
          className="flex-1 rounded-xl border border-slate-700/80 bg-slate-950 px-3 py-2 text-sm text-white placeholder-slate-500 outline-none focus:border-emerald-500"
        />
        <button
          type="submit"
          disabled={asking || !question.trim()}
          className="inline-flex h-10 shrink-0 items-center justify-center gap-1.5 rounded-xl bg-emerald-500 px-3.5 text-xs font-bold text-slate-950 transition hover:bg-emerald-400 disabled:cursor-not-allowed disabled:opacity-50"
        >
          <Send className="h-3.5 w-3.5" />
          <span className="hidden sm:inline">Ask</span>
        </button>
      </form>
    </section>
  );
}
