package protocol;

/**
 * SONG_END: 노래가 끝났을 때 내 판정 개수와 개인 점수 (클라이언트 → 서버)
 * GAME_RESULT의 results 목록에도 유저별 결과로 그대로 들어간다.
 * Great·Good·Early·Late는 good으로 센다.
 */
public class SongEndMsg extends Msg {
	private int perfect;
	private int good;
	private int miss;
	private int score; // 배율 없는 개인 점수 합

	public SongEndMsg(String userId, int perfect, int good, int miss, int score) {
		super(MsgType.SONG_END, userId);
		this.perfect = perfect;
		this.good = good;
		this.miss = miss;
		this.score = score;
	}

	public int getPerfect() {
		return perfect;
	}

	public int getGood() {
		return good;
	}

	public int getMiss() {
		return miss;
	}

	public int getScore() {
		return score;
	}
}
