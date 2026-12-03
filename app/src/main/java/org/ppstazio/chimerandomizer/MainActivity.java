package org.ppstazio.chimerandomizer;

import android.Manifest;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.TextView;

import androidx.activity.result.ActivityResultCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.core.graphics.Insets;
import androidx.core.view.OnApplyWindowInsetsListener;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * L'unica schermata dell'app: lo stato dei tre permessi con il pulsante per concederli, la
 * cartella con il numero di suoni trovati, l'interruttore della randomizzazione, il suono in uso
 * e due pulsanti di prova.
 *
 * Tutto cio' che interroga MediaStore o scrive le impostazioni gira su un thread di servizio. La
 * schermata si ricalcola a ogni ritorno in primo piano, perche' i permessi si concedono nelle
 * Impostazioni di sistema e la cartella puo' cambiare mentre l'app e' in secondo piano; e,
 * finche' e' visibile, anche a ogni cambio di stato provocato dal servizio.
 */
public class MainActivity extends AppCompatActivity {

    private static final String TAG = "ChimeRandomizer";

    /** Stato della schermata, raccolto sul thread di servizio e mostrato sul main thread. */
    private static final class Status {
        boolean audioGranted;
        boolean listenerGranted;
        boolean settingsGranted;
        int soundCount;
        boolean enabled;
        String currentSound;
        boolean stoppedByManualChange;
    }

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private TextView audioStatus;
    private TextView listenerStatus;
    private TextView settingsStatus;
    private Button audioButton;
    private Button listenerButton;
    private Button settingsButton;
    private TextView folderText;
    private CompoundButton enableSwitch;
    private TextView currentSoundText;
    private Button playButton;
    private Button rotateButton;
    private TextView messageText;

    private MediaPlayer player;
    /** L'ultimo suono ascoltato con il pulsante di prova, per non riproporlo subito. */
    private Uri lastPreview;

    private final Runnable refreshTask = new Runnable() {
        @Override
        public void run() {
            refresh();
        }
    };

    /**
     * Ricalcola la schermata quando lo stato cambia mentre e' visibile: ad esempio il servizio ha
     * cambiato suono dopo una notifica, o la randomizzazione si e' spenta da sola. Un salvataggio
     * avvisa una volta per ogni chiave, tutte nello stesso giro del main thread: rimandare il
     * ricalcolo al giro successivo le raccoglie in uno solo. Il listener sta in un campo perche'
     * Android ne conserva solo un riferimento debole.
     */
    private final SharedPreferences.OnSharedPreferenceChangeListener stateListener =
            new SharedPreferences.OnSharedPreferenceChangeListener() {
                @Override
                public void onSharedPreferenceChanged(SharedPreferences prefs, String key) {
                    main.removeCallbacks(refreshTask);
                    main.post(refreshTask);
                }
            };

