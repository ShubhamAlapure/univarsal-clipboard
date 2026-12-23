import { NextFunction, Request, Response } from 'express';
import { z } from 'zod';
import { ClipboardService } from '../services/clipboardService.js';
import {
  ackSyncSchema,
  bulkDeleteClipboardSchema,
  createClipboardItemSchema,
  listClipboardQuerySchema,
  updateClipboardItemSchema,
} from '../validation/schemas.js';

const uuidParam = z.object({ id: z.string().uuid() });

export class ClipboardController {
  constructor(private readonly clipboardService: ClipboardService) {}

  create = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const body = createClipboardItemSchema.parse(req.body);
      const result = await this.clipboardService.createTextItem({
        userId: req.auth!.userId,
        device: req.device!,
        ...body,
      });
      res.status(result.deduplicated ? 200 : 201).json(result);
    } catch (err) {
      next(err);
    }
  };

  list = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const q = listClipboardQuerySchema.parse(req.query);
      const result = await this.clipboardService.listItems({
        userId: req.auth!.userId,
        contentType: q.type,
        deviceId: q.deviceId,
        pinned: q.pinned === undefined ? undefined : q.pinned === 'true',
        favorite: q.favorite === undefined ? undefined : q.favorite === 'true',
        since: q.since,
        limit: q.limit,
        offset: q.offset,
      });
      res.status(200).json({
        items: result.items,
        pagination: {
          total: result.total,
          limit: q.limit,
          offset: q.offset,
        },
      });
    } catch (err) {
      next(err);
    }
  };

  getOne = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const { id } = uuidParam.parse(req.params);
      const item = await this.clipboardService.getItem(req.auth!.userId, id);
      res.status(200).json({ item });
    } catch (err) {
      next(err);
    }
  };

  update = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const { id } = uuidParam.parse(req.params);
      const body = updateClipboardItemSchema.parse(req.body);
      const deviceId = typeof req.headers['x-device-id'] === 'string' ? req.headers['x-device-id'] : undefined;
      const item = await this.clipboardService.updateItem({
        userId: req.auth!.userId,
        deviceId,
        itemId: id,
        ...body,
      });
      res.status(200).json({ item });
    } catch (err) {
      next(err);
    }
  };

  deleteOne = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const { id } = uuidParam.parse(req.params);
      const deviceId = typeof req.headers['x-device-id'] === 'string' ? req.headers['x-device-id'] : undefined;
      await this.clipboardService.deleteItem(req.auth!.userId, id, deviceId);
      res.status(200).json({ deleted: true, id });
    } catch (err) {
      next(err);
    }
  };

  bulkDelete = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const body = bulkDeleteClipboardSchema.parse(req.body);
      const deviceId = typeof req.headers['x-device-id'] === 'string' ? req.headers['x-device-id'] : undefined;
      const result = await this.clipboardService.bulkDeleteItems(req.auth!.userId, body.ids, deviceId);
      res.status(200).json(result);
    } catch (err) {
      next(err);
    }
  };

  clearAll = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const includePinned = req.query.includePinned === 'true';
      const deviceId = typeof req.headers['x-device-id'] === 'string' ? req.headers['x-device-id'] : undefined;
      const result = await this.clipboardService.clearHistory(req.auth!.userId, includePinned, deviceId);
      res.status(200).json(result);
    } catch (err) {
      next(err);
    }
  };

  ackSync = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const body = ackSyncSchema.parse(req.body);
      const state = await this.clipboardService.acknowledgeSync({
        userId: req.auth!.userId,
        deviceId: req.device!.id,
        ...body,
      });
      res.status(200).json({ syncState: state });
    } catch (err) {
      next(err);
    }
  };
}
