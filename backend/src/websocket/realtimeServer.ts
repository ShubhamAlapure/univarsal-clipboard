import http from 'node:http';
import { WebSocketServer, WebSocket } from 'ws';
import { SupabaseClient } from '@supabase/supabase-js';
import { AppConfig } from '../config/env.js';
import { Logger } from '../utils/logger.js';
import { RealtimeBroadcastEvent } from '../types/domain.js';
import { TokenVerifier } from '../middleware/auth.js';
import { DeviceRepository } from '../repositories/deviceRepository.js';

interface ClientSocketMeta {
  ws: WebSocket;
  userId: string;
  deviceId: string;
  isAlive: boolean;
}

export class RealtimeHub {
  private readonly wss: WebSocketServer;
  private readonly userSockets = new Map<string, Set<ClientSocketMeta>>();
  private readonly deviceSockets = new Map<string, Set<ClientSocketMeta>>();
  private heartbeatTimer: NodeJS.Timeout | null = null;

  constructor(
    private readonly tokenVerifier: TokenVerifier,
    private readonly deviceRepo: DeviceRepository,
    private readonly supabaseAdmin: SupabaseClient | null,
    private readonly config: AppConfig,
    private readonly logger: Logger,
  ) {
    this.wss = new WebSocketServer({ noServer: true });
  }

  attachToServer(server: http.Server): void {
    server.on('upgrade', async (request, socket, head) => {
      try {
        const url = new URL(request.url ?? '/', `http://${request.headers.host ?? 'localhost'}`);
        if (url.pathname !== '/ws') {
          socket.write('HTTP/1.1 404 Not Found\r\n\r\n');
          socket.destroy();
          return;
        }

        const authHeader = request.headers['authorization'];
        const bearerToken =
          typeof authHeader === 'string' && authHeader.startsWith('Bearer ')
            ? authHeader.slice(7).trim()
            : url.searchParams.get('token')?.trim();
        const deviceIdHeader = request.headers['x-device-id'];
        const deviceId =
          (typeof deviceIdHeader === 'string' ? deviceIdHeader.trim() : undefined) ??
          url.searchParams.get('deviceId')?.trim();

        if (!bearerToken || !deviceId) {
          socket.write('HTTP/1.1 401 Unauthorized\r\n\r\n');
          socket.destroy();
          return;
        }

        const authCtx = await this.tokenVerifier.verify(bearerToken);
        const device = await this.deviceRepo.findByIdForUser(deviceId, authCtx.userId);
        if (!device || !device.isActive) {
          socket.write('HTTP/1.1 403 Forbidden\r\n\r\n');
          socket.destroy();
          return;
        }

        await this.deviceRepo.updateSyncState({
          deviceId: device.id,
          userId: authCtx.userId,
          connectionStatus: 'online',
        });

        this.wss.handleUpgrade(request, socket, head, (ws) => {
          this.handleAuthenticatedConnection(ws, request, {
            userId: authCtx.userId,
            deviceId: device.id,
          });
        });
      } catch (err) {
        this.logger.warn('WebSocket upgrade rejected', {
          error: err instanceof Error ? err.message : String(err),
        });
        socket.write('HTTP/1.1 401 Unauthorized\r\n\r\n');
        socket.destroy();
      }
    });

    this.heartbeatTimer = setInterval(() => {
      for (const sockets of this.userSockets.values()) {
        for (const meta of sockets) {
          if (!meta.isAlive) {
            meta.ws.terminate();
            continue;
          }
          meta.isAlive = false;
          meta.ws.ping();
        }
      }
    }, 30_000);
    this.heartbeatTimer.unref();
  }

