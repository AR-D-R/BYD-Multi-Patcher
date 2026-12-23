import android.content.Context;

import com.iternio.abrpapp.aivi.AiviDirectTelemetry;

import java.io.IOException;
import java.io.InputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * ABRP 8.0.4 R8-obfuscated OkHttp bridge.
 *
 * The classes g47/f47/zm8/ve8/z35/zp8/dj4/dq8/gn0/tpc/ne8/uy/t0c/aw7 are compile-time
 * stubs for ABRP 8.0.4's obfuscated OkHttp/Okio classes supplied by the real ABRP DEX at
 * runtime. This class stays in the default package so it can reference those obfuscated
 * descriptors directly.
 */
public final class AiviBydHttpHook {
    private static final long UPDATE_INTERVAL_MS = 2_000L;
    private static volatile boolean installed;

    private AiviBydHttpHook() {}

    public static synchronized void install(final Context context) {
        if (installed) return;
        final Context app = context.getApplicationContext();
        try {
            Class<?> provider = Class.forName("com.facebook.react.modules.network.OkHttpClientProvider");
            final Method createBuilder = provider.getMethod("createClientBuilder", Context.class);
            Class<?> factoryInterface = Class.forName("com.facebook.react.modules.network.OkHttpClientFactory");
            Object factory = Proxy.newProxyInstance(
                    factoryInterface.getClassLoader(),
                    new Class<?>[]{factoryInterface},
                    new InvocationHandler() {
                        @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                            if ("createNewNetworkModuleClient".equals(method.getName())
                                    && (args == null || args.length == 0)) {
                                f47 builder = (f47) createBuilder.invoke(null, app);
                                builder.c.add(new BydTelemetryInterceptor(app));
                                return new g47(builder);
                            }
                            if (method.getDeclaringClass() == Object.class) {
                                if ("toString".equals(method.getName())) return "AiviOkHttpClientFactory";
                                if ("hashCode".equals(method.getName())) return System.identityHashCode(proxy);
                                if ("equals".equals(method.getName())) return proxy == (args == null ? null : args[0]);
                            }
                            return null;
                        }
                    });
            Method setFactory = provider.getMethod("setOkHttpClientFactory", factoryInterface);
            setFactory.invoke(null, factory);
            installed = true;
        } catch (Throwable ignored) {
            // Production build intentionally does not emit ABRP runtime diagnostics.
        }
    }

    private static final class BydTelemetryInterceptor implements z35 {
        private final Context context;

        BydTelemetryInterceptor(Context context) {
            this.context = context;
        }

        @Override public zp8 intercept(y35 chain) {
            ve8 real = (ve8) chain;
            zm8 request = real.e;
            String method = request.b;
            String url = String.valueOf(request.a);
            if (!AiviDirectTelemetry.isTelemetryStream(method, url)) {
                return real.b(request);
            }
            List<Long> vehicleIds = AiviDirectTelemetry.parseVehicleIds(url);
            if (vehicleIds.size() != 1) {
                return real.b(request);
            }

            PipedOutputStream output;
            InputStream input;
            try {
                PipedInputStream piped = new PipedInputStream(16 * 1024);
                output = new PipedOutputStream(piped);
                input = piped;
            } catch (IOException impossible) {
                return real.b(request);
            }

            Thread writer = new Thread(new StreamWriter(context, output, vehicleIds),
                    "BYD-ABRP-Telemetry");
            writer.setDaemon(true);
            writer.start();

            uy source;
            try {
                source = tpc.c(input);
            } catch (Throwable ignored) {
                return real.b(request);
            }
            ne8 buffered = new ne8(source);
            he6 contentType = t0c.a("text/event-stream");
            dq8 body = dq8.create(buffered, contentType, -1L);
            dj4 headers = new dj4(new String[]{
                    "Content-Type", "text/event-stream",
                    "Cache-Control", "no-cache",
                    "Connection", "keep-alive"
            });
            return new zp8(request, aw7.y, "OK", 200, null, headers, body,
                    null, null, null, 0L, 0L, null);
        }
    }

    private static final class StreamWriter implements Runnable {
        private final Context context;
        private final PipedOutputStream output;
        private final List<Long> vehicleIds;

        StreamWriter(Context context, PipedOutputStream output, List<Long> vehicleIds) {
            this.context = context;
            this.output = output;
            this.vehicleIds = vehicleIds;
        }

        @Override public void run() {
            try {
                // An SSE comment opens the stream immediately even if the BYD provider is not ready yet.
                writeUtf8(": byd direct telemetry\n\n");
                while (!Thread.currentThread().isInterrupted()) {
                    AiviDirectTelemetry.SocReading reading = AiviDirectTelemetry.readSoc(context);
                    if (reading.percent != null) {
                        String time = AiviDirectTelemetry.utcNow();
                        double fraction = reading.percent / 100.0;
                        for (Long vehicleId : vehicleIds) {
                            String json = "{\"vehicleId\":" + vehicleId
                                    + ",\"soc\":{\"frac\":" + AiviDirectTelemetry.formatFraction(fraction)
                                    + ",\"time\":\"" + time
                                    + "\",\"provider\":\"TLM_API\"}}";
                            writeUtf8("data: " + json + "\n\n");
                        }
                    } else {
                        // Keep the SSE alive without making stale telemetry look fresh.
                        writeUtf8(": byd waiting for local soc\n\n");
                    }
                    Thread.sleep(UPDATE_INTERVAL_MS);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (IOException closed) {
                // Normal when ABRP closes or replaces the telemetry subscription.
            } catch (Throwable ignored) {
                // Production build intentionally does not emit ABRP runtime diagnostics.
            } finally {
                try { output.close(); } catch (IOException ignored) {}
            }
        }

        private void writeUtf8(String value) throws IOException {
            output.write(value.getBytes(StandardCharsets.UTF_8));
            output.flush();
        }
    }
}
