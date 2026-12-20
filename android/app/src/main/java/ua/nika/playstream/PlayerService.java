package ua.nika.playstream;

import android.app.PendingIntent;
import android.content.Intent;

import androidx.media3.common.Player;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;
import androidx.media3.session.SessionResult;

/** Служба відтворення: сповіщення з кнопками, гарнітура, керування з Ніки — стандартний медіаплеєр Android. */
public class PlayerService extends MediaSessionService {
    private MediaSession session;

    @Override
    public void onCreate() {
        super.onCreate();
        L.init(this);
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        session = new MediaSession.Builder(this, Engine.sessionPlayer(this))
                .setSessionActivity(pi)
                .setCallback(new MediaSession.Callback() {
                    // Версія 42 / 18: «наступний» і «попередній» від системи (жести на вимкненому екрані OnePlus/ColorOS,
                    // навушники, годинник) приймаємо тут самі і одразу запускаємо те саме, що кнопки в програмі.
                    @SuppressWarnings("deprecation")
                    @Override
                    public int onPlayerCommandRequest(MediaSession s, MediaSession.ControllerInfo controller, int playerCommand) {
                        String who = controller == null ? "?" : controller.getPackageName();
                        if (playerCommand == Player.COMMAND_SEEK_TO_NEXT || playerCommand == Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM) {
                            Engine.mediaNext("команда від " + who);
                            return SessionResult.RESULT_INFO_SKIPPED;
                        }
                        if (playerCommand == Player.COMMAND_SEEK_TO_PREVIOUS || playerCommand == Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM) {
                            Engine.mediaPrev("команда від " + who);
                            return SessionResult.RESULT_INFO_SKIPPED;
                        }
                        if (playerCommand == Player.COMMAND_PLAY_PAUSE) {
                            Journal.add(PlayerService.this, "команда «грати/пауза» від " + who);
                        }
                        return SessionResult.RESULT_SUCCESS;
                    }
                })
                .build();
    }

    @Override
    public MediaSession onGetSession(MediaSession.ControllerInfo controllerInfo) {
        return session;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        Engine.saveNow();
        Player p = session == null ? null : session.getPlayer();
        if (p == null || !p.getPlayWhenReady() || p.getMediaItemCount() == 0) {
            stopSelf();
        }
    }

    @Override
    public void onDestroy() {
        Engine.saveNow();
        if (session != null) {
            session.release();
            session = null;
        }
        super.onDestroy();
    }
}
