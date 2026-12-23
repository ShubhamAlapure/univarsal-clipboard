import { NextFunction, Request, Response } from 'express';
import { z } from 'zod';
import { PairingService } from '../services/pairingService.js';
import {
  completePairingSchema,
  consumePairingSchema,
  createPairingSchema,
} from '../validation/schemas.js';

const statusQuerySchema = z.object({
  pairingId: z.string().uuid().optional(),
});

export class PairingController {
  constructor(private readonly pairingService: PairingService) {}

  create = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const body = createPairingSchema.parse(req.body);
      const result = await this.pairingService.createPairing({
        userId: req.auth!.userId,
        ...body,
      });
      res.status(201).json(result);
    } catch (err) {
      next(err);
    }
  };

  consume = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const body = consumePairingSchema.parse(req.body);
      const pairing = await this.pairingService.consumePairing({
        userId: req.auth!.userId,
        ...body,
      });
      res.status(200).json({ pairing });
    } catch (err) {
      next(err);
    }
  };

  complete = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const body = completePairingSchema.parse(req.body);
      const pairing = await this.pairingService.completePairing({
        userId: req.auth!.userId,
        ...body,
      });
      res.status(200).json({ pairing });
    } catch (err) {
      next(err);
    }
  };

  status = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const query = statusQuerySchema.parse(req.query);
      const status = await this.pairingService.getStatus(req.auth!.userId, query.pairingId);
      res.status(200).json(query.pairingId ? { pairing: status } : { pairings: status });
    } catch (err) {
      next(err);
    }
  };
}
