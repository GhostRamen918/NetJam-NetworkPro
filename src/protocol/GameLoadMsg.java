package protocol;

import java.util.Map;

/** GAME_LOAD: 게임 화면 전환, 음원·노트 로드 지시 (서버 → 그 방 사람 전체) */
public class GameLoadMsg extends Msg {
	private String songId;
	private String difficulty;
	private Map<String, String> instByUser; // 유저 ID → 악기 (HashMap 등 직렬화되는 Map으로 넣기)

	public GameLoadMsg(String songId, String difficulty, Map<String, String> instByUser) {
		super(MsgType.GAME_LOAD, null);
		this.songId = songId;
		this.difficulty = difficulty;
		this.instByUser = instByUser;
	}

	public String getSongId() {
		return songId;
	}

	public String getDifficulty() {
		return difficulty;
	}

	public Map<String, String> getInstByUser() {
		return instByUser;
	}
}
