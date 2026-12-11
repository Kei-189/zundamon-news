package jp.zundamon.news;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.session.CommandButton;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;
import androidx.media3.session.SessionCommand;
import androidx.media3.session.SessionCommands;
import androidx.media3.session.SessionResult;

import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;

/**
 * バックグラウンド再生を担当するサービス。
 * 通知・ロック画面・イヤホンのボタンからの操作は Media3 が面倒を見てくれる。
 * 再生位置は数秒おきに保存して、次回は続きから再生できるようにする。
 */
public class PlaybackService extends MediaSessionService {
    private static final String ACT_BACK = "jp.zundamon.news.BACK15";
    private static final String ACT_FWD = "jp.zundamon.news.FWD30";
    private static final SessionCommand CMD_BACK = new SessionCommand(ACT_BACK, Bundle.EMPTY);
    private static final SessionCommand CMD_FWD = new SessionCommand(ACT_FWD, Bundle.EMPTY);

    private MediaSession session;
    private ExoPlayer player;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable saver = new Runnable() {
        @Override public void run() {
            savePosition();
            handler.postDelayed(this, 5000);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        player = new ExoPlayer.Builder(this)
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                        .build(), true)
                .setHandleAudioBecomingNoisy(true) // イヤホンが外れたら一時停止
                .setSeekBackIncrementMs(15000)
                .setSeekForwardIncrementMs(30000)
                .build();
        player.addListener(new Player.Listener() {
            @Override public void onIsPlayingChanged(boolean isPlaying) {
                if (isPlaying) applySavedSpeed();
                else savePosition();
            }

            @Override public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_ENDED) {
                    MediaItem item = player.getCurrentMediaItem();
                    if (item != null) Prefs.markFinished(PlaybackService.this, item.mediaId);
                }
            }
        });

        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        session = new MediaSession.Builder(this, player)
                .setSessionActivity(pi)
                .setCallback(new Callback())
                .build();
        // 通知・ロック画面に「15秒戻る」「30秒進む」を出す
        session.setCustomLayout(ImmutableList.of(
                new CommandButton.Builder()
                        .setDisplayName("15秒戻る")
                        .setIconResId(R.drawable.ic_back15)
                        .setSessionCommand(CMD_BACK)
                        .build(),
                new CommandButton.Builder()
                        .setDisplayName("30秒進む")
                        .setIconResId(R.drawable.ic_fwd30)
                        .setSessionCommand(CMD_FWD)
                        .build()));
        handler.post(saver);
    }

    /** どこから再生を始めても、アプリで選んだ速度にそろえる。 */
    private void applySavedSpeed() {
        float s = Prefs.speed(this);
        if (Math.abs(player.getPlaybackParameters().speed - s) > 0.01f) player.setPlaybackSpeed(s);
    }

    private final class Callback implements MediaSession.Callback {
        @NonNull
        @Override
        public MediaSession.ConnectionResult onConnect(@NonNull MediaSession s, @NonNull MediaSession.ControllerInfo c) {
            SessionCommands sc = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                    .add(CMD_BACK).add(CMD_FWD).build();
            // 1本ずつのニュースなので「前へ／次へ」は出さない（代わりに15秒戻る／30秒進む）
            Player.Commands pc = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                    .remove(Player.COMMAND_SEEK_TO_PREVIOUS)
                    .remove(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                    .remove(Player.COMMAND_SEEK_TO_NEXT)
                    .remove(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    .build();
            return new MediaSession.ConnectionResult.AcceptedResultBuilder(s)
                    .setAvailableSessionCommands(sc)
                    .setAvailablePlayerCommands(pc)
                    .build();
        }

        @NonNull
        @Override
        public ListenableFuture<SessionResult> onCustomCommand(@NonNull MediaSession s,
                @NonNull MediaSession.ControllerInfo c, @NonNull SessionCommand cmd, @NonNull Bundle args) {
            if (ACT_BACK.equals(cmd.customAction)) player.seekBack();
            else if (ACT_FWD.equals(cmd.customAction)) player.seekForward();
            return Futures.immediateFuture(new SessionResult(SessionResult.RESULT_SUCCESS));
        }
    }

    private void savePosition() {
        if (player == null) return;
        MediaItem item = player.getCurrentMediaItem();
        if (item == null || player.getPlaybackState() == Player.STATE_ENDED) return;
        long dur = player.getDuration();
        Prefs.savePosition(this, item.mediaId, player.getCurrentPosition(), dur == C.TIME_UNSET ? 0 : dur);
    }

    @Nullable
    @Override
    public MediaSession onGetSession(@NonNull MediaSession.ControllerInfo controllerInfo) {
        return session;
    }

    @Override
    public void onTaskRemoved(@Nullable Intent rootIntent) {
        // アプリを履歴から消したとき、止まっていればサービスも終わる
        if (player == null || !player.getPlayWhenReady() || player.getMediaItemCount() == 0) {
            stopSelf();
        }
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(saver);
        savePosition();
        if (session != null) {
            session.getPlayer().release();
            session.release();
            session = null;
        }
        player = null;
        super.onDestroy();
    }
}
