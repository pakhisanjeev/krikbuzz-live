import fs from 'node:fs';
import path from 'node:path';
import express from 'express';
import cors from 'cors';
import { config, FRONTEND_DIST_DIR } from './config.js';
import { createHealthRouter } from './routes/health.js';
import { createAuthRouter } from './routes/auth.js';
import { createMatchesRouter } from './routes/matches.js';

export function createApp({ onBallCommitted } = {}) {
  const app = express();

  app.disable('x-powered-by');
  app.use(express.json({ limit: '1mb' }));

  if (config.corsOrigins.length > 0) {
    app.use(
      cors({
        origin: config.corsOrigins,
        credentials: true,
      })
    );
  }

  // API routes
  app.use('/api', createHealthRouter());
  app.use('/api/auth', createAuthRouter());
  app.use('/api/matches', createMatchesRouter({ onBallCommitted }));

  // Return JSON 404 for unknown API routes
  app.use('/api', (_req, res) => {
    res.status(404).json({ error: 'API route not found.' });
  });

  // Single-origin static hosting for built React frontend (frontend/dist)
  const indexHtmlPath = path.join(FRONTEND_DIST_DIR, 'index.html');
  if (fs.existsSync(FRONTEND_DIST_DIR)) {
    app.use(express.static(FRONTEND_DIST_DIR));
  }

  // SPA fallback for non-API, non-WS GET routes
  app.get('*', (req, res, next) => {
    if (req.path.startsWith('/api') || req.path.startsWith('/ws')) {
      return next();
    }
    if (fs.existsSync(indexHtmlPath)) {
      return res.sendFile(indexHtmlPath);
    }
    return res
      .status(200)
      .type('html')
      .send('<h1>Krikbuzz Live API</h1><p>Frontend build not found yet. Run <code>npm run build</code>.</p>');
  });

  // Error handler
  app.use((err, _req, res, _next) => {
    const status = err.status || (err.type === 'entity.parse.failed' ? 400 : 500);
    if (status >= 500) {
      console.error('[api] Unhandled error:', err);
    }
    const message = status >= 500 ? 'Internal server error.' : err.message || 'Request failed.';
    res.status(status).json({ error: message });
  });

  return app;
}
