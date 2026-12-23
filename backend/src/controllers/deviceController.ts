import { NextFunction, Request, Response } from 'express';
import { z } from 'zod';
import { DeviceService } from '../services/deviceService.js';
import {
  registerDeviceSchema,
  rotateKeyEnvelopesSchema,
  updateDeviceSchema,
} from '../validation/schemas.js';

const uuidParam = z.object({ id: z.string().uuid() });

export class DeviceController {
  constructor(private readonly deviceService: DeviceService) {}

  register = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const body = registerDeviceSchema.parse(req.body);
      const device = await this.deviceService.registerDevice({
        userId: req.auth!.userId,
        ...body,
      });
      res.status(201).json({ device });
    } catch (err) {
      next(err);
    }
  };

  list = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const includeRevoked = req.query.includeRevoked === 'true';
      const devices = await this.deviceService.listDevices(req.auth!.userId, includeRevoked);
      res.status(200).json({ devices });
    } catch (err) {
      next(err);
    }
  };

  update = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const { id } = uuidParam.parse(req.params);
      const body = updateDeviceSchema.parse(req.body);
      const device = await this.deviceService.updateDevice({
        userId: req.auth!.userId,
        deviceId: id,
        ...body,
      });
      res.status(200).json({ device });
    } catch (err) {
      next(err);
    }
  };

  revoke = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const { id } = uuidParam.parse(req.params);
      const device = await this.deviceService.revokeDevice(req.auth!.userId, id);
      res.status(200).json({ device, revoked: true });
    } catch (err) {
      next(err);
    }
  };

  getKeyEnvelopes = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const { id } = uuidParam.parse(req.params);
      const envelopes = await this.deviceService.getKeyEnvelopes(req.auth!.userId, id);
      res.status(200).json({ envelopes });
    } catch (err) {
      next(err);
    }
  };

  rotateKeys = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const body = rotateKeyEnvelopesSchema.parse(req.body);
      const envelopes = await this.deviceService.rotateKeyEnvelopes({
        userId: req.auth!.userId,
        ...body,
      });
      res.status(200).json({ envelopes });
    } catch (err) {
      next(err);
    }
  };
}
