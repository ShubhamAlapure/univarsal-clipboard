import { NextFunction, Request, Response } from 'express';
import { AuthService } from '../services/authService.js';

export class AuthController {
  constructor(private readonly authService: AuthService) {}

  me = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const data = await this.authService.getMe(req.auth!.userId);
      res.status(200).json(data);
    } catch (err) {
      next(err);
    }
  };

  deleteAccount = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      await this.authService.deleteAccount(req.auth!.userId);
      res.status(200).json({ deleted: true });
    } catch (err) {
      next(err);
    }
  };
}
