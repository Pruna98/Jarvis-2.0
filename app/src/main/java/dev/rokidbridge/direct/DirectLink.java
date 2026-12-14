package dev.rokidbridge.direct;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.net.Inet4Address;
import java.net.InetAddress;

import dev.rokidbridge.DirectCredentials;

/** Foreground activity bridge to Android's public Wi-Fi Direct APIs. All methods run on the main thread. */
public final class DirectLink {
    public interface Ui { void update(String message, InetAddress owner); }

    private final Context app;
    private final WifiP2pManager manager;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Ui ui;
    private WifiP2pManager.Channel channel;
    private DirectCredentials credentials;
    private String ownedNetwork;
    private boolean host, observedUp, operationAccepted, checking, foreground = true;
    private long deadline, checkStarted;
    private int generation;
    private InetAddress announced;
    private final Runnable tick = this::inspect;

    public DirectLink(Context context, Ui ui) {
        this.app = context.getApplicationContext();
        this.ui = ui;
        this.manager = (WifiP2pManager) app.getSystemService(Context.WIFI_P2P_SERVICE);
    }

    public static String permission() {
        return Build.VERSION.SDK_INT >= 33 ? Manifest.permission.NEARBY_WIFI_DEVICES : Manifest.permission.ACCESS_FINE_LOCATION;
    }

