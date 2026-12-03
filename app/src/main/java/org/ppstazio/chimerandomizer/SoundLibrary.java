package org.ppstazio.chimerandomizer;

import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * La raccolta dei suoni fra cui scegliere: i file audio che MediaStore conosce nella cartella
 * {@link #RELATIVE_PATH} della memoria interna.
 *
 * Si passa da MediaStore e non dal filesystem perche' il suono predefinito di Android deve essere
 * un URI di MediaStore: e' quello che Android accetta e sa riprodurre. Per lo stesso motivo i file
 * vanno copiati via USB, che li fa indicizzare subito, e la cartella non deve contenere un file
 * .nomedia.
 */
final class SoundLibrary {

    /** Cartella dei suoni, relativa alla memoria interna; il confronto ignora maiuscole e minuscole. */
    static final String RELATIVE_PATH = "Android/customchimes/";

    private static final String TAG = "ChimeRandomizer";
    private static final Random RANDOM = new Random();

    /** Un suono della cartella: il suo URI in MediaStore e il nome del file. */
    static final class Sound {
        final Uri uri;
        final String name;

        Sound(Uri uri, String name) {
            this.uri = uri;
            this.name = name;
        }
    }

    private SoundLibrary() {
    }

    /**
     * Elenca i suoni della cartella in ordine di nome. Serve il permesso READ_MEDIA_AUDIO: senza,
     * o se la cartella non esiste, la lista e' vuota. Interroga MediaStore, quindi va chiamato
     * fuori dal main thread.
     */
    static List<Sound> list(Context context) {
        List<Sound> sounds = new ArrayList<>();
        Uri collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        String[] projection = {MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME};
        // LIKE senza caratteri jolly: in SQLite equivale all'uguaglianza, ma ignora maiuscole e
        // minuscole, cosi' la cartella si trova anche se sul telefono ha un nome scritto diverso.
        String selection = MediaStore.Audio.Media.RELATIVE_PATH + " LIKE ?";
        String[] selectionArgs = {RELATIVE_PATH};
        try (Cursor cursor = context.getContentResolver().query(collection, projection,
                selection, selectionArgs, MediaStore.Audio.Media.DISPLAY_NAME)) {
            if (cursor == null) {
                return sounds;
            }
            int idColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID);
            int nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME);
            while (cursor.moveToNext()) {
                sounds.add(new Sound(
                        ContentUris.withAppendedId(collection, cursor.getLong(idColumn)),
                        cursor.getString(nameColumn)));
            }
        } catch (SecurityException e) {
            Log.w(TAG, "lettura della cartella dei suoni negata", e);
        }
        return sounds;
    }

    /**
     * Sceglie a caso un suono della lista diverso da {@code excluded}, cosi' lo stesso suono non
     * esce mai due volte di fila. Con un solo suono restituisce quello, con la lista vuota null.
     *
     * @param excluded il suono da non ripetere, confrontato con {@link #samePath}; null se nessuno
     */
    static Sound pickRandom(List<Sound> sounds, Uri excluded) {
        int excludedIndex = -1;
        for (int i = 0; i < sounds.size(); i++) {
            if (samePath(sounds.get(i).uri, excluded)) {
                excludedIndex = i;
                break;
            }
        }
        int index = pickIndex(sounds.size(), excludedIndex, RANDOM);
        return index < 0 ? null : sounds.get(index);
    }

    /**
     * Estrae un indice fra 0 e {@code size - 1} diverso da {@code excluded}, se ce n'e' almeno un
     * altro; tutti gli altri indici hanno la stessa probabilita'. Restituisce -1 se {@code size}
     * e' 0. E' separato da {@link #pickRandom} per poterlo verificare con un test senza device.
     */
    static int pickIndex(int size, int excluded, Random random) {
        if (size <= 0) {
            return -1;
        }
        if (size == 1) {
            return 0;
        }
        if (excluded < 0 || excluded >= size) {
            return random.nextInt(size);
        }
        // Si estrae fra gli altri size - 1 indici e si scavalca quello escluso.
        int index = random.nextInt(size - 1);
        return index >= excluded ? index + 1 : index;
    }

    /**
     * Vero se i due URI indicano lo stesso elemento di MediaStore. Si confronta solo il percorso
     * perche' Android, salvando il suono predefinito, aggiunge all'URI l'utente
     * ({@code content://0@media/...}) e talvolta dei parametri ({@code ?title=...}).
     */
    static boolean samePath(Uri a, Uri b) {
        return a != null && b != null && a.getPath() != null && a.getPath().equals(b.getPath());
    }
}
