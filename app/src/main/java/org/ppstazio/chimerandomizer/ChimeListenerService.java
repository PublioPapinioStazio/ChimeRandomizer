package org.ppstazio.chimerandomizer;

import android.app.NotificationChannel;
import android.os.Handler;
import android.os.HandlerThread;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

/**
 * Ascolta le notifiche di tutte le app e, poco piu' di un secondo dopo ognuna che ha suonato con
 * il suono predefinito, fa cambiare il suono predefinito a {@link DefaultSoundSwitcher}: cosi' la
 * notifica successiva suona gia' con un suono nuovo.
 *
 * Una volta concesso l'accesso alle notifiche, il servizio lo avvia e lo tiene collegato Android,
 * anche dopo un riavvio del telefono (dal primo sblocco): non serve farlo partire all'avvio.
 */
public class ChimeListenerService extends NotificationListenerService {

    private static final String TAG = "ChimeRandomizer";

    /**
     * Attesa fra l'ultima notifica che ha suonato e il cambio di suono. Android legge il suono da
     * riprodurre quasi nello stesso momento in cui avvisa questo servizio: cambiare subito
     * rischierebbe di arrivare prima, e la notifica suonerebbe gia' con il suono nuovo. Il cambio
     * invece non disturba il suono in corso: su Android 16 i suoni della cartella non finiscono
     * nella cache del suono predefinito, perche' MediaStore non li considera suoni di notifica, e
     * Android li riproduce direttamente dal file, che il cambio non tocca. Se nel frattempo arriva
     * un'altra notifica, l'attesa riparte da capo.
     */
    private static final long ROTATION_DELAY_MS = 1200;

    private HandlerThread thread;
    private Handler handler;

    private final Runnable rotation = new Runnable() {
        @Override
        public void run() {
            DefaultSoundSwitcher.Result result =
                    DefaultSoundSwitcher.rotate(ChimeListenerService.this);
            Log.i(TAG, "rotazione dopo una notifica: " + result);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        thread = new HandlerThread("ChimeRotation");
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(rotation);
        thread.quitSafely();
        super.onDestroy();
    }

    @Override
    public void onListenerConnected() {
        Log.i(TAG, "servizio collegato alle notifiche");
    }

    @Override
    public void onListenerDisconnected() {
        Log.i(TAG, "servizio scollegato dalle notifiche");
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn, RankingMap rankingMap) {
        if (!DefaultSoundSwitcher.isEnabled(this) || !playedDefaultSound(sbn, rankingMap)) {
            return;
        }
        handler.removeCallbacks(rotation);
        handler.postDelayed(rotation, ROTATION_DELAY_MS);
    }

    /**
     * Vero se la notifica ha appena suonato, e con il suono predefinito. Non fanno cambiare niente
     * le notifiche silenziose, quelle zittite da Non disturbare o dalle altre regole di Android, e
     * quelle delle app con un suono proprio: nessuna di queste ha usato il suono della cartella.
     */
    private boolean playedDefaultSound(StatusBarNotification sbn, RankingMap rankingMap) {
        if (getPackageName().equals(sbn.getPackageName()) || rankingMap == null) {
            return false;
        }
        Ranking ranking = new Ranking();
        if (!rankingMap.getRanking(sbn.getKey(), ranking)) {
            return false;
        }
        // Android segna l'istante in cui ha fatto suonare o vibrare la notifica prima di avvisare
        // i servizi come questo: se non e' successo durante questa pubblicazione, non ha suonato.
        if (ranking.getLastAudiblyAlertedMillis() < sbn.getPostTime()) {
            return false;
        }
        NotificationChannel channel = ranking.getChannel();
        return channel != null
                && Settings.System.DEFAULT_NOTIFICATION_URI.equals(channel.getSound());
    }
}
