package com.angelokimhui.hyperios;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Minimal host-side client for iDroid iKernel's panel link (kernel/hostlink.h).
 * Server -> client: 'IDPW' power/refresh/brightness and 'IDFB' RGBA frames.
 * Client -> server: 'IDTM' time + 'IDTC' touch and 'IDKY' phone button records.
 * Implemented from the protocol description; no iDroid source is copied.
 */
final class PanelLinkClient {
    static final int PORT = 27042;
    static final int PHASE_DOWN = 0;
    static final int PHASE_MOVE = 1;
    static final int PHASE_UP = 2;
    static final int PHASE_CANCEL = 3;
    static final int PAGE_CONSUMER = 0x0C;
    static final int USAGE_POWER = 0x30;
    static final int USAGE_VOLUME_UP = 0xE9;
    static final int USAGE_VOLUME_DOWN = 0xEA;

    private static final int MAGIC_FRAME = 0x42464449;        // 'IDFB'
    private static final int MAGIC_POWER = 0x57504449;        // 'IDPW'
    private static final int MAGIC_TOUCH = 0x43544449;        // 'IDTC'
    private static final int MAGIC_KEY = 0x594B4449;          // 'IDKY'
    private static final int MAGIC_TIME = 0x4D544449;         // 'IDTM'
    private static final int MAGIC_CURSOR_IMAGE = 0x42434449; // 'IDCB' (not opted in)
    private static final int MAGIC_COLOR_MATRIX = 0x58434449; // 'IDCX' (not opted in)
    private static final long MAX_FRAME_BYTES = 64L * 1024 * 1024;

    interface Listener {
        /** Called on the reader thread; rgba is reused, copy before returning if keeping it. */
        void onFrame(int width, int height, byte[] rgba);

        void onPower(boolean on, int refreshHz, int brightnessPercent);

        void onConnection(boolean connected, String reason);
    }

    private final Listener listener;
    private final Object writeLock = new Object();
    private volatile boolean running;
    private volatile Socket socket;
    private OutputStream output;
    private Thread thread;
    private byte[] frameBuffer;
    private byte[] scratch;

    PanelLinkClient(Listener listener) {
        this.listener = listener;
    }

    void start() {
        if (running) {
            return;
        }
        running = true;
        thread = new Thread(this::connectLoop, "panel-link");
        thread.setDaemon(true);
        thread.start();
    }

    void stop() {
        running = false;
        closeSocket();
        Thread t = thread;
        if (t != null) {
            t.interrupt();
        }
    }

    private void closeSocket() {
        Socket s;
        synchronized (writeLock) {
            s = socket;
            socket = null;
            output = null;
        }
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
                // Closing anyway.
            }
        }
    }

    private boolean write(byte[] data) {
        synchronized (writeLock) {
            if (output == null) {
                return false;
            }
            try {
                output.write(data);
                output.flush();
                return true;
            } catch (IOException e) {
                return false;
            }
        }
    }

    boolean sendTouch(int finger, int phase, float x, float y) {
        ByteBuffer buffer = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN);
        buffer.putInt(MAGIC_TIME).putLong(System.nanoTime()).putLong(0L);
        buffer.putInt(MAGIC_TOUCH).putInt(finger).putInt(phase).putFloat(x).putFloat(y);
        return write(buffer.array());
    }

    boolean sendKey(int usage, boolean down) {
        ByteBuffer buffer = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN);
        buffer.putInt(MAGIC_TIME).putLong(System.nanoTime()).putLong(0L);
        buffer.putInt(MAGIC_KEY).putInt(PAGE_CONSUMER).putInt(usage).putInt(down ? 1 : 0).putInt(0);
        return write(buffer.array());
    }

    private void connectLoop() {
        while (running) {
            boolean notified = false;
            String reason = "disconnected";
            try {
                Socket s = new Socket();
                s.connect(new InetSocketAddress("127.0.0.1", PORT), 1000);
                s.setTcpNoDelay(true);
                synchronized (writeLock) {
                    if (!running) {
                        s.close();
                        return;
                    }
                    socket = s;
                    output = s.getOutputStream();
                }
                notified = true;
                listener.onConnection(true, null);
                readLoop(s.getInputStream());
            } catch (Exception e) {
                reason = e.getMessage() == null ? e.toString() : e.getMessage();
            } finally {
                closeSocket();
                if (notified && running) {
                    listener.onConnection(false, reason);
                }
            }
            if (!running) {
                break;
            }
            try {
                Thread.sleep(600);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void readLoop(InputStream in) throws IOException {
        byte[] header = new byte[16];
        while (running) {
            readFully(in, header, 16);
            ByteBuffer h = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
            int magic = h.getInt();
            int a = h.getInt();
            int b = h.getInt();
            int c = h.getInt();
            if (magic == MAGIC_FRAME) {
                if (a <= 0 || b <= 0 || a > 8192 || b > 8192) {
                    throw new IOException("invalid frame size " + a + "x" + b);
                }
                long size = (long) a * (long) b * 4L;
                if (size > MAX_FRAME_BYTES) {
                    throw new IOException("frame too large");
                }
                if (frameBuffer == null || frameBuffer.length != (int) size) {
                    frameBuffer = new byte[(int) size];
                }
                readFully(in, frameBuffer, (int) size);
                listener.onFrame(a, b, frameBuffer);
            } else if (magic == MAGIC_POWER) {
                int level = c > 0 && c <= 65537 ? (int) (((long) (c - 1) * 100L + 32768L) / 65536L) : -1;
                listener.onPower(a != 0, b, level);
            } else if (magic == MAGIC_CURSOR_IMAGE) {
                if (a > 0 && b > 0 && a <= 1024 && b <= 1024) {
                    skipFully(in, (long) a * b * 4L);
                }
            } else if (magic == MAGIC_COLOR_MATRIX) {
                skipFully(in, 36);
            }
            // Other server messages (IDSR, IDKL, IDGL, IDGC, IDGE, IDGV, IDCP, IDTS) are 16 bytes only.
        }
    }

    private static void readFully(InputStream in, byte[] buffer, int length) throws IOException {
        int offset = 0;
        while (offset < length) {
            int read = in.read(buffer, offset, length - offset);
            if (read < 0) {
                throw new IOException("panel link closed");
            }
            offset += read;
        }
    }

    private void skipFully(InputStream in, long length) throws IOException {
        if (scratch == null) {
            scratch = new byte[8192];
        }
        long left = length;
        while (left > 0) {
            int read = in.read(scratch, 0, (int) Math.min(scratch.length, left));
            if (read < 0) {
                throw new IOException("panel link closed");
            }
            left -= read;
        }
    }
}
