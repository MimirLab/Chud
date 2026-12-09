package app.chud.android;

import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.*;
import android.os.Process;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.net.InetAddress;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicLong;

/** Standalone test-APK process: no target-APK, Kotlin, provider or native-decoder dependencies. */
public final class ImageFaultService extends Service {
    private final AtomicLong active = new AtomicLong();
    private final ExecutorService jobs = Executors.newSingleThreadExecutor();
    private final IBinder binder = new Binder() {
        @Override protected boolean onTransact(int code, Parcel input, Parcel reply, int flags) throws RemoteException {
            if (code != IBinder.FIRST_CALL_TRANSACTION && code != IBinder.FIRST_CALL_TRANSACTION + 1)
                return super.onTransact(code, input, reply, flags);
            input.enforceInterface("app.chud.image.v1");
            final long id = input.readLong();
            if (code == IBinder.FIRST_CALL_TRANSACTION + 1) {
                if (active.get() == id) Process.killProcess(Process.myPid());
                return true;
            }
            final int length = input.readInt();
            final ParcelFileDescriptor source = input.readFileDescriptor();
            final ParcelFileDescriptor output = input.readFileDescriptor();
            if (source == null || output == null || length < 1 || length > 256) {
                close(source); close(output); return true;
            }
            active.set(id);
            jobs.execute(() -> {
                try {
                    final byte[] bytes = new byte[length];
                    try (DataInputStream stream = new DataInputStream(new ParcelFileDescriptor.AutoCloseInputStream(source))) {
                        stream.readFully(bytes);
                    }
                    final String mode = new String(bytes, StandardCharsets.UTF_8);
                    int color = Color.BLUE;
                    boolean fileDenied = false;
                    boolean networkDenied = false;
                    int fileErrno = 0;
                    int networkErrno = 0;
                    if (mode.startsWith("ACCESS:")) {
                        final String[] access = mode.split(":", 3);
                        // Fixture-only explicit canary path, never a production decoder path API.
                        try { Os.close(Os.open(access[2], OsConstants.O_RDONLY, 0)); }
                        catch (ErrnoException failure) { fileErrno = failure.errno; fileDenied = denied(failure) || failure.errno == OsConstants.ENOENT; }
                        java.io.FileDescriptor socket = null;
                        try {
                            socket = Os.socket(OsConstants.AF_INET, OsConstants.SOCK_STREAM, 0);
                            Os.connect(socket, InetAddress.getByAddress(new byte[]{127,0,0,1}), Integer.parseInt(access[1]));
                        } catch (ErrnoException failure) { networkErrno = failure.errno; networkDenied = denied(failure); }
                        finally { if (socket != null) try { Os.close(socket); } catch (ErrnoException ignored) { } }
                    }
                    try (DataOutputStream wire = new DataOutputStream(new ParcelFileDescriptor.AutoCloseOutputStream(output))) {
                        wire.writeInt(0x43484931); wire.writeLong("WRONG_ID".equals(mode) ? id + 1 : id);
                        wire.writeInt("APPLICATION_UID".equals(mode) ? 10000 : Process.myUid()); wire.writeInt(Process.myPid());
                        wire.writeBoolean(!"NETWORK".equals(mode) && checkSelfPermission(android.Manifest.permission.INTERNET) != PackageManager.PERMISSION_GRANTED);
                        wire.writeInt("STATUS".equals(mode) ? 1 : 0);
                        wire.writeInt("OVERSIZED".equals(mode) ? Integer.MAX_VALUE : 2); wire.writeInt(2);
                        wire.writeInt("LENGTH".equals(mode) ? Integer.MAX_VALUE : 16);
                        wire.flush(); // A received identity proves the stall actually dispatched.
                        if ("HANG".equals(mode)) { Thread.sleep(90_000); return; }
                        if ("TRUNCATED".equals(mode)) wire.write(new byte[3]);
                        else for (int i = 0; i < 4; i++) wire.writeInt(mode.startsWith("ACCESS:") ?
                            (i == 0 ? (fileDenied ? Color.GREEN : Color.RED) : i == 1 ? (networkDenied ? Color.GREEN : Color.RED) :
                                Color.rgb(fileErrno & 255, networkErrno & 255, 0)) : color);
                        if ("TRAILING".equals(mode)) wire.write(1);
                    }
                } catch (Exception ignored) { }
                finally { close(source); close(output); active.compareAndSet(id, 0); }
            });
            return true;
        }
    };
    private static boolean denied(ErrnoException error) { return error.errno == OsConstants.EACCES || error.errno == OsConstants.EPERM; }
    private static void close(ParcelFileDescriptor fd) { if (fd != null) try { fd.close(); } catch (IOException ignored) { } }
    @Override public IBinder onBind(Intent intent) { return binder; }
    @Override public void onDestroy() { jobs.shutdownNow(); super.onDestroy(); Process.killProcess(Process.myPid()); }
}
