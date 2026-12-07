package protocol;

/** PLAY_SYNC: 서버 기준 재생 시작 시각(ms)으로 동시 재생 (서버 → 그 방 사람 전체) */
public class PlaySyncMsg extends Msg {
	private long targetTime; // 서버 기준 재생 시작 시각(ms)

	public PlaySyncMsg(long targetTime) {
		super(MsgType.PLAY_SYNC, null);
		this.targetTime = targetTime;
	}

	public long getTargetTime() {
		return targetTime;
	}
}
