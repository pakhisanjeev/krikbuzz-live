import { Router } from 'express';
import { requireAuth, requireRole } from '../services/authService.js';
import {
  deliverNextBall,
  getBallsSince,
  getMatchRow,
  listMatches,
} from '../services/matchService.js';

export function createMatchesRouter({ onBallCommitted }) {
  const router = Router();

  router.get('/', async (_req, res, next) => {
    try {
      const matches = await listMatches();
      res.status(200).json({ matches });
    } catch (err) {
      next(err);
    }
  });

  router.get('/:id/balls', async (req, res, next) => {
    try {
      const matchId = req.params.id;
      const rawSince = req.query.since;
      let since = 0;

      if (rawSince !== undefined && rawSince !== '') {
        if (typeof rawSince !== 'string' || !/^\d+$/.test(rawSince.trim())) {
          return res.status(400).json({ error: 'Query parameter "since" must be a non-negative integer.' });
        }
        since = Number.parseInt(rawSince.trim(), 10);
      }

      const match = await getMatchRow(matchId);
      if (!match) {
        return res.status(404).json({ error: `Match "${matchId}" not found.` });
      }

      const balls = await getBallsSince(matchId, since);
      return res.status(200).json({ balls });
    } catch (err) {
      return next(err);
    }
  });

  router.post('/:id/simulate', requireAuth, requireRole('admin'), async (req, res, next) => {
    try {
      const matchId = req.params.id;
      const outcome = req.body && req.body.outcome ? req.body.outcome : undefined;
      const result = await deliverNextBall(matchId, {
        outcome,
        onCommitted: (ball, match) => {
          if (typeof onBallCommitted === 'function') {
            onBallCommitted(ball, match);
          }
        },
      });
      res.status(200).json(result);
    } catch (err) {
      next(err);
    }
  });

  return router;
}