    public static String[] permissions() {
        return Build.VERSION.SDK_INT >= 33 ? new String[]{permission()}
            : new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION};
    }

    public boolean supported() {
        return manager != null && Build.VERSION.SDK_INT >= 29
            && app.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT);
    }

    public void foreground(boolean value) {
        foreground = value;
        main.removeCallbacks(tick);
        if (value && credentials != null) {
            if (!observedUp) deadline = SystemClock.elapsedRealtime() + 50_000;
            inspect();
        }
    }

    public void begin(String code, boolean isHost) {
        if (!supported()) {ui.update("Система не предоставляет Wi-Fi Direct. Используй обычный Wi-Fi или точку доступа.",null); return;}
        if (app.checkSelfPermission(permission()) != PackageManager.PERMISSION_GRANTED) {
            ui.update("Для Wi-Fi Direct нужно разрешение Android", null); return;
        }
        try {
            DirectCredentials candidate = DirectCredentials.forCode(code);
            if (channel == null) {
                channel = manager.initialize(app, Looper.getMainLooper(), () -> {
                    channel = null;
                    finish("Связь с Wi-Fi Direct потеряна. Попробуй подключиться снова.");
                });
            }
            if (channel == null) {ui.update("Wi-Fi Direct не инициализировался",null);return;}
            if (ownedNetwork != null && !ownedNetwork.equals(candidate.ssid)) {
                ui.update("Сначала отключи прежнюю прямую сеть",null);return;
            }
            ++generation;
            main.removeCallbacks(tick);
            credentials = candidate;
            host = isHost;
            observedUp = operationAccepted = checking = false;
            announced = null;
            deadline = SystemClock.elapsedRealtime() + 50_000;
            ui.update(host ? "Создаю прямую сеть…" : "Подключаюсь к телефону…", null);
            inspect();
        } catch (RuntimeException e) {
            finish("Не удалось запустить Wi-Fi Direct: " + e.getClass().getSimpleName());
        }
    }

    private void inspect() {
        if (!foreground || credentials == null || channel == null) return;
        long now = SystemClock.elapsedRealtime();
        if (checking && now - checkStarted < 5000) {main.postDelayed(tick, 1000);return;}
        if (!observedUp && now > deadline) {
            stop("Не удалось подключиться. Проверь код и Wi-Fi на обоих устройствах.");
            return;
        }
        if (checking) checking=false;
        checking=true;
        checkStarted=now;
        int attempt=generation;
        try {
            manager.requestGroupInfo(channel, group -> {
                if (attempt != generation || credentials == null) return;
                if (group == null) {
                    checking=false;
                    if (observedUp) {finish("Прямая связь прервалась. Подключись снова.");return;}
                    if (!operationAccepted) connect(attempt);
                    return;
                }
                if (!credentials.ssid.equals(group.getNetworkName())) {
                    checking=false;
                    if (!operationAccepted) finish("Устройство уже в другой сети Wi-Fi Direct. Заверши ту сессию и повтори.");
                    return;
                }
                if (group.isGroupOwner() != host) {
                    checking=false;
                    finish("Неверная роль Wi-Fi Direct. Сначала создай сеть на телефоне.");
                    return;
                }
                try {manager.requestConnectionInfo(channel, info -> {
                    if (attempt != generation || credentials == null) return;
                    checking=false;
                    if (info == null || !info.groupFormed || info.isGroupOwner != host
                            || !(info.groupOwnerAddress instanceof Inet4Address)) return;
                    InetAddress ip = info.groupOwnerAddress;
                    if (!ip.isSiteLocalAddress() && !ip.isLinkLocalAddress()) {
                        finish("Прямая сеть не вернула локальный адрес");
                        return;
                    }
                    ownedNetwork = credentials.ssid;
                    observedUp=true;
                    if (!ip.equals(announced)) {
                        announced=ip;
                        ui.update(host ? "Прямая сеть готова. Подключи очки по коду пары."
                                       : "Очки подключены к телефону напрямую",ip);
                    }
                });} catch (RuntimeException e) {
                    stop("Не удалось получить адрес Wi-Fi Direct. Проверь разрешения.");
                }
            });
        } catch (RuntimeException e) {
            finish("Wi-Fi Direct недоступен. Проверь Wi-Fi и разрешения.");
            return;
        }
        main.postDelayed(tick, 1000);
    }

    private void connect(int attempt) {
        try {
            WifiP2pConfig config = new WifiP2pConfig.Builder()
                .setNetworkName(credentials.ssid).setPassphrase(credentials.password)
                .enablePersistentMode(false).build();
            operationAccepted = true;
            ownedNetwork = credentials.ssid;
            WifiP2pManager.ActionListener callback = new WifiP2pManager.ActionListener() {
                @Override public void onSuccess() { /* Group info, not this callback, confirms the link. */ }
                @Override public void onFailure(int reason) {
                    if (attempt != generation) return;
                    String detail = reason == WifiP2pManager.P2P_UNSUPPORTED ? "устройство не поддерживает Wi-Fi Direct"
                            : reason == WifiP2pManager.BUSY ? "Wi-Fi Direct занят" : "ошибка Android " + reason;
                    stop("Не удалось подключить Wi-Fi Direct: " + detail);
                }
            };
            if (host) manager.createGroup(channel, config, callback);
            else manager.connect(channel, config, callback);
        } catch (RuntimeException e) {
            stop("Не удалось открыть Wi-Fi Direct. Проверь Wi-Fi и разрешения.");
        }
    }

    public void stop(String message) {
        String expected = ownedNetwork;
        boolean cancelClient = operationAccepted && !observedUp && !host;
        finish(message);
        if (expected == null || channel == null) return;
        if (cancelClient) try { manager.cancelConnect(channel, null); } catch (RuntimeException ignored) {}
        final int guard = generation;
        removeIfOurs(expected, guard);
        main.postDelayed(() -> removeIfOurs(expected, guard), 2500);
    }

    private void removeIfOurs(String expected, int guard) {
        if (generation != guard || channel == null) return;
        try {
            manager.requestGroupInfo(channel, group -> {
                if (generation != guard || channel == null || group == null || !expected.equals(group.getNetworkName())) return;
                try {manager.removeGroup(channel, null);} catch (RuntimeException ignored) {}
            });
        } catch (RuntimeException ignored) {}
    }

    private void finish(String message) {
        generation++;
        main.removeCallbacks(tick);
        credentials=null;
        ownedNetwork=null;
        announced=null;
        observedUp=operationAccepted=checking=false;
        ui.update(message,null);
    }

    public void close() {
        stop("Wi-Fi Direct выключен");
        int guard=generation;
        main.postDelayed(() -> {
            if (generation == guard && channel != null) {
                channel.close(); channel=null;
            }
        }, 3300);
    }
}
