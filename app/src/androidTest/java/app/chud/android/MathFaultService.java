package app.chud.android;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicLong;

/** Standalone test-APK process: deliberately has no target-APK/Kotlin/native dependencies. */
public final class MathFaultService extends Service {
    private final AtomicLong active = new AtomicLong();
    private final ExecutorService jobs = Executors.newSingleThreadExecutor();
    private ParcelFileDescriptor held;
    private final IBinder binder = new Binder() {
        @Override protected boolean onTransact(int code, Parcel input, Parcel reply, int flags) {
            input.enforceInterface("app.chud.math.v1");
            final long id = input.readLong();
            if (code == IBinder.FIRST_CALL_TRANSACTION + 1) {
                if (active.get() == id) Process.killProcess(Process.myPid());
                return true;
            }
            if (code != IBinder.FIRST_CALL_TRANSACTION) return false;
            final String formula = input.readString();
            input.readInt(); input.readInt();
            final ParcelFileDescriptor output = input.readFileDescriptor();
            if (formula == null || output == null) return false;
            active.set(id);
            if ("STALL".equals(formula)) held = output;
            else jobs.execute(() -> {
                try (DataOutputStream wire = new DataOutputStream(new ParcelFileDescriptor.AutoCloseOutputStream(output))) {
                    wire.writeInt(0x43484d31); wire.writeLong(id);
                    wire.writeInt(Process.myUid()); wire.writeInt(Process.myPid()); wire.writeBoolean(true);
                    wire.writeInt(0);
                    if ("OVERSIZED".equals(formula)) wire.writeInt(512 * 1024 + 1);
                    else {
                        byte[] bytes = "{\"width\":1,\"height\":1,\"depth\":0,\"items\":[]}".getBytes(StandardCharsets.UTF_8);
                        wire.writeInt(bytes.length); wire.write(bytes);
                    }
                    active.compareAndSet(id, 0);
                } catch (Exception ignored) {} finally { active.compareAndSet(id, 0); }
            });
            if (reply != null) reply.writeInt(0x43484d31);
            return true;
        }
    };
    @Override public IBinder onBind(Intent intent) { return binder; }
    @Override public void onDestroy() {
        if (held != null) try { held.close(); } catch (Exception ignored) {}
        jobs.shutdownNow(); super.onDestroy(); Process.killProcess(Process.myPid());
    }
}