  private handleAuthenticatedConnection(
    ws: WebSocket,
    _req: http.IncomingMessage,
    authInfo: { userId: string; deviceId: string },
  ): void {
    const meta: ClientSocketMeta = {
      ws,
      userId: authInfo.userId,
      deviceId: authInfo.deviceId,
      isAlive: true,
    };

    if (!this.userSockets.has(authInfo.userId)) {
      this.userSockets.set(authInfo.userId, new Set());
    }
    this.userSockets.get(authInfo.userId)!.add(meta);

    if (!this.deviceSockets.has(authInfo.deviceId)) {
      this.deviceSockets.set(authInfo.deviceId, new Set());
    }
    this.deviceSockets.get(authInfo.deviceId)!.add(meta);

    ws.send(
      JSON.stringify({
        event: 'connection.ready',
        userId: authInfo.userId,
        deviceId: authInfo.deviceId,
        timestamp: new Date().toISOString(),
      }),
    );

    ws.on('pong', () => {
      meta.isAlive = true;
    });

    ws.on('message', async (raw) => {
      try {
        const msg = JSON.parse(raw.toString('utf8')) as {
          type?: string;
          lastReceivedEventId?: string;
          connectionStatus?: 'online' | 'syncing' | 'paused';
        };

        if (msg.type === 'ping') {
          ws.send(JSON.stringify({ type: 'pong', timestamp: new Date().toISOString() }));
          return;
        }

        if (msg.type === 'sync.ack') {
          await this.deviceRepo.updateSyncState({
            deviceId: authInfo.deviceId,
            userId: authInfo.userId,
            lastReceivedEventId: msg.lastReceivedEventId,
            connectionStatus: msg.connectionStatus ?? 'online',
          });
        }
      } catch {
        // Ignore malformed client frames without tearing down socket
      }
    });

    ws.on('close', () => {
      this.removeSocket(meta);
      void this.deviceRepo
        .updateSyncState({
          deviceId: authInfo.deviceId,
          userId: authInfo.userId,
          connectionStatus: 'offline',
        })
        .catch(() => undefined);
    });
  }

  private removeSocket(meta: ClientSocketMeta): void {
    const uSet = this.userSockets.get(meta.userId);
    if (uSet) {
      uSet.delete(meta);
      if (uSet.size === 0) this.userSockets.delete(meta.userId);
    }
    const dSet = this.deviceSockets.get(meta.deviceId);
    if (dSet) {
      dSet.delete(meta);
      if (dSet.size === 0) this.deviceSockets.delete(meta.deviceId);
    }
  }

  async broadcast(event: RealtimeBroadcastEvent): Promise<void> {
    const serialized = JSON.stringify(event);
    const sockets = this.userSockets.get(event.userId);
    if (sockets) {
      for (const meta of sockets) {
        if (meta.ws.readyState === WebSocket.OPEN) {
          meta.ws.send(serialized);
        }
      }
    }

    if (this.supabaseAdmin && this.config.SUPABASE_URL && this.config.SUPABASE_SERVICE_ROLE_KEY) {
      try {
        const topic = `user:${event.userId}:clipboard`;
        const url = `${this.config.SUPABASE_URL.replace(/\/$/, '')}/realtime/v1/api/broadcast`;
        await fetch(url, {
          method: 'POST',
          headers: {
            'Content-Type': 'application/json',
            apikey: this.config.SUPABASE_SERVICE_ROLE_KEY,
            Authorization: `Bearer ${this.config.SUPABASE_SERVICE_ROLE_KEY}`,
          },
          body: JSON.stringify({
            messages: [
              {
                topic,
                event: event.event,
                payload: event.payload,
                private: true,
              },
            ],
          }),
        });
      } catch (err) {
        this.logger.warn('Supabase Realtime broadcast relay failed', {
          error: err instanceof Error ? err.message : String(err),
        });
      }
    }
  }

  disconnectDevice(deviceId: string, reason = 'DEVICE_REVOKED'): void {
    const sockets = this.deviceSockets.get(deviceId);
    if (!sockets) return;
    for (const meta of [...sockets]) {
      if (meta.ws.readyState === WebSocket.OPEN) {
        meta.ws.send(
          JSON.stringify({
            event: 'device.revoked',
            userId: meta.userId,
            timestamp: new Date().toISOString(),
            payload: { deviceId, reason },
          }),
        );
        meta.ws.close(4003, reason);
      }
      this.removeSocket(meta);
    }
  }

  async close(): Promise<void> {
    if (this.heartbeatTimer) {
      clearInterval(this.heartbeatTimer);
      this.heartbeatTimer = null;
    }
    for (const sockets of this.userSockets.values()) {
      for (const meta of sockets) {
        meta.ws.terminate();
      }
    }
    this.userSockets.clear();
    this.deviceSockets.clear();
    await new Promise<void>((resolve) => this.wss.close(() => resolve()));
  }
}
