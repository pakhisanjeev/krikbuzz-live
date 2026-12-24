export class ApiError extends Error {
  constructor(status, message, data = null) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.data = data;
  }
}

async function request(path, { method = 'GET', body, token } = {}) {
  const headers = {};
  if (token) {
    headers.Authorization = `Bearer ${token}`;
  }
  if (body !== undefined) {
    headers['Content-Type'] = 'application/json';
  }

  const res = await fetch(path, {
    method,
    headers,
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });

  let data = null;
  const contentType = res.headers.get('content-type') || '';
  if (contentType.includes('application/json')) {
    data = await res.json().catch(() => null);
  } else {
    const text = await res.text().catch(() => '');
    data = text ? { raw: text } : null;
  }

  if (!res.ok) {
    const msg = data?.error || `Request failed with status ${res.status}`;
    throw new ApiError(res.status, msg, data);
  }
  return data;
}

export const api = {
  getHealth: () => request('/api/health'),

  signup: ({ email, password, name }) =>
    request('/api/auth/signup', { method: 'POST', body: { email, password, name } }),

  login: ({ email, password }) =>
    request('/api/auth/login', { method: 'POST', body: { email, password } }),

  listMatches: () => request('/api/matches'),

  getMatch: (matchId) => request(`/api/matches/${encodeURIComponent(matchId)}`),

  getBalls: (matchId, since = 0) =>
    request(`/api/matches/${encodeURIComponent(matchId)}/balls?since=${encodeURIComponent(since)}`),

  getSummaries: (matchId) => request(`/api/matches/${encodeURIComponent(matchId)}/summaries`),

  simulateNextBall: (matchId, token, outcome = undefined) =>
    request(`/api/matches/${encodeURIComponent(matchId)}/simulate`, {
      method: 'POST',
      token,
      body: outcome ? { outcome } : undefined,
    }),

  createPrediction: (matchId, token, { innings, over, bucket }) =>
    request(`/api/matches/${encodeURIComponent(matchId)}/predictions`, {
      method: 'POST',
      token,
      body: { innings, over, bucket },
    }),

  getMyPredictions: (matchId, token) =>
    request(`/api/matches/${encodeURIComponent(matchId)}/predictions/me`, { token }),

  getLeaderboard: (matchId) => request(`/api/matches/${encodeURIComponent(matchId)}/leaderboard`),

  getChat: (matchId, limit = 50) =>
    request(`/api/matches/${encodeURIComponent(matchId)}/chat?limit=${encodeURIComponent(limit)}`),

  postChat: (matchId, token, text) =>
    request(`/api/matches/${encodeURIComponent(matchId)}/chat`, {
      method: 'POST',
      token,
      body: { text },
    }),

  askMatch: (matchId, question) =>
    request(`/api/matches/${encodeURIComponent(matchId)}/ask`, {
      method: 'POST',
      body: { question },
    }),
};