    private final ActivityResultLauncher<String> audioPermission = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(), new ActivityResultCallback<Boolean>() {
                @Override
                public void onActivityResult(Boolean granted) {
                    // Dopo due rifiuti Android non mostra piu' la richiesta: il permesso si puo'
                    // concedere solo dalla scheda dell'app nelle Impostazioni.
                    if (!granted && !shouldShowRequestPermissionRationale(
                            Manifest.permission.READ_MEDIA_AUDIO)) {
                        openSettings(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                packageUri()));
                    }
                    refresh();
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        setSupportActionBar((Toolbar) findViewById(R.id.toolbar));
        applySystemBarInsets();

        audioStatus = findViewById(R.id.audio_status);
        listenerStatus = findViewById(R.id.listener_status);
        settingsStatus = findViewById(R.id.settings_status);
        audioButton = findViewById(R.id.audio_button);
        listenerButton = findViewById(R.id.listener_button);
        settingsButton = findViewById(R.id.settings_button);
        folderText = findViewById(R.id.folder_text);
        enableSwitch = findViewById(R.id.enable_switch);
        currentSoundText = findViewById(R.id.current_sound_text);
        playButton = findViewById(R.id.play_button);
        rotateButton = findViewById(R.id.rotate_button);
        messageText = findViewById(R.id.message_text);

        audioButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                audioPermission.launch(Manifest.permission.READ_MEDIA_AUDIO);
            }
        });
        listenerButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                // La scheda del solo servizio di questa app; se la ROM non la offre, l'elenco.
                Intent detail = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                                listenerComponent().flattenToString());
                if (!openSettings(detail)) {
                    openSettings(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
                }
            }
        });
        settingsButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                openSettings(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, packageUri()));
            }
        });
        // Clic e non cambio di stato: cosi' il setChecked di show() non rilancia l'azione.
        enableSwitch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                toggle(enableSwitch.isChecked());
            }
        });
        playButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                playRandom();
            }
        });
        rotateButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                rotateNow();
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        DefaultSoundSwitcher.registerListener(this, stateListener);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    protected void onStop() {
        DefaultSoundSwitcher.unregisterListener(this, stateListener);
        stopPlayer();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        // Un ricalcolo rimasto in coda non deve arrivare al thread di servizio gia' chiuso.
        main.removeCallbacks(refreshTask);
        worker.shutdown();
        super.onDestroy();
    }

    /**
     * Da Android 15 le app disegnano sotto le barre di sistema e, con targetSdk 35 o superiore,
     * non possono rinunciarvi. Per questo la barra dell'app sta nel layout e non nel tema: quella
     * del tema lascerebbe il contenuto nascosto sotto di se'. Qui il contenitore della barra si
     * estende sotto la barra di stato e il ritaglio della fotocamera, e il contenuto si scosta dai
     * bordi e dalla barra di navigazione. Le misure le da' il sistema.
     */
    private void applySystemBarInsets() {
        final View appBar = findViewById(R.id.app_bar);
        final View content = findViewById(R.id.content);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root),
                new OnApplyWindowInsetsListener() {
                    @Override
                    public WindowInsetsCompat onApplyWindowInsets(View view,
                                                                  WindowInsetsCompat insets) {
                        Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                                | WindowInsetsCompat.Type.displayCutout());
                        appBar.setPadding(bars.left, bars.top, bars.right, 0);
                        content.setPadding(bars.left, 0, bars.right, bars.bottom);
                        return insets;
                    }
                });
    }

    /** Raccoglie lo stato sul thread di servizio e poi lo mostra. */
    private void refresh() {
        worker.execute(new Runnable() {
            @Override
            public void run() {
                final Status status = new Status();
                status.audioGranted = checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO)
                        == PackageManager.PERMISSION_GRANTED;
                status.listenerGranted = getSystemService(NotificationManager.class)
                        .isNotificationListenerAccessGranted(listenerComponent());
                status.settingsGranted = Settings.System.canWrite(MainActivity.this);
                status.soundCount = status.audioGranted
                        ? SoundLibrary.list(MainActivity.this).size() : 0;
                status.enabled = DefaultSoundSwitcher.isEnabled(MainActivity.this);
                status.currentSound = DefaultSoundSwitcher.currentSoundName(MainActivity.this);
                status.stoppedByManualChange =
                        DefaultSoundSwitcher.wasStoppedByManualChange(MainActivity.this);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        show(status);
                    }
                });
            }
        });
    }

    private void show(Status status) {
        if (isDestroyed()) {
            return;
        }
        showPermission(audioStatus, audioButton, status.audioGranted, R.string.perm_audio);
        showPermission(listenerStatus, listenerButton, status.listenerGranted,
                R.string.perm_listener);
        showPermission(settingsStatus, settingsButton, status.settingsGranted,
                R.string.perm_settings);

        folderText.setText(status.audioGranted
                ? getResources().getQuantityString(R.plurals.folder_sounds, status.soundCount,
                        SoundLibrary.RELATIVE_PATH, status.soundCount)
                : getString(R.string.folder_no_permission, SoundLibrary.RELATIVE_PATH));

        boolean ready = status.audioGranted && status.listenerGranted && status.settingsGranted
                && status.soundCount > 0;
        enableSwitch.setChecked(status.enabled);
        // Da accesa si puo' sempre spegnere; da spenta si accende solo se non manca niente.
        enableSwitch.setEnabled(status.enabled || ready);

        currentSoundText.setText(status.currentSound != null
                ? getString(R.string.current_sound, status.currentSound)
                : getString(R.string.current_sound_none));
        playButton.setEnabled(status.soundCount > 0);
        rotateButton.setEnabled(status.enabled && status.soundCount > 0);

        if (status.stoppedByManualChange && !status.enabled) {
            messageText.setText(R.string.msg_manual_change);
        }
    }

    /** Una riga dei permessi: spunta o croce davanti al nome, e il pulsante solo se manca. */
    private void showPermission(TextView label, Button button, boolean granted, int nameRes) {
        label.setText(getString(granted ? R.string.perm_granted : R.string.perm_missing,
                getString(nameRes)));
        button.setVisibility(granted ? View.GONE : View.VISIBLE);
    }

    /** Accende o spegne la randomizzazione, poi riporta l'esito e aggiorna la schermata. */
    private void toggle(final boolean turnOn) {
        enableSwitch.setEnabled(false);
        worker.execute(new Runnable() {
            @Override
            public void run() {
                int message;
                if (turnOn) {
                    message = messageFor(DefaultSoundSwitcher.enable(MainActivity.this),
                            R.string.msg_enabled);
                } else {
                    message = DefaultSoundSwitcher.disable(MainActivity.this)
                            ? R.string.msg_disabled : R.string.msg_restore_failed;
                }
                showMessageAndRefresh(message);
            }
        });
    }

    /** Cambia subito il suono predefinito, come farebbe il servizio dopo una notifica. */
    private void rotateNow() {
        rotateButton.setEnabled(false);
        worker.execute(new Runnable() {
            @Override
            public void run() {
                showMessageAndRefresh(messageFor(DefaultSoundSwitcher.rotate(MainActivity.this),
                        R.string.msg_rotated));
            }
        });
    }

    private void showMessageAndRefresh(final int message) {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (isDestroyed()) {
                    return;
                }
                messageText.setText(message);
                refresh();
            }
        });
    }

    /** Il messaggio da mostrare per l'esito di un'accensione o di una rotazione. */
    private static int messageFor(DefaultSoundSwitcher.Result result, int okMessage) {
        switch (result) {
            case OK:
                return okMessage;
            case NO_PERMISSION:
                return R.string.msg_no_permission;
            case EMPTY_FOLDER:
                return R.string.msg_empty_folder;
            case REJECTED:
                return R.string.msg_rejected;
            case MANUAL_CHANGE:
                return R.string.msg_manual_change;
            default:
                return R.string.msg_not_enabled;
        }
    }

    /** Sceglie un suono a caso della cartella, diverso dall'ultimo ascoltato, e lo riproduce. */
    private void playRandom() {
        worker.execute(new Runnable() {
            @Override
            public void run() {
                List<SoundLibrary.Sound> sounds = SoundLibrary.list(MainActivity.this);
                final SoundLibrary.Sound sound = SoundLibrary.pickRandom(sounds, lastPreview);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isDestroyed()) {
                            return;
                        }
                        if (sound == null) {
                            messageText.setText(R.string.msg_empty_folder);
                        } else {
                            play(sound);
                        }
                    }
                });
            }
        });
    }

    /**
     * Riproduce un suono come notifica, quindi al volume delle notifiche, senza toccare il suono
     * predefinito. In silenzioso o in vibrazione Android lo zittisce, e il messaggio lo dice.
     */
    private void play(final SoundLibrary.Sound sound) {
        stopPlayer();
        lastPreview = sound.uri;
        player = new MediaPlayer();
        player.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build());
        player.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override
            public void onPrepared(MediaPlayer mp) {
                mp.start();
            }
        });
        player.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            @Override
            public void onCompletion(MediaPlayer mp) {
                stopPlayer();
            }
        });
        player.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override
            public boolean onError(MediaPlayer mp, int what, int extra) {
                Log.w(TAG, "riproduzione di " + sound.name + " fallita: " + what + "/" + extra);
                messageText.setText(getString(R.string.msg_play_error, sound.name));
                stopPlayer();
                return true;
            }
        });
        try {
            player.setDataSource(this, sound.uri);
            player.prepareAsync();
        } catch (IOException | IllegalStateException | SecurityException e) {
            Log.w(TAG, "riproduzione di " + sound.name + " fallita", e);
            messageText.setText(getString(R.string.msg_play_error, sound.name));
            stopPlayer();
            return;
        }
        AudioManager audio = getSystemService(AudioManager.class);
        messageText.setText(getString(audio.getRingerMode() == AudioManager.RINGER_MODE_NORMAL
                ? R.string.msg_playing : R.string.msg_playing_silent, sound.name));
    }

    private void stopPlayer() {
        if (player != null) {
            player.release();
            player = null;
        }
    }

    /** Apre una schermata delle Impostazioni; false se su questo telefono non esiste. */
    private boolean openSettings(Intent intent) {
        try {
            startActivity(intent);
            return true;
        } catch (ActivityNotFoundException e) {
            Log.w(TAG, "schermata delle impostazioni non disponibile: " + intent.getAction());
            return false;
        }
    }

    private ComponentName listenerComponent() {
        return new ComponentName(this, ChimeListenerService.class);
    }

    private Uri packageUri() {
        return Uri.fromParts("package", getPackageName(), null);
    }
}
