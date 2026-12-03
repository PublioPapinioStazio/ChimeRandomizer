package org.ppstazio.chimerandomizer;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.RingtoneManager;
import android.net.Uri;
import android.provider.Settings;
import android.util.Log;

import java.util.List;
import java.util.Objects;

/**
 * Accende, ruota e spegne la randomizzazione agendo sul suono di notifica predefinito di Android.
 *
 * Non riproduce nulla: a suonare e' sempre Android, che cosi' continua ad applicare da se' Non
 * disturbare, modalita' silenziosa, volume e tutte le altre regole. L'app si limita a sostituire
 * il suono predefinito con uno a caso della cartella, e a rimettere l'originale allo spegnimento.
 *
 * I metodi che scrivono vanno chiamati fuori dal main thread, perche' scrivendo l'impostazione
 * Android copia il file prima di tornare; per lo stesso motivo le preferenze si salvano con
 * commit e non con apply. Sono sincronizzati perche' li chiamano sia la schermata sia il
 * servizio che ascolta le notifiche.
 */
final class DefaultSoundSwitcher {

    /** Esito di un'accensione o di una rotazione. */
    enum Result {
        /** Il suono predefinito ora e' un suono della cartella. */
        OK,
        /** Manca il permesso sui file audio o quello di modifica delle impostazioni di sistema. */
        NO_PERMISSION,
        /** Nella cartella non c'e' nessun suono. */
        EMPTY_FOLDER,
        /** Android non ha accettato il suono: l'impostazione e' rimasta quella di prima. */
        REJECTED,
        /** Un suono e' stato scelto a mano dalle Impostazioni: la randomizzazione si e' spenta. */
        MANUAL_CHANGE,
        /** La randomizzazione e' spenta: non c'era niente da fare. */
        DISABLED
    }

    private static final String TAG = "ChimeRandomizer";

    private static final String PREFS = "chime";
    private static final String KEY_ENABLED = "enabled";
    /** Il suono predefinito trovato all'accensione, esattamente com'era nelle impostazioni. */
    private static final String KEY_ORIGINAL = "original";
    /** L'ultimo suono scritto da noi: per non ripeterlo e per riconoscere un cambio manuale. */
    private static final String KEY_CURRENT_URI = "current_uri";
    private static final String KEY_CURRENT_NAME = "current_name";
    /** Vero se la randomizzazione si e' spenta da sola per un cambio manuale. */
    private static final String KEY_MANUAL_CHANGE = "manual_change";

    private DefaultSoundSwitcher() {
    }

    static boolean isEnabled(Context context) {
        return prefs(context).getBoolean(KEY_ENABLED, false);
    }

    /** Nome del file impostato come suono predefinito; null se la randomizzazione e' spenta. */
    static String currentSoundName(Context context) {
        return isEnabled(context) ? prefs(context).getString(KEY_CURRENT_NAME, null) : null;
    }

    /** Vero se la randomizzazione si e' spenta da sola perche' e' stato scelto un suono a mano. */
    static boolean wasStoppedByManualChange(Context context) {
        return prefs(context).getBoolean(KEY_MANUAL_CHANGE, false);
    }

    /**
     * Fa avvisare {@code listener} a ogni cambio di stato, anche quando lo provoca il servizio.
     * Android lo chiama sul main thread e ne conserva solo un riferimento debole.
     */
    static void registerListener(Context context,
                                 SharedPreferences.OnSharedPreferenceChangeListener listener) {
        prefs(context).registerOnSharedPreferenceChangeListener(listener);
    }

    static void unregisterListener(Context context,
                                   SharedPreferences.OnSharedPreferenceChangeListener listener) {
        prefs(context).unregisterOnSharedPreferenceChangeListener(listener);
    }

