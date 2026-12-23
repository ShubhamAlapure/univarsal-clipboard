import { NextFunction, Request, Response } from 'express';
import { createRemoteJWKSet, importSPKI, jwtVerify, KeyLike } from 'jose';
import { SupabaseClient } from '@supabase/supabase-js';
import { z } from 'zod';
import { AppConfig } from '../config/env.js';
import { AuthContext, Device } from '../types/domain.js';
import { ForbiddenError, UnauthorizedError } from '../utils/errors.js';
import { ProfileRepository } from '../repositories/profileRepository.js';
import { DeviceRepository } from '../repositories/deviceRepository.js';

declare global {
  namespace Express {
    interface Request {
      auth?: AuthContext;
      device?: Device;
    }
  }
}

const uuidCheck = z.string().uuid();

export interface TokenVerifier {
  verify(token: string): Promise<AuthContext>;
}

export class SupabaseTokenVerifier implements TokenVerifier {
  private readonly jwks: ReturnType<typeof createRemoteJWKSet> | null;
  private localPublicKeyPromise: Promise<KeyLike> | null = null;

  constructor(
    private readonly config: AppConfig,
    private readonly supabaseAdmin: SupabaseClient | null,
    private readonly customLocalPublicKey?: KeyLike,
  ) {
    this.jwks = config.SUPABASE_URL
      ? createRemoteJWKSet(new URL(`${config.SUPABASE_URL.replace(/\/$/, '')}/auth/v1/.well-known/jwks.json`))
      : null;

    if (config.LOCAL_DEV_JWT_PUBLIC_KEY_PEM) {
      const normalized = config.LOCAL_DEV_JWT_PUBLIC_KEY_PEM.replace(/\\n/g, '\n');
      this.localPublicKeyPromise = importSPKI(normalized, 'ES256').catch(() =>
        importSPKI(normalized, 'RS256'),
      );
    }
  }

  async verify(token: string): Promise<AuthContext> {
    if (!token || token.length > 8192) {
      throw new UnauthorizedError('Missing or malformed bearer token', 'INVALID_TOKEN');
    }

    if (this.config.AUTH_MODE === 'local-dev') {
      return this.verifyLocalDevJwt(token);
    }

    // Production / Supabase mode: try asymmetric JWKS verification first
    if (this.jwks) {
      try {
        const expectedIssuer = `${this.config.SUPABASE_URL!.replace(/\/$/, '')}/auth/v1`;
        const { payload } = await jwtVerify(token, this.jwks, {
          issuer: expectedIssuer,
        });
        return this.extractAuthContext(payload);
      } catch {
        // Fall through to symmetric or Auth server check
      }
    }

    if (this.config.SUPABASE_JWT_SECRET) {
      try {
        const secret = new TextEncoder().encode(this.config.SUPABASE_JWT_SECRET);
        const { payload } = await jwtVerify(token, secret, { algorithms: ['HS256'] });
        return this.extractAuthContext(payload);
      } catch {
        throw new UnauthorizedError('Invalid or expired access token', 'INVALID_TOKEN');
      }
    }

    if (this.supabaseAdmin) {
      const { data, error } = await this.supabaseAdmin.auth.getUser(token);
      if (error || !data.user) {
        throw new UnauthorizedError('Invalid or expired access token', 'INVALID_TOKEN');
      }
      if (data.user.is_anonymous) {
        throw new ForbiddenError('Anonymous sessions are not allowed', 'ANONYMOUS_FORBIDDEN');
      }
      return {
        userId: data.user.id,
        email: data.user.email ?? '',
        role: data.user.role ?? 'authenticated',
      };
    }

    throw new UnauthorizedError('Authentication backend is not configured', 'AUTH_NOT_CONFIGURED');
  }

