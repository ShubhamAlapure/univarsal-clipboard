import { NextFunction, Request, Response } from 'express';
import { DatabasePool } from '../config/database.js';

export class HealthController {
  constructor(private readonly pool: DatabasePool) {}

  check = async (_req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      await this.pool.query('SELECT 1');
      res.status(200).json({
        status: 'ok',
        service: 'universal-sync-backend',
        timestamp: new Date().toISOString(),
        database: 'connected',
      });
    } catch (err) {
      next(err);
    }
  };
}