    /** Vero se l'app puo' leggere i file audio e scrivere le impostazioni di sistema. */
    static boolean hasPermissions(Context context) {
        return context.checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO)
                == PackageManager.PERMISSION_GRANTED
                && Settings.System.canWrite(context);
    }

    /**
     * Accende la randomizzazione: salva il suono predefinito attuale e lo sostituisce subito con
     * uno a caso della cartella. Se qualcosa va storto la randomizzazione resta spenta e le
     * impostazioni restano com'erano.
     */
    static synchronized Result enable(Context context) {
        if (isEnabled(context)) {
            return Result.OK;
        }
        if (!hasPermissions(context)) {
            return Result.NO_PERMISSION;
        }
        List<SoundLibrary.Sound> sounds = SoundLibrary.list(context);
        if (sounds.isEmpty()) {
            return Result.EMPTY_FOLDER;
        }
        // Null e' un valore valido: vuol dire che il suono predefinito era "Nessuno".
        String original = readSetting(context);
        Result result = applyRandom(context, sounds);
        if (result == Result.OK) {
            prefs(context).edit()
                    .putBoolean(KEY_ENABLED, true)
                    .putString(KEY_ORIGINAL, original)
                    .putBoolean(KEY_MANUAL_CHANGE, false)
                    .commit();
            Log.i(TAG, "randomizzazione accesa, suono originale: " + original);
        }
        return result;
    }

    /**
     * Sostituisce il suono predefinito con un altro a caso della cartella; la chiama il servizio
     * dopo ogni notifica che ha suonato, e la schermata con "Cambia adesso".
     *
     * Se il suono predefinito non e' piu' quello scritto da noi, e' stato scelto a mano dalle
     * Impostazioni: la scelta si rispetta, e la randomizzazione si spegne senza ripristinare
     * nulla. Con un permesso mancante o la cartella vuota il suono attuale resta com'e'.
     */
    static synchronized Result rotate(Context context) {
        if (!isEnabled(context)) {
            return Result.DISABLED;
        }
        String setting = readSetting(context);
        if (setting == null || !SoundLibrary.samePath(Uri.parse(setting), currentUri(context))) {
            prefs(context).edit()
                    .putBoolean(KEY_ENABLED, false)
                    .remove(KEY_ORIGINAL)
                    .putBoolean(KEY_MANUAL_CHANGE, true)
                    .commit();
            Log.i(TAG, "suono scelto a mano (" + setting + "): randomizzazione spenta");
            return Result.MANUAL_CHANGE;
        }
        if (!hasPermissions(context)) {
            return Result.NO_PERMISSION;
        }
        List<SoundLibrary.Sound> sounds = SoundLibrary.list(context);
        if (sounds.isEmpty()) {
            return Result.EMPTY_FOLDER;
        }
        return applyRandom(context, sounds);
    }

    /**
     * Spegne la randomizzazione e rimette il suono predefinito trovato all'accensione, riscrivendo
     * la stringa originale cosi' com'era, parametri compresi.
     *
     * @return false se Android non ha accettato il ripristino (ad esempio perche' il permesso di
     *         modifica delle impostazioni e' stato tolto): in quel caso il suono va rimesso a mano
     */
    static synchronized boolean disable(Context context) {
        if (!isEnabled(context)) {
            return true;
        }
        String original = prefs(context).getString(KEY_ORIGINAL, null);
        boolean restored;
        try {
            restored = Settings.System.putString(context.getContentResolver(),
                    Settings.System.NOTIFICATION_SOUND, original)
                    && Objects.equals(readSetting(context), original);
        } catch (SecurityException e) {
            Log.w(TAG, "ripristino del suono originale negato", e);
            restored = false;
        }
        prefs(context).edit()
                .putBoolean(KEY_ENABLED, false)
                .remove(KEY_ORIGINAL)
                .commit();
        Log.i(TAG, "randomizzazione spenta, suono originale "
                + (restored ? "ripristinato: " : "NON ripristinato: ") + original);
        return restored;
    }

    /**
     * Imposta come suono predefinito un suono a caso della lista, diverso dall'ultimo scritto, e
     * rilegge l'impostazione: Android scarta in silenzio, senza eccezioni, i suoni che non accetta.
     */
    private static Result applyRandom(Context context, List<SoundLibrary.Sound> sounds) {
        SoundLibrary.Sound sound = SoundLibrary.pickRandom(sounds, currentUri(context));
        try {
            RingtoneManager.setActualDefaultRingtoneUri(context,
                    RingtoneManager.TYPE_NOTIFICATION, sound.uri);
        } catch (SecurityException e) {
            Log.w(TAG, "scrittura del suono predefinito negata", e);
            return Result.NO_PERMISSION;
        }
        String setting = readSetting(context);
        if (setting == null || !SoundLibrary.samePath(Uri.parse(setting), sound.uri)) {
            Log.w(TAG, "Android non ha accettato " + sound.name + " (" + sound.uri
                    + "), impostazione attuale: " + setting);
            return Result.REJECTED;
        }
        prefs(context).edit()
                .putString(KEY_CURRENT_URI, sound.uri.toString())
                .putString(KEY_CURRENT_NAME, sound.name)
                .commit();
        Log.i(TAG, "nuovo suono predefinito: " + sound.name);
        return Result.OK;
    }

    /** Il suono di notifica predefinito cosi' come sta nelle impostazioni; null se "Nessuno". */
    private static String readSetting(Context context) {
        return Settings.System.getString(context.getContentResolver(),
                Settings.System.NOTIFICATION_SOUND);
    }

    private static Uri currentUri(Context context) {
        String uri = prefs(context).getString(KEY_CURRENT_URI, null);
        return uri == null ? null : Uri.parse(uri);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