  private async verifyLocalDevJwt(token: string): Promise<AuthContext> {
    const key =
      this.customLocalPublicKey ?? (this.localPublicKeyPromise ? await this.localPublicKeyPromise : null);

    if (key) {
      try {
        const { payload } = await jwtVerify(token, key, {
          issuer: 'universal-sync-local',
        });
        return this.extractAuthContext(payload);
      } catch {
        throw new UnauthorizedError('Invalid or expired local-dev token', 'INVALID_TOKEN');
      }
    }

    if (this.config.SUPABASE_JWT_SECRET) {
      try {
        const secret = new TextEncoder().encode(this.config.SUPABASE_JWT_SECRET);
        const { payload } = await jwtVerify(token, secret, { algorithms: ['HS256'] });
        return this.extractAuthContext(payload);
      } catch {
        throw new UnauthorizedError('Invalid or expired access token', 'INVALID_TOKEN');
      }
    }

    throw new UnauthorizedError('No verification key configured for local-dev mode', 'AUTH_NOT_CONFIGURED');
  }

  private extractAuthContext(payload: Record<string, unknown>): AuthContext {
    const sub = typeof payload.sub === 'string' ? payload.sub : '';
    const parsedId = uuidCheck.safeParse(sub);
    if (!parsedId.success) {
      throw new UnauthorizedError('Token subject is not a valid user UUID', 'INVALID_TOKEN_SUB');
    }
    const role = typeof payload.role === 'string' ? payload.role : '';
    if (role !== 'authenticated') {
      throw new ForbiddenError('Authenticated role required', 'ROLE_FORBIDDEN');
    }
    if (payload.is_anonymous === true) {
      throw new ForbiddenError('Anonymous sessions are not permitted', 'ANONYMOUS_FORBIDDEN');
    }
    const email = typeof payload.email === 'string' ? payload.email : '';
    const sessionId = typeof payload.session_id === 'string' ? payload.session_id : undefined;

    return {
      userId: parsedId.data,
      email,
      role,
      sessionId,
    };
  }
}

export function createAuthMiddleware(
  verifier: TokenVerifier,
  profileRepo: ProfileRepository,
  config: AppConfig,
) {
  return async (req: Request, _res: Response, next: NextFunction): Promise<void> => {
    try {
      const header = req.headers.authorization;
      if (!header || !header.startsWith('Bearer ')) {
        throw new UnauthorizedError('Missing Bearer authorization header', 'MISSING_AUTH_HEADER');
      }
      const token = header.slice(7).trim();
      const auth = await verifier.verify(token);

      // Ensure user profile & settings exist (creates auth.users stub in local-dev mode only)
      await profileRepo.ensureProfile({
        userId: auth.userId,
        email: auth.email || `${auth.userId}@local.universalsync`,
        createAuthUserIfLocalDev: config.AUTH_MODE === 'local-dev',
      });

      req.auth = auth;
      next();
    } catch (error) {
      next(error);
    }
  };
}

export function createActiveDeviceMiddleware(deviceRepo: DeviceRepository) {
  return async (req: Request, _res: Response, next: NextFunction): Promise<void> => {
    try {
      if (!req.auth) {
        throw new UnauthorizedError('Authentication required', 'UNAUTHORIZED');
      }
      const deviceIdHeader = req.headers['x-device-id'];
      const deviceId = typeof deviceIdHeader === 'string' ? deviceIdHeader.trim() : '';
      const parsed = uuidCheck.safeParse(deviceId);
      if (!parsed.success) {
        throw new ForbiddenError('Valid X-Device-Id header is required', 'DEVICE_HEADER_REQUIRED');
      }

      const device = await deviceRepo.findByIdForUser(parsed.data, req.auth.userId);
      if (!device) {
        throw new ForbiddenError('Device is not registered to this account', 'DEVICE_NOT_FOUND');
      }
      if (!device.isActive) {
        throw new ForbiddenError('Device access has been revoked', 'DEVICE_REVOKED');
      }

      req.device = device;
      void deviceRepo.touchLastSeen(device.id, req.auth.userId).catch(() => undefined);
      next();
    } catch (error) {
      next(error);
    }
  };
}
