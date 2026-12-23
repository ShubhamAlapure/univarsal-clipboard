import { NextFunction, Request, Response } from 'express';
import { SettingsService } from '../services/settingsService.js';
import { updateSettingsSchema } from '../validation/schemas.js';

export class SettingsController {
  constructor(private readonly settingsService: SettingsService) {}

  get = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const settings = await this.settingsService.getSettings(req.auth!.userId);
      res.status(200).json({ settings });
    } catch (err) {
      next(err);
    }
  };

  update = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const patch = updateSettingsSchema.parse(req.body);
      const deviceId = typeof req.headers['x-device-id'] === 'string' ? req.headers['x-device-id'] : undefined;
      const settings = await this.settingsService.updateSettings(req.auth!.userId, patch, deviceId);
      res.status(200).json({ settings });
    } catch (err) {
      next(err);
    }
  };
}
