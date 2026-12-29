package co.freellmapi.local;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public class NodeServerService extends Service {
    public static final String ACTION_START = "co.freellmapi.local.START";
    public static final String ACTION_STOP = "co.freellmapi.local.STOP";
    private static final String CHANNEL_ID = "freellmapi_server";
    private static final int NOTIFICATION_ID = 1001;
    private static final String APP_VERSION = "0.16.91";

    public interface Listener {
        void onStatusChanged(String status, int port, String token, String error);
    }

    private static final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private static volatile String currentStatus = "STOPPED";
    private static volatile int currentPort = 0;
    private static volatile String currentToken = "";
    private static volatile String currentError = "";

    private Process nodeProcess;
    private Thread serverThread;
    private PowerManager.WakeLock wakeLock;
    private volatile boolean stopping = false;

    public static void addListener(Listener l) {
        listeners.addIfAbsent(l);
        l.onStatusChanged(currentStatus, currentPort, currentToken, currentError);
    }

    public static void removeListener(Listener l) {
        listeners.remove(l);
    }

    public static String getCurrentToken() {
        return currentToken;
    }

    private static void notifyState(String status, int port, String token, String error) {
        currentStatus = status;
        currentPort = port;
        currentToken = token;
        currentError = error;
        for (Listener l : listeners) {
            l.onStatusChanged(status, port, token, error);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopServerAndService();
            return START_NOT_STICKY;
        }

        startInForeground("Starting local FreeLLMAPI server...");

        if (nodeProcess == null || !nodeProcess.isAlive()) {
            stopping = false;
            startServerAsync();
        }
        return START_STICKY;
    }

    private void startInForeground(String text) {
        Notification notification = buildNotification(text);
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private Notification buildNotification(String text) {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPending = PendingIntent.getActivity(
                this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent stopIntent = new Intent(this, NodeServerService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(
                this, 1, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder builder = new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("FreeLLMAPI")
                .setContentText(text)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentIntent(openPending)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Stop", stopPending).build());
        return builder.build();
    }

    private void updateNotification(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIFICATION_ID, buildNotification(text));
        }
    }

    private void createNotificationChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID,
                    "FreeLLMAPI Local Server",
                    NotificationManager.IMPORTANCE_LOW
            );
            ch.setDescription("Keeps the local FreeLLMAPI router running in the background");
            nm.createNotificationChannel(ch);
        }
    }

    private void startServerAsync() {
        if (serverThread != null && serverThread.isAlive()) {
            return;
        }
        notifyState("STARTING", 0, "", "");
        serverThread = new Thread(() -> {
            try {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null && wakeLock == null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FreeLLMAPI:ServerWakeLock");
                    wakeLock.acquire();
                }

                File appDir = new File(getFilesDir(), "app");
                File dataDir = new File(getFilesDir(), "data");
                dataDir.mkdirs();

                extractBundleIfNeeded(appDir);

                String nativeLibDir = getApplicationInfo().nativeLibraryDir;
                File nodeBin = new File(nativeLibDir, "libnode_bin.so");
                if (!nodeBin.exists()) {
                    throw new IOException("Embedded Node runtime missing at " + nodeBin.getAbsolutePath());
                }

                File serverScript = new File(appDir, "server.mjs");
                File clientDist = new File(appDir, "client-dist");
                File certPem = new File(appDir, "cert.pem");

                ProcessBuilder pb = new ProcessBuilder(
                        nodeBin.getAbsolutePath(),
                        serverScript.getAbsolutePath()
                );
                pb.directory(appDir);
                pb.redirectErrorStream(true);

                Map<String, String> env = pb.environment();
                env.clear();
                env.put("PATH", "/system/bin");
                env.put("LD_LIBRARY_PATH", nativeLibDir);
                env.put("HOME", dataDir.getAbsolutePath());
                env.put("TMPDIR", getCacheDir().getAbsolutePath());
                env.put("SSL_CERT_FILE", certPem.getAbsolutePath());
                env.put("NODE_EXTRA_CA_CERTS", certPem.getAbsolutePath());
                env.put("FREEAPI_DATA_DIR", dataDir.getAbsolutePath());
                env.put("CLIENT_DIST", clientDist.getAbsolutePath());
                env.put("HOST", "127.0.0.1");
                env.put("PORT", "3001");
                env.put("FREEAPI_DESKTOP", "1");

                nodeProcess = pb.start();

                File logFile = new File(getFilesDir(), "server.log");
                StringBuilder recentLog = new StringBuilder();
                try (PrintWriter logWriter = new PrintWriter(new FileWriter(logFile, false));
                     BufferedReader reader = new BufferedReader(
                             new InputStreamReader(nodeProcess.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        logWriter.println(line);
                        logWriter.flush();
                        if (recentLog.length() > 4000) {
                            recentLog.delete(0, recentLog.length() - 2000);
                        }
                        recentLog.append(line).append('\n');

                        if (line.startsWith("FREELLMAPI_READY:")) {
                            String[] parts = line.split(":", 3);
                            if (parts.length == 3) {
                                int port = Integer.parseInt(parts[1].trim());
                                String token = parts[2].trim();
                                updateNotification("Running on http://127.0.0.1:" + port);
                                notifyState("READY", port, token, "");
                            }
                        }
                    }
                }

                int exitCode = nodeProcess.waitFor();
                if (!stopping) {
                    notifyState("ERROR", 0, "", "Server exited (" + exitCode + "):\n" + recentLog);
                    updateNotification("Server stopped (exit " + exitCode + ")");
                }
            } catch (Exception e) {
                if (!stopping) {
                    notifyState("ERROR", 0, "", e.getClass().getSimpleName() + ": " + e.getMessage());
                    updateNotification("Server failed to start");
                }
            }
        }, "FreeLLMAPI-Node");
        serverThread.start();
    }

    private void extractBundleIfNeeded(File appDir) throws IOException {
        File stamp = new File(appDir, ".version");
        if (stamp.exists()) {
            try (FileInputStream fis = new FileInputStream(stamp)) {
                byte[] buf = new byte[64];
                int len = fis.read(buf);
                if (len > 0 && APP_VERSION.equals(new String(buf, 0, len, StandardCharsets.UTF_8).trim())) {
                    return;
                }
            }
        }

        deleteRecursive(appDir);
        appDir.mkdirs();

        byte[] buffer = new byte[32768];
        try (InputStream raw = getAssets().open("freellmapi-bundle.zip");
             ZipInputStream zis = new ZipInputStream(new BufferedInputStream(raw))) {
            ZipEntry entry;
            String canonicalRoot = appDir.getCanonicalPath() + File.separator;
            while ((entry = zis.getNextEntry()) != null) {
                File outFile = new File(appDir, entry.getName());
                String canonicalOut = outFile.getCanonicalPath();
                if (!canonicalOut.startsWith(canonicalRoot) && !canonicalOut.equals(appDir.getCanonicalPath())) {
                    throw new IOException("Blocked zip path traversal: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    outFile.mkdirs();
                } else {
                    File parent = outFile.getParentFile();
                    if (parent != null) parent.mkdirs();
                    try (FileOutputStream fos = new FileOutputStream(outFile)) {
                        int n;
                        while ((n = zis.read(buffer)) != -1) {
                            fos.write(buffer, 0, n);
                        }
                    }
                }
                zis.closeEntry();
            }
        }

        try (FileOutputStream fos = new FileOutputStream(stamp)) {
            fos.write(APP_VERSION.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void deleteRecursive(File f) {
        if (!f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursive(child);
                }
            }
        }
        f.delete();
    }

    private void stopServerAndService() {
        stopping = true;
        if (nodeProcess != null) {
            nodeProcess.destroy();
            nodeProcess = null;
        }
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
            wakeLock = null;
        }
        notifyState("STOPPED", 0, "", "");
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        stopping = true;
        if (nodeProcess != null) {
            nodeProcess.destroy();
            nodeProcess = null;
        }
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
            wakeLock = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
